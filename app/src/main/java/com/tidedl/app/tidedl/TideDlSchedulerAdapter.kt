package com.tidedl.app.tidedl

import android.content.Context
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import com.tidedl.app.download.Task
import com.tidedl.app.download.DownloaderV2
import com.tidedl.app.download.TaskFactory
import com.tidedl.app.util.DownloadUtil.DownloadPreferences
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.ErrorCode
import com.tidedl.core.queue.BackupRestoreGate
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.QueueListener
import com.tidedl.core.queue.QueueScheduler
import com.tidedl.core.queue.RecoveryReport
import com.tidedl.core.queue.SealDownloadState
import com.tidedl.core.queue.SealReadContext
import com.tidedl.core.queue.SealRestartableAction
import com.tidedl.core.queue.StateMapping
import com.tidedl.core.queue.TaskIdMap
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.queue.TaskStore
import com.tidedl.core.queue.ClipPolicy
import com.tidedl.core.queue.DownloadCandidate
import com.tidedl.core.queue.SchedulePolicy
import com.tidedl.core.queue.DuplicateDecision
import com.tidedl.core.queue.DuplicatePolicy
import com.tidedl.core.queue.ExistingDownload
import com.tidedl.core.queue.isSameDownloadIdentity
import com.tidedl.core.router.LinkRouter
import com.tidedl.app.tidedl.db.toDownloadTask
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.router.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 阶段 1 调度器适配器（M1_INTEGRATION.md §3 准入条件 1、3、4）。
 *
 * 责任边界（R1 渐进集成）：
 * - Room 是任务状态唯一事实来源：[QueueScheduler]（内存调度器，持久化
 *   到 [TaskStore]）拥有入队/暂停/恢复/取消/重试语义；
 * - 执行仍委托给 [DownloaderV2]：适配器只做“泵”（takeNext→注册 id
 *   映射→enqueue 到 V2）与状态同步（V2 的 taskStateMap→Room）。
 * - V2 的 taskStateMap 降级为执行期镜像：调度器任务以 Room 为准，
 *   V2 镜像只用于同步执行进度；自定义命令任务不在映射中，同步时跳过。
 * - `insertInfo` 由 `DownloadUtil.onFinishDownloading` 写，适配器绝不重复调用。
 *
 * 约定：
 * - pair 路径（UI 入队）的执行引擎恒为 YTDLP（经 V2 委托）；
 *   图片子任务经 [enqueueImageTask] 入队，泵走 OkHttp 图片执行器
 *   （见 [runImageTask]），状态/进度/取消同样写 Room。
 * - 线程约定（2026-12-10 真机问题修复）：所有公开 suspend 方法内部
 *   都切到 Dispatchers.IO 再碰 Room——Room DAO 全是同步方法，且数
 *   据库没有 allowMainThreadQueries，主线程调 Room 会直接抛
 *   IllegalStateException。之前调用方（格式页/播放列表页/下载页）
 *   用 rememberCoroutineScope（= Main）调 enqueuePair/cancelTask 等，
 *   异常从 enqueuePair 里原样抛出（不是 Result.failure），UI 的
 *   .onFailure 回落根本跑不到，协程无声死掉、下载永远不开始。修复后
 *   调用方在哪个线程调都安全；入队类方法还把未预期异常转为
 *   Result.failure，调用方回落 V2 直连才有机会生效。
 * - 泵用 [Mutex] 串行化，避免两个调用方同时 takeNext 导致并发超限。
 */
class TideDlSchedulerAdapter(
    private val context: Context,
    private val scheduler: QueueScheduler,
    private val taskStore: TaskStore,
    private val idMap: TaskIdMap,
    private val taskDao: com.tidedl.app.tidedl.db.TaskDao,
    private val downloader: DownloaderV2,
    private val gate: BackupRestoreGate,
    /** 图片执行器；为 null 时图片任务不入队、泵跳过（旧行为，便于测试）。 */
    private val imageRunner: ImageTaskRunner? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pumpMutex = Mutex()
    private val pendingSealTasks = ConcurrentHashMap<String, TaskFactory.TaskWithState>()
    /** 图片子任务的请求列表（入队时由 UI 传入；进程重启后丢失，泵按需重建）。 */
    private val pendingImageRequests = ConcurrentHashMap<String, List<ImageDownloadRequest>>()
    /** 在途图片下载的协程（取消/暂停/删除时中断；执行本身由 runner.cancel 停）。 */
    private val activeImageJobs = ConcurrentHashMap<String, Job>()

    /**
     * 第九轮队列快照：下载页「排队/图片任务」区与卡片暂停状态的
     * 唯一数据源（Room 事实来源的只读投影）。含 sealId 供 UI 判断
     * 该任务是否已在 V2 列表有卡片，避免重复展示。
     */
    data class QueueSnapshotItem(val task: DownloadTask, val sealId: String?)

    private val _queueSnapshot = MutableStateFlow<List<QueueSnapshotItem>>(emptyList())
    val queueSnapshot: StateFlow<List<QueueSnapshotItem>> = _queueSnapshot.asStateFlow()
    @Volatile private var lastSnapshotRefreshMillis: Long = 0L

    /**
     * 刷新队列快照（须在 IO 线程或经 onIo 调用）。
     * 进度回调很频繁：非强制刷新 500ms 节流，状态变更类操作强制刷新。
     */
    fun refreshQueueSnapshot(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSnapshotRefreshMillis < 500L) return
        lastSnapshotRefreshMillis = now
        runCatching {
            _queueSnapshot.value = taskStore.getAll()
                .filter { it.status != TaskStatus.COMPLETED }
                .map { QueueSnapshotItem(it, idMap.lookupSealId(it.id)) }
        }.onFailure { Log.w(TAG, "刷新队列快照失败", it) }
    }

    companion object {
        const val TAG = "TideDlSchedulerAdapter"
    }

    /**
     * 所有公开 suspend 方法的 Room/同步调用都经这里切到 IO：
     * 调用方可能在 Main（Compose rememberCoroutineScope），而 Room
     * 同步 DAO 在主线程直接抛 IllegalStateException。
     * 注意：取消异常不吞（CancellationException 原样抛出）。
     */
    private suspend fun <T> onIo(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { block() }

    /** 未预期异常 → Result.failure（调用方的 .onFailure 回落才能生效）。 */
    private suspend fun <T> resultOrFailure(block: suspend () -> Result<T>): Result<T> {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "调度器操作失败（已转为 Result.failure）", e)
            Result.failure(e)
        }
    }

    /**
     * alpha.14 泵触发节流记账：onProgress 每跳都会 notifyChanged →
     * onTaskChanged + onQueueChanged，旧实现每跳都 launch pump()
     * （泵里查 Room 队首），进度频率直接放大成 Room 查询频率。
     * 现在只在状态迁移时泵；纯进度变化只刷新快照（已有 500ms 节流）。
     */
    private val lastKnownStatus = ConcurrentHashMap<String, TaskStatus>()
    @Volatile private var lastQueueCounts: Pair<Int, Int>? = null

    /** 启动：注册调度器监听（状态迁移时泵）与 V2 状态同步收集。 */
    fun start() {
        scheduler.addListener(object : QueueListener {
            override fun onTaskChanged(task: DownloadTask) {
                val previous = lastKnownStatus.put(task.id, task.status)
                val statusTransition = previous != task.status
                scope.launch {
                    runCatching {
                        refreshQueueSnapshot(force = statusTransition)
                        if (statusTransition) pump()
                    }.onFailure { Log.w(TAG, "任务变更处理异常（已隔离）", it) }
                }
            }

            override fun onQueueChanged(activeCount: Int, queuedCount: Int) {
                // 计数没变 = 纯进度通知，不泵；计数变了才可能有空位/新任务。
                val counts = activeCount to queuedCount
                if (counts == lastQueueCounts) return
                lastQueueCounts = counts
                scope.launch {
                    runCatching { pump() }
                        .onFailure { Log.w(TAG, "队列变更泵异常（已隔离）", it) }
                }
            }
        })
        scope.launch { refreshQueueSnapshot(force = true) }
        scope.launch {
            // alpha.14：与上一帧 diff，只同步变化的任务。旧实现每帧
            // 全表 syncSealState（每任务一次 Room 查询），一个任务的
            // 进度跳动会放大成全队列 Room 读。
            var previousFrame: Map<Task, Task.State> = emptyMap()
            snapshotFlow { downloader.getTaskStateMap().toMap() }
                .collectLatest { map ->
                    val changed = map.filter { (sealTask, state) ->
                        previousFrame[sealTask] != state
                    }
                    previousFrame = map
                    for ((sealTask, state) in changed) {
                        runCatching { syncSealState(sealTask, state) }
                            .onFailure { Log.w(TAG, "同步 V2 状态失败：${sealTask.id}", it) }
                    }
                }
        }
    }

    // ------------------------------------------------------------------
    // 入队（UI → 调度器 → 泵 → V2）
    // ------------------------------------------------------------------

    /**
     * UI 入队：`DownloadTask` + 刚创建的 Seal `TaskWithState` 一起进。
     * 流程：应用层去重 → Room upsert（REPLACE）→ 挂起 Seal Task → 泵。
     * 去重命中时返回已存在的任务（不重复下载、不重复入队）。
     */
    suspend fun enqueuePair(
        task: DownloadTask,
        sealTaskWithState: TaskFactory.TaskWithState,
    ): Result<DownloadTask> = onIo {
        resultOrFailure {
            val existing = findNonTerminalDuplicate(task)
            if (existing != null) {
                Log.i(TAG, "去重命中：${task.normalizedUrl} 已有任务 ${existing.id}（${existing.status}），跳过入队")
                return@resultOrFailure Result.success(existing)
            }
            val enqueueResult = scheduler.enqueue(task)
            if (enqueueResult.isFailure) {
                return@resultOrFailure Result.failure(enqueueResult.exceptionOrNull()!!)
            }
            val stored = enqueueResult.getOrNull()!!
            // 第九轮改名持久化：Seal 偏好里的 newTitle 落到任务字段，
            // 暂停/继续/重启重建时恢复（格式页路径只传偏好不传任务字段）。
            val stem = sealTaskWithState.task.preferences.newTitle
                .takeIf { it.isNotBlank() }
            // 第十轮：定时/裁剪从 Seal 偏好落到任务字段，暂停/重启
            // 重建时恢复（格式页/配置页路径只传偏好不传任务字段）。
            val prefs = sealTaskWithState.task.preferences
            val merged = stored.copy(
                customFileStem = if (stem != null && stored.customFileStem == null) {
                    stem
                } else {
                    stored.customFileStem
                },
                scheduledAtMillis = stored.scheduledAtMillis
                    ?: prefs.scheduledAtMillis.takeIf { it > 0L },
                clipSections = stored.clipSections
                    ?: prefs.videoClips.takeIf { it.isNotEmpty() }?.let { clips ->
                        ClipPolicy.encode(
                            clips.map {
                                com.tidedl.core.queue.ClipSection(it.start, it.end)
                            }
                        )
                    },
                clipPrecise = stored.clipPrecise
                    ?: prefs.clipPrecise.takeIf { prefs.videoClips.isNotEmpty() },
                // 第十一轮字幕烧录同样落任务字段，暂停/重启后仍生效。
                burnSubtitle = stored.burnSubtitle
                    ?: prefs.burnSubtitle.takeIf { it },
            )
            val withStem = if (merged != stored) {
                merged.also { taskStore.upsert(it) }
            } else {
                stored
            }
            pendingSealTasks[withStem.id] = sealTaskWithState
            // 定时未到期：排 WorkManager 唤醒，泵门控不会提前启动。
            if (!SchedulePolicy.isDue(withStem.scheduledAtMillis, System.currentTimeMillis())) {
                ScheduledDownloadWorker.schedule(context, withStem.id, withStem.scheduledAtMillis)
            }
            refreshQueueSnapshot(force = true)
            pump()
            Result.success(withStem)
        }
    }

    /**
     * 图片任务入队（无请求列表版，第十一轮订阅图片模式）：泵执行时
     * 按任务重建请求列表（probe 抽图），与进程重启恢复同一路径。
     */
    suspend fun enqueueImageTaskForRebuild(
        task: DownloadTask,
    ): Result<DownloadTask> = enqueueImageTaskInternal(task, null)

    /** 图片子任务入队：去重 → Room upsert → 登记请求列表 → 泵。 */
    suspend fun enqueueImageTask(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>,
    ): Result<DownloadTask> = enqueueImageTaskInternal(task, requests)

    private suspend fun enqueueImageTaskInternal(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>?,
    ): Result<DownloadTask> = onIo {
        resultOrFailure {
            if (task.engine != EngineId.NATIVE_IMAGE) {
                return@resultOrFailure Result.failure(IllegalArgumentException("enqueueImageTask 只接受 NATIVE_IMAGE 任务"))
            }
            if (imageRunner == null) {
                return@resultOrFailure Result.failure(IllegalStateException("图片执行器未配置"))
            }
            val existing = findNonTerminalDuplicate(task)
            if (existing != null) {
                Log.i(TAG, "图片去重命中：${task.normalizedUrl} 已有任务 ${existing.id}（${existing.status}），跳过入队")
                return@resultOrFailure Result.success(existing)
            }
            val enqueueResult = scheduler.enqueue(task)
            if (enqueueResult.isFailure) {
                return@resultOrFailure Result.failure(enqueueResult.exceptionOrNull()!!)
            }
            val stored = enqueueResult.getOrNull()!!
            if (requests != null) {
                pendingImageRequests[stored.id] = requests
            }
            if (!SchedulePolicy.isDue(stored.scheduledAtMillis, System.currentTimeMillis())) {
                ScheduledDownloadWorker.schedule(context, stored.id, stored.scheduledAtMillis)
            }
            refreshQueueSnapshot(force = true)
            pump()
            Result.success(stored)
        }
    }

    /**
     * 第七轮重复下载检查（借鉴 YTDLnis 设计思路）：入队前按归一化链接 /
     * 站点+帖子 ID 查 Room 任务与下载历史，判定口径见 core DuplicatePolicy
     *（不同引擎、音频/视频、不同格式不互拦；失败/取消不拦）。
     * 返回判定与触发判定的已有记录（供 UI 显示标题）。
     */
    suspend fun duplicateCheck(
        candidate: DownloadCandidate,
    ): Pair<DuplicateDecision, ExistingDownload?> = onIo {
        val existing = mutableListOf<ExistingDownload>()
        taskStore.getAll().forEach { task ->
            existing += ExistingDownload(
                normalizedUrl = task.normalizedUrl,
                siteId = task.siteId,
                postId = task.postId,
                engine = task.engine,
                type = task.type,
                selectedFormatId = task.selectedFormatId,
                status = task.status,
                title = task.title,
            )
        }
        // 历史库（已完成文件）：videoUrl 归一化后参与匹配；历史无格式信息，
        // selectedFormatId 为空按预设同格式处理（判定口径见 core）。
        runCatching {
            com.tidedl.app.util.DatabaseUtil.getDownloadHistoryList().forEach { info ->
                val route = LinkRouter.route(info.videoUrl)
                existing += ExistingDownload(
                    normalizedUrl = route.normalizedUrl,
                    siteId = route.site?.id,
                    postId = route.postId,
                    engine = EngineId.YTDLP,
                    type = MediaKind.VIDEO,
                    selectedFormatId = null,
                    status = TaskStatus.COMPLETED,
                    title = info.videoTitle,
                )
            }
        }.onFailure { Log.w(TAG, "读取下载历史做重复检查失败，仅查任务表", it) }
        val decision = DuplicatePolicy.decide(candidate, existing)
        val match = if (decision == DuplicateDecision.ALLOW) {
            null
        } else {
            DuplicatePolicy.findMatch(candidate, existing)
        }
        decision to match
    }

    /**
     * 用户确认「仍要下载」后，清掉同链接已完成任务行，避免 Room 唯一索引
     * (normalizedUrl, engine, selectedFormatId) 把新任务 REPLACE 掉旧行
     * 造成映射孤儿。历史文件记录保留不动。
     */
    suspend fun clearCompletedDuplicates(candidate: DownloadCandidate) = onIo {
        taskStore.getAll()
            .filter { task ->
                task.status == TaskStatus.COMPLETED &&
                    task.engine == candidate.engine &&
                    (task.normalizedUrl == candidate.normalizedUrl ||
                        (candidate.siteId != null && candidate.postId != null &&
                            task.siteId == candidate.siteId && task.postId == candidate.postId))
            }
            .forEach { task ->
                idMap.lookupSealId(task.id)?.let { idMap.removeBySealId(it) }
                taskStore.deleteById(task.id)
            }
    }

    /**
     * 应用层去重预查（alpha.14 修复播放列表误杀）。
     *
     * 旧实现只按 (normalizedUrl, engine) 取第一条非终态任务——播放
     * 列表每条子任务同 URL 同引擎，第二条起全部被当重复吞掉。
     * 现在取全部候选，逐个按 core [isSameDownloadIdentity] 判定
     * （url+engine+type+selectedFormatId+playlistIndex 全同），
     * 全同才算重复；图片任务同理（同链接不同图集靠 type/engine
     * 与视频任务区分，同图集重复入队仍被拦）。
     */
    private fun findNonTerminalDuplicate(task: DownloadTask): DownloadTask? {
        return taskDao.findNonTerminalByUrl(task.normalizedUrl, task.engine.name)
            .map { it.toDownloadTask() }
            .firstOrNull { candidate ->
                candidate.id != task.id && isSameDownloadIdentity(candidate, task)
            }
    }

    /**
     * 泵：按 maxConcurrent（3）把 QUEUED 任务交给执行器。
     * - 先 peek 队首：图片任务走 OkHttp 图片执行器（异步 Job，不阻塞泵；
     *   takeNext 的 activeIds 记账与 V2 任务共享 3 并发预算）。
     * - YTDLP 任务：取出后挂起的 Seal Task 优先（刚入队的）；否则按 Room
     *   任务重建 Seal Task（恢复/重启路径；仅支持 VIDEO/AUDIO，PLAYLIST
     *   用 playlistIndex 重建，见 [buildSealTask]）。
     * - 注册 id 映射（失败则任务置 FAILED，不进 V2）→ enqueue 到 V2。
     */
    suspend fun pump() = onIo {
        pumpMutex.withLock {
            while (true) {
                // 第十轮：队首只看到期任务，未到期定时任务不堵队列。
                val now = System.currentTimeMillis()
                val head = taskStore.getByStatus(TaskStatus.QUEUED)
                    .filter { SchedulePolicy.isDue(it.scheduledAtMillis, now) }
                    .minByOrNull { it.createdAtMillis } ?: break
                if (head.engine == EngineId.NATIVE_IMAGE) {
                    if (imageRunner == null) {
                        Log.w(TAG, "泵跳过图片任务 ${head.id}（图片执行器未配置）")
                        break
                    }
                    val next = scheduler.takeNext() ?: break
                    runImageTask(next)
                    continue
                }
                val next = scheduler.takeNext() ?: break
                val pending = pendingSealTasks.remove(next.id)
                // 第九轮：暂停/失败后继续优先复用 V2 里原任务对象——
                // 其偏好含改名/批量设置，id 不变、id 映射不冲突；
                // 重建只读全局偏好会丢覆盖且偏好哈希变化导致映射冲突。
                val reused = if (pending == null) reuseSealTask(next) else null
                val sealWithState = pending ?: reused ?: try {
                    buildSealTask(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 重建读 MMKV 偏好（DownloadPreferences
                    // .createFromPreferences()）：偏好损坏 / DownloadUtil
                    // 初始化失败时抛的是 Error（ExceptionInInitializerError /
                    // NoClassDefFoundError），不是 Exception；只抓 Exception
                    // 会让整个泵崩掉、resume/retry 跟着抛。重建失败的约定
                    // 是任务置 FAILED，不杀泵。
                    Log.w(TAG, "重建 Seal Task 失败：${next.id}", e)
                    scheduler.onTaskFinished(next.id, null, ErrorCode.UNKNOWN.name, e.message ?: "重建任务失败")
                    continue
                }
                val registerResult = idMap.register(next.id, sealWithState.task.id)
                if (registerResult.isFailure) {
                    Log.w(TAG, "注册 id 映射失败：${next.id} ↔ ${sealWithState.task.id}，任务置 FAILED", registerResult.exceptionOrNull())
                    scheduler.onTaskFinished(next.id, null, ErrorCode.UNKNOWN.name, "id 映射注册失败：${registerResult.exceptionOrNull()?.message}")
                    continue
                }
                runCatching {
                    downloader.enqueue(sealWithState.task, sealWithState.state)
                }.onFailure {
                    Log.w(TAG, "enqueue 到 V2 失败：${next.id}", it)
                    scheduler.onTaskFinished(next.id, null, ErrorCode.UNKNOWN.name, it.message ?: "入队执行失败")
                }
            }
        }
    }

    /**
     * 图片子任务执行（异步 Job，不阻塞泵）。
     *
     * - 请求列表优先取入队时登记的；进程重启后登记已丢，改走重建
     *   （重跑 yt-dlp dump + 提取；重建失败则任务 FAILED，提示重新下载）。
     * - 进度经 scheduler.onProgress 写 Room（与 V2 任务同一事实来源）；
     *   全部成功 → 入库 + COMPLETED；部分失败 → FAILED（已下的图按
     *   文件去重跳过，重试只补失败的单项，不拖垮整组）；
     *   取消/暂停时 Room 已先行改状态，这里按现状跳过结算，不复活终态。
     */
    private fun runImageTask(task: DownloadTask) {
        val runner = imageRunner ?: return
        val job = scope.launch {
            // 不 remove：暂停后继续要复用同一请求列表续传；
            // 结算（成功/失败）时再清，见下方。
            val requests = pendingImageRequests[task.id]
                ?: runner.rebuildRequests(task)?.also { pendingImageRequests[task.id] = it }
            if (requests.isNullOrEmpty()) {
                FailedLinkStore.record(
                    task.sourceUrl, task.normalizedUrl,
                    "image list lost", task.title, "image",
                )
                Log.w(TAG, "图片任务无请求列表，重建失败：${task.id}")
                scheduler.onTaskFinished(
                    task.id,
                    null,
                    ErrorCode.UNKNOWN.name,
                    "图片清单已丢失，请删除任务后重新下载",
                )
                return@launch
            }
            val result = try {
                runner.run(task, requests) { progress ->
                    val current = taskStore.getById(task.id)
                    // core onProgress 不再通知监听（防泵风暴），
                    // 快照进度靠这里节流刷新（500ms）。
                    refreshQueueSnapshot()
                    scheduler.onProgress(
                        task.id,
                        progress.downloadedBytes,
                        progress.totalBytes,
                        progress.fraction ?: (current?.progress ?: 0f),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "图片任务执行异常：${task.id}", e)
                scheduler.onTaskFinished(task.id, null, ErrorCode.UNKNOWN.name, "图片下载异常：${e.message ?: "未知错误"}")
                return@launch
            }
            // 取消/暂停时 Room 已先行改状态：按现状跳过结算，不复活终态。
            // 暂停保留请求列表供继续续传；取消清掉。
            val current = taskStore.getById(task.id)
            if (current?.status == TaskStatus.CANCELLED || current?.status == TaskStatus.PAUSED) {
                if (current.status == TaskStatus.CANCELLED) {
                    pendingImageRequests.remove(task.id)
                }
                Log.i(TAG, "图片任务 ${task.id} 已是 ${current.status}，跳过结算")
                return@launch
            }
            pendingImageRequests.remove(task.id)
            when {
                result.cancelled -> {
                    if (current?.status == TaskStatus.DOWNLOADING) {
                        scheduler.onTaskFinished(task.id, null, null, null)
                    }
                }
                result.allSucceeded -> {
                    FailedLinkStore.clearFor(task.normalizedUrl)
                    runner.completeToLibrary(task, result)
                    scheduler.onTaskFinished(task.id, result.outputDir, null, null)
                }
                else -> {
                    FailedLinkStore.record(
                        task.sourceUrl, task.normalizedUrl,
                        "images ${result.completedCount} ok, ${result.failedCount} failed",
                        task.title, "image",
                    )
                    scheduler.onTaskFinished(
                        task.id,
                        null,
                        ErrorCode.UNKNOWN.name,
                        "图片 ${result.completedCount} 张成功、${result.failedCount} 张失败，可重试补下" +
                            (result.failed.firstOrNull()?.message?.let { "：$it" } ?: ""),
                    )
                }
            }
        }
        activeImageJobs[task.id] = job
        job.invokeOnCompletion { activeImageJobs.remove(task.id) }
    }

    /**
     * 停掉在途图片下载（执行 + 协程）；无在途时为空操作。
     * 暂停时保留请求列表（keepRequests），继续时直接续传
     * （.part + Range），不必重新 probe 抽图；取消/删除才清掉。
     */
    private fun stopImageExecution(taskId: String, keepRequests: Boolean = false) {
        if (!keepRequests) pendingImageRequests.remove(taskId)
        imageRunner?.cancel(taskId)
        activeImageJobs[taskId]?.cancel()
    }

    /**
     * 复用 V2 中原 Seal 任务（暂停/失败后继续）：偏好原样保留
     * （改名/批量/格式），状态按原动作恢复——下载中被暂停且已有
     * VideoInfo 时直接 ReadyWithInfo（跳过重复解析，.part 续传），
     * 否则 Idle 重新解析。V2 里没有（进程重启）返回 null 走重建。
     */
    private fun reuseSealTask(task: DownloadTask): TaskFactory.TaskWithState? {
        val sealId = idMap.lookupSealId(task.id) ?: return null
        val entry = downloader.getTaskStateMap().entries
            .firstOrNull { it.key.id == sealId } ?: return null
        val (sealTask, state) = entry
        val action = when (val ds = state.downloadState) {
            is Task.DownloadState.Canceled -> ds.action
            is Task.DownloadState.Error -> ds.action
            else -> return null // 还在跑/已完成，不复用（防重复执行）
        }
        val newState = if (action == Task.RestartableAction.Download && state.videoInfo != null) {
            state.copy(downloadState = Task.DownloadState.ReadyWithInfo)
        } else {
            state.copy(downloadState = Task.DownloadState.Idle, videoInfo = null)
        }
        return TaskFactory.TaskWithState(sealTask, newState)
    }

    /** 按 Room 任务重建 Seal Task（恢复/重启路径）。 */
    private fun buildSealTask(task: DownloadTask): TaskFactory.TaskWithState {
        val global = DownloadPreferences.createFromPreferences()
        val preferences = global.copy(
            formatIdString = task.selectedFormatId ?: "",
            extractAudio = task.extractAudioOverride ?: (task.type == MediaKind.AUDIO),
            // 第九轮每任务覆盖恢复：改名/批量模板/高度/码率/子目录。
            newTitle = task.customFileStem ?: "",
            outputTemplate = task.outputTemplateOverride ?: global.outputTemplate,
            videoResolution = task.videoResolutionCode ?: global.videoResolution,
            audioQuality = task.audioQualityCode ?: global.audioQuality,
            subdirectoryPlaylistTitle = task.playlistSubdirOverride
                ?: global.subdirectoryPlaylistTitle,
            downloadPlaylist = task.type == MediaKind.PLAYLIST || global.downloadPlaylist,
            // 第十轮裁剪恢复；定时已到期才会被泵放行，重建不再带定时。
            videoClips = ClipPolicy.decode(task.clipSections).map {
                com.tidedl.app.util.VideoClip(it.startSec, it.endSec)
            },
            clipPrecise = task.clipPrecise ?: false,
            burnSubtitle = task.burnSubtitle ?: false,
            scheduledAtMillis = 0L,
        )
        val type = when (task.type) {
            MediaKind.PLAYLIST -> Task.TypeInfo.Playlist(task.playlistIndex ?: 0)
            else -> Task.TypeInfo.URL
        }
        // alpha.14 重启恢复修复：Seal Task 默认 id 含 preferences.hashCode()，
        // 用户改过全局偏好后重建出的 id 与已映射 sealId 不同，
        // idMap.register 冲突 → 任务被置 FAILED。已映射时显式传回原
        // sealId（Task 构造支持 id 参数），register 变幂等成功；
        // 未映射（首次执行）才用默认生成 id。改动最小且语义对：
        // id 是执行期键（进程/通知），偏好变化不该换执行身份。
        val mappedSealId = idMap.lookupSealId(task.id)
        val sealTask = if (mappedSealId != null) {
            Task(
                url = task.normalizedUrl,
                preferences = preferences,
                type = type,
                id = mappedSealId,
            )
        } else {
            Task(
                url = task.normalizedUrl,
                preferences = preferences,
                type = type,
            )
        }
        // hasInfo=true 只表示“曾经拿到过信息”，VideoInfo 本身不持久化，
        // 故重建后仍需重新 fetchInfo（Idle），标记丢失的后果仅是多跑一次解析。
        val state = Task.State(
            Task.DownloadState.Idle,
            null,
            Task.ViewState(url = task.normalizedUrl, title = task.title ?: task.normalizedUrl),
        )
        return TaskFactory.TaskWithState(sealTask, state)
    }

    // ------------------------------------------------------------------
    // 暂停 / 恢复 / 取消 / 重试 / 删除（Room 先行，V2 随后）
    // ------------------------------------------------------------------

    /** 暂停：Room 先 PAUSED（进度保留），再停 V2 执行 / 图片下载。 */
    suspend fun pauseTask(taskId: String): Result<DownloadTask> = onIo {
        resultOrFailure {
            val result = scheduler.pause(taskId)
            if (result.isFailure) return@resultOrFailure result
            stopImageExecution(taskId, keepRequests = true)
            idMap.lookupSealId(taskId)?.let { sealId ->
                runCatching { downloader.cancel(sealId) }
                    .onFailure { Log.w(TAG, "暂停时停 V2 失败：$taskId", it) }
            }
            refreshQueueSnapshot(force = true)
            // 暂停释放并发名额：泵立刻把排队任务顶上来。
            pump()
            result
        }
    }

    /** 恢复：Room PAUSED→QUEUED，再泵（重建 Seal Task 交给 V2）。 */
    suspend fun resumeTask(taskId: String): Result<DownloadTask> = onIo {
        resultOrFailure {
            // 手动继续 = 立即开始，清掉定时（否则继续后还要等到点）。
            clearScheduleInternal(taskId)
            val result = scheduler.resume(taskId)
            if (result.isFailure) return@resultOrFailure result
            pump()
            result
        }
    }

    /** 取消：Room 先 CANCELLED（进度保留），再停 V2 执行、清进程、停图片下载。 */
    suspend fun cancelTask(taskId: String): Result<DownloadTask> = onIo {
        resultOrFailure {
            val result = scheduler.cancel(taskId)
            if (result.isFailure) return@resultOrFailure result
            pendingSealTasks.remove(taskId)
            ScheduledDownloadWorker.cancel(context, taskId)
            stopImageExecution(taskId)
            idMap.lookupSealId(taskId)?.let { sealId ->
                runCatching { downloader.cancel(sealId) }
                    .onFailure { Log.w(TAG, "取消时停 V2 失败：$taskId", it) }
            }
            result
        }
    }

    /** 重试：Room FAILED→QUEUED（retryCount+1），再泵。 */
    suspend fun retryTask(taskId: String): Result<DownloadTask> = onIo {
        resultOrFailure {
            clearScheduleInternal(taskId)
            val result = scheduler.retry(taskId)
            if (result.isFailure) return@resultOrFailure result
            pump()
            result
        }
    }

    /**
     * 删除（alpha.14 修复删运行中任务卡死队列）：
     * 1. 先停执行——V2 cancel（杀 yt-dlp/烧录进程、落 Canceled）+
     *    图片 stop，复用 cancelTask 的停止语义；旧实现只从 V2 map
     *    移除条目，进程还在跑、回调回来 NPE。
     * 2. 回收调度名额——scheduler.forget(taskId) 清 activeIds 并
     *    通知队列变化。旧实现删满并发数个运行中任务后名额永不释放，
     *    takeNext 恒返回 null，队列永久卡死。
     * 3. 再删 V2 条目、id 映射、Room 行，最后泵顶上排队任务。
     * 返回 Room 是否删掉了该任务。
     */
    suspend fun removeTask(taskId: String): Boolean = onIo {
        try {
            pendingSealTasks.remove(taskId)
            ScheduledDownloadWorker.cancel(context, taskId)
            stopImageExecution(taskId)
            val sealId = idMap.lookupSealId(taskId)
            if (sealId != null) {
                runCatching { downloader.cancel(sealId) }
                    .onFailure { Log.w(TAG, "删除时停 V2 执行失败：$taskId", it) }
            }
            // 回收并发名额（core forget：只清记账+通知，不改任务状态，
            // 随后删行；顺序不可反，forget 要读任务行发通知）。
            runCatching { scheduler.forget(taskId) }
                .onFailure { Log.w(TAG, "删除时回收调度名额失败：$taskId", it) }
            if (sealId != null) {
                val sealTask = downloader.getTaskStateMap().keys.firstOrNull { it.id == sealId }
                if (sealTask != null) {
                    runCatching { downloader.remove(sealTask) }
                        .onFailure { Log.w(TAG, "删除时从 V2 移除失败：$taskId", it) }
                }
                idMap.removeBySealId(sealId)
            }
            lastKnownStatus.remove(taskId)
            val deleted = taskStore.deleteById(taskId)
            refreshQueueSnapshot(force = true)
            pump()
            deleted
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "删除任务失败：$taskId", e)
            false
        }
    }

    // ------------------------------------------------------------------
    // Seal Task 视角的入口（下载页、通知）
    // ------------------------------------------------------------------

    /** 下载页取消：先查映射走调度器取消；查不到则直接停 V2（兜底）。 */
    suspend fun cancelSealTask(sealTask: Task): Boolean = onIo {
        try {
            val taskId = idMap.lookupTaskId(sealTask.id)
            if (taskId != null) {
                cancelTask(taskId).isSuccess
            } else {
                runCatching { downloader.cancel(sealTask) }.getOrDefault(false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "下载页取消失败：${sealTask.id}", e)
            false
        }
    }

    /**
     * 下载页暂停（第九轮）：查映射走调度器暂停（Room PAUSED +
     * 停 yt-dlp 进程/图片下载，.part 保留）；未映射任务（自定义
     * 命令等）无暂停语义，返回 false 由 UI 提示，不假装暂停。
     */
    suspend fun pauseSealTask(sealTask: Task): Boolean = onIo {
        try {
            val taskId = idMap.lookupTaskId(sealTask.id) ?: return@onIo false
            pauseTask(taskId).isSuccess
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "下载页暂停失败：${sealTask.id}", e)
            false
        }
    }

    /**
     * 下载页恢复/重试：按 Room 状态分流——PAUSED 走 resume、
     * FAILED 走 retry（此前 FAILED 也走 resume 必失败后回落 V2
     * restart，Room 状态与执行脱节）；查不到映射则 V2 restart 兜底。
     */
    suspend fun resumeSealTask(sealTask: Task) = onIo {
        try {
            val taskId = idMap.lookupTaskId(sealTask.id)
            if (taskId != null) {
                when (taskStore.getById(taskId)?.status) {
                    TaskStatus.PAUSED -> resumeTask(taskId)
                    TaskStatus.FAILED -> retryTask(taskId)
                    else -> runCatching { downloader.restart(sealTask) }
                        .onFailure { Log.w(TAG, "V2 restart 失败：${sealTask.id}", it) }
                }
            } else {
                runCatching { downloader.restart(sealTask) }
                    .onFailure { Log.w(TAG, "V2 restart 失败：${sealTask.id}", it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "下载页恢复失败：${sealTask.id}", e)
        }
    }

    /** 下载页删除：先查映射走调度器删除；查不到则 V2 remove（兜底）。 */
    suspend fun removeSealTask(sealTask: Task): Boolean = onIo {
        try {
            val taskId = idMap.lookupTaskId(sealTask.id)
            if (taskId != null) {
                removeTask(taskId)
            } else {
                runCatching { downloader.remove(sealTask) }.getOrDefault(false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "下载页删除失败：${sealTask.id}", e)
            false
        }
    }

    /**
     * 通知栏取消（按 sealId）：查映射走调度器取消；查不到则 V2 cancel（兜底）。
     * 通知的 fallback（destroyProcessById + legacy onProcessCanceled）仍在
     * [com.tidedl.app.receiver.NotificationActionReceiver] 里，适配器返回
     * false 时继续走那条路。
     */
    suspend fun cancelBySealId(sealId: String): Boolean = onIo {
        try {
            val taskId = idMap.lookupTaskId(sealId)
            if (taskId != null) {
                cancelTask(taskId).isSuccess
            } else {
                runCatching { downloader.cancel(sealId) }.getOrDefault(false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "通知栏取消失败：$sealId", e)
            false
        }
    }

    // ------------------------------------------------------------------
    // 断点恢复（启动时）
    // ------------------------------------------------------------------

    /**
     * 杀进程后重启：DOWNLOADING→QUEUED（.part 保留，续传可用），
     * PAUSED/FAILED 保持；随后泵自动续跑恢复的任务。
     */
    suspend fun recoverAfterRestart(): RecoveryReport = onIo {
        try {
            val report = scheduler.recoverAfterRestart(taskStore.getRecoverable())
            Log.i(
                TAG,
                "断点恢复：重新入队 ${report.requeuedIds.size}，保持暂停 ${report.keptPausedIds.size}，保持失败 ${report.keptFailedIds.size}",
            )
            // 第十轮：未到期定时任务重启后重排 WorkManager 唤醒
            // （WorkManager 本身持久化，这里幂等补排防厂商清理）。
            taskStore.getByStatus(TaskStatus.QUEUED)
                .filter { !SchedulePolicy.isDue(it.scheduledAtMillis, System.currentTimeMillis()) }
                .forEach {
                    ScheduledDownloadWorker.schedule(context, it.id, it.scheduledAtMillis)
                }
            refreshQueueSnapshot(force = true)
            pump()
            report
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "断点恢复失败（本次启动不续跑旧任务）", e)
            RecoveryReport(emptyList(), emptyList(), emptyList())
        }
    }

    // ------------------------------------------------------------------
    // V2 → Room 状态同步（执行期镜像 → 事实来源）
    // ------------------------------------------------------------------

    /**
     * 把 V2 的一个任务状态同步到 Room。
     * - 未映射的任务（自定义命令、阶段 1 之前入队的）跳过；
     * - Idle / ReadyWithInfo 是执行前的瞬态，Room 已是 DOWNLOADING，
     *   忽略，避免“刚启动的任务被错误标记为失败”；
     * - FetchingInfo / Running：只更新进度（V2 不给字节数，沿用 Room
     *   已有值；progress 为 -1f（未定）时跳过）；
     * - Completed：按 filePath 完成（filePath 为 null 时用 Room 已有
     *   outputPath 或空串，状态仍是完成）；
     * - Error：按错误失败；Canceled：按 pausedMarker 决定是 PAUSED
     *   还是 CANCELLED；终态操作均幂等（Room 已终态时返回 null，忽略）。
     */
    fun syncSealState(sealTask: Task, state: Task.State) {
        val taskId = idMap.lookupTaskId(sealTask.id) ?: return
        val roomTask = taskStore.getById(taskId) ?: return
        val mirror = toMirror(state.downloadState) ?: return
        val context = SealReadContext(
            pausedMarker = roomTask.status == TaskStatus.PAUSED,
            hasInfo = roomTask.hasInfo,
        )
        when (mirror) {
            is SealDownloadState.Idle, is SealDownloadState.ReadyWithInfo -> {
                // 瞬态：Room 已是 DOWNLOADING，忽略。
            }
            is SealDownloadState.FetchingInfo, is SealDownloadState.Running -> {
                if (mirror is SealDownloadState.Running && mirror.progress < 0f) return
                val progress = (mirror as? SealDownloadState.Running)?.progress
                    ?: roomTask.progress
                refreshQueueSnapshot()
                scheduler.onProgress(
                    taskId,
                    downloadedBytes = roomTask.downloadedBytes,
                    totalBytes = null,
                    progress = progress,
                )
            }
            is SealDownloadState.Completed -> {
                val outputPath = mirror.filePath ?: roomTask.outputPath ?: ""
                scheduler.onTaskFinished(taskId, outputPath, null, null)
            }
            is SealDownloadState.Error -> {
                // Error 只有 action，无 throwable（原文在序列化里已丢）：
                // 用通用文案，不伪造错误原文。
                scheduler.onTaskFinished(
                    taskId,
                    null,
                    ErrorCode.UNKNOWN.name,
                    "下载失败",
                )
            }
            is SealDownloadState.Canceled -> {
                val applied = StateMapping.applySealState(roomTask.status, mirror, context)
                if (applied.isSuccess) {
                    when (applied.getOrNull()) {
                        TaskStatus.CANCELLED -> scheduler.cancel(taskId)
                        TaskStatus.PAUSED -> Unit // 已是 PAUSED，无操作
                        else -> Unit
                    }
                } else {
                    Log.w(TAG, "Canceled 同步被拒（${roomTask.status}）：${applied.exceptionOrNull()?.message}")
                }
            }
        }
    }

    /** Seal `DownloadState` → core `SealDownloadState`（纯映射）。 */
    private fun toMirror(state: Task.DownloadState): SealDownloadState? = when (state) {
        is Task.DownloadState.Idle -> SealDownloadState.Idle
        is Task.DownloadState.FetchingInfo -> SealDownloadState.FetchingInfo(state.taskId)
        is Task.DownloadState.ReadyWithInfo -> SealDownloadState.ReadyWithInfo
        is Task.DownloadState.Running -> SealDownloadState.Running(
            sealTaskId = state.taskId,
            progress = state.progress,
            progressText = state.progressText,
        )
        is Task.DownloadState.Canceled -> SealDownloadState.Canceled(
            action = toRestartableAction(state.action),
            progress = state.progress,
        )
        is Task.DownloadState.Error -> SealDownloadState.Error(
            action = toRestartableAction(state.action),
        )
        is Task.DownloadState.Completed -> SealDownloadState.Completed(state.filePath)
    }

    private fun toRestartableAction(action: Task.RestartableAction): SealRestartableAction =
        when (action) {
            Task.RestartableAction.FetchInfo -> SealRestartableAction.FetchInfo
            Task.RestartableAction.Download -> SealRestartableAction.Download
        }

    // ------------------------------------------------------------------
    // 第十轮定时管理（列表可见可改期/取消/立即开始）
    // ------------------------------------------------------------------

    private fun clearScheduleInternal(taskId: String) {
        val task = taskStore.getById(taskId) ?: return
        if (task.scheduledAtMillis != null) {
            taskStore.upsert(task.copy(scheduledAtMillis = null))
        }
        ScheduledDownloadWorker.cancel(context, taskId)
    }

    /** 改期/设定时：仅排队/暂停任务可改；校验口径见 SchedulePolicy。 */
    suspend fun scheduleTask(taskId: String, scheduledAtMillis: Long): Result<DownloadTask> = onIo {
        resultOrFailure {
            SchedulePolicy.validate(scheduledAtMillis, System.currentTimeMillis())?.let {
                return@resultOrFailure Result.failure(IllegalArgumentException(it))
            }
            val task = taskStore.getById(taskId)
                ?: return@resultOrFailure Result.failure(NoSuchElementException("任务不存在"))
            if (task.status != TaskStatus.QUEUED && task.status != TaskStatus.PAUSED) {
                return@resultOrFailure Result.failure(
                    IllegalStateException("只有排队/暂停任务可设定时")
                )
            }
            // 暂停任务设定时：回到 QUEUED 等到点（暂停语义让位于定时）。
            val updated = task.copy(
                scheduledAtMillis = scheduledAtMillis,
                status = TaskStatus.QUEUED,
            )
            taskStore.upsert(updated)
            ScheduledDownloadWorker.schedule(context, taskId, scheduledAtMillis)
            refreshQueueSnapshot(force = true)
            Result.success(updated)
        }
    }

    /** 取消定时并立即开始（清定时 + 泵放行）。 */
    suspend fun startScheduledNow(taskId: String): Result<DownloadTask> = onIo {
        resultOrFailure {
            val task = taskStore.getById(taskId)
                ?: return@resultOrFailure Result.failure(NoSuchElementException("任务不存在"))
            clearScheduleInternal(taskId)
            val updated = taskStore.getById(taskId) ?: task
            refreshQueueSnapshot(force = true)
            pump()
            Result.success(updated)
        }
    }

    // ------------------------------------------------------------------
    // 回退开关（M1_INTEGRATION.md §9：关掉即回 stage-0）
    // ------------------------------------------------------------------

    /**
     * 请求回滚到 stage-0（V2 直连 + MMKV 备份）。
     * 守卫在 [BackupRestoreGate]：Room 里还有未完成任务时拒绝（不丢任务），
     * 调用方应先让用户完成/取消这些任务。成功后清掉迁移标记，下次接管
     * 会重新迁移 MMKV 备份（幂等）。
     */
    suspend fun requestRollback(): Result<Unit> = onIo {
        resultOrFailure {
            val count = taskDao.countNonTerminal()
            val result = gate.rollbackToStage0(count)
            if (result.isFailure) return@resultOrFailure result
            context.getSharedPreferences(
                SharedPrefsRestoreModeStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            ).edit().putBoolean(SharedPrefsRestoreModeStore.KEY_MMKV_MIGRATED, false).apply()
            Result.success(Unit)
        }
    }

    /**
     * 回滚后重新接管：供设置页开关“开”时调用。接管失败时返回 failure，
     * 保持 LEGACY_RESTORE。
     */
    suspend fun requestTakeover(): Result<Unit> = onIo {
        resultOrFailure {
            gate.takeoverByScheduler()
        }
    }

    // ------------------------------------------------------------------
    // 构建辅助：UI 入队时从路由结果建 DownloadTask
    // ------------------------------------------------------------------

    /**
     * 从路由结果建 [DownloadTask]（UI 入队用）。执行引擎恒为 YTDLP
     *（经 V2 委托）；`hasInfo` 标记调用方传入的 videoInfo 是否存在。
     */
    fun buildDownloadTask(
        route: com.tidedl.core.router.RouteResult,
        extractAudio: Boolean,
        selectedFormatId: String?,
        title: String?,
        author: String?,
        thumbnailUrl: String?,
        postId: String?,
        hasInfo: Boolean,
        customFileStem: String? = null,
        scheduledAtMillis: Long? = null,
        clipSections: String? = null,
        clipPrecise: Boolean? = null,
        burnSubtitle: Boolean? = null,
    ): DownloadTask {
        val kind = when {
            route.kind == MediaKind.PLAYLIST -> MediaKind.PLAYLIST
            extractAudio -> MediaKind.AUDIO
            else -> route.kind
        }
        return DownloadTask(
            id = DownloadTask.generateId(),
            sourceUrl = route.inputUrl,
            normalizedUrl = route.normalizedUrl,
            engine = EngineId.YTDLP,
            type = kind,
            siteId = route.site?.id,
            title = title,
            author = author,
            thumbnailUrl = thumbnailUrl,
            postId = postId ?: route.postId,
            selectedFormatId = selectedFormatId?.ifBlank { null },
            hasInfo = hasInfo,
            customFileStem = customFileStem?.ifBlank { null },
            scheduledAtMillis = scheduledAtMillis?.takeIf { it > 0L },
            clipSections = clipSections?.ifBlank { null },
            clipPrecise = clipPrecise,
            burnSubtitle = burnSubtitle,
        )
    }

    /** 调度器是否处于接管状态（供设置页开关显示）。 */
    fun isSchedulerOwned(): Boolean = gate.schedulerOwnsRestore
}
