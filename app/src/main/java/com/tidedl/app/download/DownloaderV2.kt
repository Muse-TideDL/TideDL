package com.tidedl.app.download

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.tidedl.app.App
import com.tidedl.app.R
import com.tidedl.app.download.Task.DownloadState
import com.tidedl.app.download.Task.DownloadState.Canceled
import com.tidedl.app.download.Task.DownloadState.Completed
import com.tidedl.app.download.Task.DownloadState.Error
import com.tidedl.app.download.Task.DownloadState.FetchingInfo
import com.tidedl.app.download.Task.DownloadState.Idle
import com.tidedl.app.download.Task.DownloadState.ReadyWithInfo
import com.tidedl.app.download.Task.DownloadState.Running
import com.tidedl.app.download.Task.RestartableAction.Download
import com.tidedl.app.download.Task.RestartableAction.FetchInfo
import com.tidedl.app.download.Task.TypeInfo
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.FileUtil
import com.tidedl.app.util.NotificationUtil
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.tidedl.FailedLinkStore
import com.tidedl.app.util.VideoInfo
import com.tidedl.core.router.LinkRouter
import com.yausername.youtubedl_android.YoutubeDL
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.set
import kotlin.math.abs
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent

private const val TAG = "DownloaderV2"

private const val MAX_CONCURRENCY = 3

/** 进度回调节流窗口：窗口内增量不足 0.5 个百分点则丢弃（终态强制放行）。 */
private const val PROGRESS_THROTTLE_MS = 300L
private const val PROGRESS_MIN_DELTA_PERCENT = 0.5f

/** MMKV 任务备份 debounce 窗口（未接管时；状态迁移强制 flush）。 */
private const val BACKUP_DEBOUNCE_MS = 1_000L

interface DownloaderV2 {
    fun getTaskStateMap(): SnapshotStateMap<Task, Task.State>

    fun cancel(task: Task): Boolean

    fun cancel(taskId: String): Boolean {
        return getTaskStateMap().keys.find { it.id == taskId }?.let { cancel(it) } ?: false
    }

    fun restart(task: Task)

    /** Enqueue a [Task] with an empty [Task.State] */
    fun enqueue(task: Task)

    fun enqueue(task: Task, state: Task.State)

    fun enqueue(taskWithState: TaskFactory.TaskWithState) {
        val (task, state) = taskWithState
        enqueue(task, state)
    }

    fun remove(task: Task): Boolean
}

internal object FakeDownloaderV2 : DownloaderV2 {
    override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
        return mutableStateMapOf()
    }

    override fun cancel(task: Task): Boolean {
        return false
    }

    override fun restart(task: Task) {}

    override fun enqueue(task: Task) {}

    override fun enqueue(task: Task, state: Task.State) {}

    override fun remove(task: Task): Boolean {
        return true
    }
}

/**
 * TODO:
 *     - Notification
 *     - Custom commands
 *     - States for ViewModels
 */
@OptIn(FlowPreview::class)
class DownloaderV2Impl(
    private val appContext: Context,
    /** 阶段 1：是否允许从 MMKV 备份恢复任务。接管后为 false（恢复只走 Room）。 */
    private val shouldRestoreFromBackup: () -> Boolean = { true },
) : DownloaderV2, KoinComponent {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val taskStateMap = mutableStateMapOf<Task, Task.State>()
    private val snapshotFlow = snapshotFlow { taskStateMap.toMap() }

    /** 进度节流记账：taskId → (上次放行时刻, 上次放行百分比)。 */
    private val lastProgressEmit = ConcurrentHashMap<String, Pair<Long, Float>>()

    init {
        scope.launch(Dispatchers.Default) {
            snapshotFlow
                // alpha.14：每轮 runCatching 隔离——一轮异常（如某任务状态
                // 不符）不得杀掉收集协程，否则调度/前台服务启停永久停摆。
                .onEach {
                    runCatching { doYourWork() }
                        .onFailure { e -> Log.w(TAG, "doYourWork 异常（已隔离，调度继续）", e) }
                }
                .map { it.countRunning() }
                .distinctUntilChanged()
                .collect {
                    runCatching { if (it > 0) App.startService() else App.stopService() }
                        .onFailure { e -> Log.w(TAG, "前台服务启停异常（已隔离）", e) }
                }
        }

        scope.launch(Dispatchers.IO) {
            // 阶段 1 排序：先等 TideDlBootstrap 就绪（MMKV 一次性迁移 + 接管
            // 已完成），再决定是否从 MMKV 恢复。接管后 V2 启动为空，恢复只走
            // Room；接管失败/回滚时仍走 MMKV 恢复兜底。避免启动时两边同时
            // 恢复导致任务重复。
            // 2026-12-10 修复：awaitReady() 带 15s 超时——启动信号丢了也不
            // 能把下载永久卡死；超时后按当前恢复模式继续（未接管时
            // shouldRestoreFromBackup() 为 true，走 MMKV 恢复兜底）。
            val ready = com.tidedl.app.tidedl.TideDlBootstrap.awaitReady()
            if (!ready) {
                Log.w(TAG, "等 TideDL 启动就绪信号超时（15s），按当前恢复模式继续，不阻塞下载")
            }
            if (shouldRestoreFromBackup()) {
                enqueueFromBackup()
            }

            // alpha.14 备份写放大修复：
            // - scheduler 已接管（shouldRestoreFromBackup()==false）时
            //   MMKV 备份根本不会被读，进度每跳都全量 JSON 编码写入纯属
            //   浪费，直接跳过；
            // - 未接管（LEGACY_RESTORE 兜底）时 debounce：纯进度变化
            //   最多 1s 写一次；暂停/取消/失败/完成（任务消失）等状态
            //   迁移强制立即 flush，杀进程不丢终态。
            var lastBackupWriteMillis = 0L
            var pendingBackup: Map<Task, Task.State>? = null
            var pendingBackupJob: kotlinx.coroutines.Job? = null
            var previousBackupStates: Map<String, DownloadState> = emptyMap()
            snapshotFlow
                .map { it.filter { entry -> entry.value.downloadState !is Completed } }
                .distinctUntilChanged()
                .collect { map ->
                    runCatching {
                        if (!shouldRestoreFromBackup()) return@runCatching
                        val statesById =
                            map.entries.associate { it.key.id to it.value.downloadState }
                        val stateTransition =
                            statesById.keys != previousBackupStates.keys ||
                                statesById.any { (id, state) ->
                                    val prev = previousBackupStates[id]
                                    // 只看状态类别迁移（进度数值变化不算）。
                                    prev == null || prev::class != state::class
                                }
                        previousBackupStates = statesById
                        val now = System.currentTimeMillis()
                        if (stateTransition ||
                            now - lastBackupWriteMillis >= BACKUP_DEBOUNCE_MS
                        ) {
                            pendingBackupJob?.cancel()
                            pendingBackup = null
                            lastBackupWriteMillis = now
                            PreferenceUtil.encodeTaskListBackup(map)
                        } else {
                            pendingBackup = map
                            if (pendingBackupJob?.isActive != true) {
                                pendingBackupJob = scope.launch(Dispatchers.IO) {
                                    delay(BACKUP_DEBOUNCE_MS)
                                    pendingBackup?.let { pending ->
                                        pendingBackup = null
                                        lastBackupWriteMillis =
                                            System.currentTimeMillis()
                                        if (shouldRestoreFromBackup()) {
                                            PreferenceUtil.encodeTaskListBackup(pending)
                                        }
                                    }
                                }
                            }
                        }
                    }.onFailure { Log.w(TAG, "任务列表备份写入异常（已隔离）", it) }
                }
        }
    }

    private fun enqueueFromBackup() {
        val taskList =
            PreferenceUtil.decodeTaskListBackup()
                .filter { it.value.downloadState !is Completed }
                .mapValues { (_, state) ->
                    val preState = state.downloadState
                    val downloadState =
                        when (preState) {
                            is FetchingInfo,
                            Idle -> {
                                Canceled(action = FetchInfo)
                            }
                            is Running -> {
                                Canceled(action = Download, progress = preState.progress)
                            }

                            ReadyWithInfo -> {
                                Canceled(action = Download, progress = null)
                            }
                            else -> {
                                preState
                            }
                        }
                    state.copy(downloadState = downloadState)
                }
        taskList.forEach(::enqueue)
    }

    private fun Map<Task, Task.State>.countRunning(): Int = count { (_, state) ->
        state.downloadState is Running || state.downloadState is FetchingInfo
    }

    override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
        return taskStateMap
    }

    override fun enqueue(task: Task) {
        taskStateMap +=
            task to Task.State(Idle, null, Task.ViewState(url = task.url, title = task.url))
    }

    override fun enqueue(task: Task, state: Task.State) {
        // alpha.14：同 sealId 已有条目时先处理旧条目——重建任务复用
        // 已映射 sealId（见 Adapter.buildSealTask）后，Task 对象可能
        // 与旧条目不相等（偏好变了），若直接 += 会出现同 id 双条目，
        // cancel(taskId) 可能停错一个。旧条目还在跑则跳过重复入队；
        // 已终态/取消则移除旧条目再入队。
        val existing =
            taskStateMap.entries.firstOrNull { it.key.id == task.id && it.key != task }
        if (existing != null) {
            val existingState = existing.value.downloadState
            if (existingState is Running || existingState is FetchingInfo) {
                Log.w(TAG, "同 id 任务已在执行，跳过重复入队：${task.id}")
                return
            }
            taskStateMap.remove(existing.key)
        }
        taskStateMap += task to state
    }

    /**
     * Noted the caller is responsible for stopping the [task] before removing it
     *
     * @return true if the task was removed
     */
    override fun remove(task: Task): Boolean {
        lastProgressEmit.remove(task.id)
        if (taskStateMap.contains(task)) {
            taskStateMap.remove(task)
            return true
        }
        return false
    }

    override fun cancel(task: Task): Boolean = task.cancelImpl()

    override fun restart(task: Task) {
        task.restartImpl()
    }

    /**
     * alpha.14 安全状态访问：任务被删除后在途回调仍可能回来，
     * 旧实现 `taskStateMap[this]!!` 直接 NPE。改为空安全：读不到
     * 返回 null，写入时条目已不在则丢弃（不复活已删任务）。
     */
    private var Task.state: Task.State?
        get() = taskStateMap[this]
        set(value) {
            if (value != null && taskStateMap.containsKey(this)) {
                taskStateMap[this] = value
            }
        }

    private var Task.downloadState: DownloadState?
        get() = state?.downloadState
        set(value) {
            val prevState = state ?: return
            if (value != null) {
                taskStateMap[this] = prevState.copy(downloadState = value)
            }
        }

    private var Task.info: VideoInfo?
        get() = state?.videoInfo
        set(value) {
            val prevState = state ?: return
            taskStateMap[this] = prevState.copy(videoInfo = value)
        }

    private var Task.viewState: Task.ViewState?
        get() = state?.viewState
        set(value) {
            val prevState = state ?: return
            if (value != null) {
                taskStateMap[this] = prevState.copy(viewState = value)
            }
        }

    /** 当前态是否已是取消/终态/已删除：终态回调据此丢弃，不覆盖。 */
    private fun Task.isCanceledOrGone(): Boolean =
        when (downloadState) {
            is Canceled, is Completed, is Error, null -> true
            else -> false
        }

    /**
     * 进度节流入口（alpha.14）：yt-dlp 进度回调频率很高，每跳都
     * 写 Compose 状态 + 通知 + Room 同步是速度放大源。<300ms 且
     * 增量 <0.5 个百分点丢弃；>=100%（终态前最后一跳）强制放行；
     * 不定进度（<0）放行（频率低且 UI 需要）。
     */
    private fun shouldEmitProgress(taskId: String, progressPercent: Float): Boolean {
        if (progressPercent >= 100f || progressPercent < 0f) {
            lastProgressEmit.remove(taskId)
            return true
        }
        val now = System.currentTimeMillis()
        val last = lastProgressEmit[taskId]
        if (last != null &&
            now - last.first < PROGRESS_THROTTLE_MS &&
            abs(progressPercent - last.second) < PROGRESS_MIN_DELTA_PERCENT
        ) {
            return false
        }
        lastProgressEmit[taskId] = now to progressPercent
        return true
    }

    private val Task.notificationId: Int
        get() = id.hashCode()

    /** 第七轮：失败链接保存，成功后清除（清洗在 FailedLinkStore 内）。 */
    private fun recordFailed(task: Task, throwable: Throwable, source: String) {
        runCatching {
            FailedLinkStore.record(
                url = task.url,
                normalizedUrl = LinkRouter.route(task.url).normalizedUrl,
                reason = throwable.message,
                title = taskStateMap[task]?.viewState?.title,
                source = source,
            )
        }.onFailure { Log.w(TAG, "保存失败链接失败：${task.url}", it) }
    }

    private fun clearFailed(task: Task) {
        runCatching { FailedLinkStore.clearFor(LinkRouter.route(task.url).normalizedUrl) }
    }

    /** Processes pending tasks, prioritizing downloads. */
    private fun doYourWork() {
        if (taskStateMap.countRunning() >= MAX_CONCURRENCY) return

        taskStateMap.entries
            .sortedBy { (_, state) -> state.downloadState }
            .firstOrNull { (_, state) ->
                state.downloadState == ReadyWithInfo || state.downloadState == Idle
            }
            ?.let { (task, state) ->
                // alpha.14：状态不符直接跳过（快照与当前态之间有竞态，
                // 旧实现抛 IllegalStateException 会杀收集协程、卡调度）。
                when (state.downloadState) {
                    Idle -> task.prepare()
                    ReadyWithInfo -> task.download()
                    else ->
                        Log.w(
                            TAG,
                            "doYourWork 跳过状态不符任务：${task.id} ${state.downloadState}",
                        )
                }
            }
    }

    private fun Task.prepare() {
        if (downloadState != Idle) {
            Log.w(TAG, "prepare 跳过（状态已变）：$id $downloadState")
            return
        }
        if (type is TypeInfo.CustomCommand) {
            execute()
        } else {
            fetchInfo()
        }
    }

    private fun Task.fetchInfo() {
        if (downloadState != Idle) {
            Log.w(TAG, "fetchInfo 跳过（状态已变）：$id $downloadState")
            return
        }
        val task = this
        val taskInfo = task.type
        val playlistIndex = if (taskInfo is TypeInfo.Playlist) taskInfo.index else null
        scope
            .launch(Dispatchers.Default) {
                DownloadUtil.fetchVideoInfoFromUrl(
                        url = url,
                        playlistIndex = playlistIndex,
                        preferences = preferences,
                        taskKey = id,
                    )
                    .onSuccess {
                        // alpha.14：已取消/已删除则丢弃晚到回调，不覆盖 Canceled。
                        if (isCanceledOrGone()) return@onSuccess
                        info = it
                        downloadState = ReadyWithInfo
                        viewState = Task.ViewState.fromVideoInfo(it)
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            return@onFailure
                        }
                        if (isCanceledOrGone()) return@onFailure
                        recordFailed(task, throwable, "fetch-info")
                        task.downloadState = Error(throwable = throwable, action = FetchInfo)
                        NotificationUtil.notifyError(
                            title = viewState?.title ?: url,
                            textId = R.string.download_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
            }
            .also { job -> downloadState = FetchingInfo(job = job, taskId = id) }
    }

    private fun Task.download() {
        if (downloadState != ReadyWithInfo || info == null) {
            Log.w(TAG, "download 跳过（状态已变或无信息）：$id $downloadState")
            return
        }
        if (type is TypeInfo.CustomCommand) {
            execute()
            return
        }
        scope
            .launch(Dispatchers.Default) {
                DownloadUtil.downloadVideo(
                        videoInfo = info,
                        taskId = id,
                        downloadPreferences = preferences,
                        progressCallback = { progressPercentage, _, text ->
                            if (shouldEmitProgress(id, progressPercentage)) {
                                val progress = progressPercentage / 100f
                                when (val preState = downloadState) {
                                    is Running -> {
                                        downloadState =
                                            preState.copy(
                                                progress = progress,
                                                progressText = text,
                                            )
                                        NotificationUtil.notifyProgress(
                                            notificationId = notificationId,
                                            progress = progressPercentage.toInt(),
                                            text = text,
                                            title = viewState?.title ?: url,
                                            taskId = id,
                                        )
                                    }
                                    else -> {}
                                }
                            }
                        },
                    )
                    .onSuccess { pathList ->
                        // alpha.14：取消后进程仍可能跑完并回调成功——
                        // 当前态已是 Canceled/已删除则丢弃，不复活为 Completed。
                        if (isCanceledOrGone()) return@onSuccess
                        lastProgressEmit.remove(id)
                        clearFailed(this@download)
                        downloadState = Completed(pathList.firstOrNull())

                        val text =
                            appContext.getString(
                                if (pathList.isEmpty()) R.string.status_completed
                                else R.string.download_finish_notification
                            )
                        FileUtil.createIntentForOpeningFile(pathList.firstOrNull()).run {
                            NotificationUtil.finishNotification(
                                notificationId,
                                title = viewState?.title ?: url,
                                text = text,
                                intent =
                                    if (this != null)
                                        PendingIntent.getActivity(
                                            appContext,
                                            0,
                                            this,
                                            PendingIntent.FLAG_IMMUTABLE,
                                        )
                                    else null,
                            )
                        }
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            return@onFailure
                        }
                        if (isCanceledOrGone()) return@onFailure
                        lastProgressEmit.remove(id)
                        recordFailed(this@download, throwable, "download")
                        downloadState = Error(throwable = throwable, action = Download)
                        NotificationUtil.notifyError(
                            title = viewState?.title ?: url,
                            textId = R.string.fetch_info_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
            }
            .also { job -> downloadState = Running(job = job, taskId = id) }
    }

    private fun Task.cancelImpl(): Boolean {
        when (val preState = downloadState) {
            is DownloadState.Cancelable -> {
                // 第十一轮：烧录阶段 yt-dlp 进程已结束，取消要停 ffmpeg，
                // 否则暂停/取消在重编码期间点了没反应。
                // alpha.14：无论进程是否存在都落 Canceled 态记取消意图。
                // 旧实现进程已结束（destroy 返回 false，如刚下完在合并/
                // 烧录间隙、或进程已死）时不落态，任务假死在 Running，
                // 晚到的成功/失败回调还会覆盖用户取消。现在先落态，
                // 终态回调见 Canceled 一律丢弃（见 isCanceledOrGone）。
                val stopped = YoutubeDL.destroyProcessById(preState.taskId) ||
                    DownloadUtil.cancelBurnProcess(preState.taskId)
                if (!stopped) {
                    Log.i(TAG, "取消时进程已不存在，仍落 Canceled 记意图：$id")
                }
                preState.job.cancel()
                val progress = if (preState is Running) preState.progress else null
                NotificationUtil.cancelNotification(notificationId)
                lastProgressEmit.remove(id)
                downloadState =
                    DownloadState.Canceled(action = preState.action, progress = progress)
            }
            Idle -> {
                downloadState = DownloadState.Canceled(action = FetchInfo)
            }
            ReadyWithInfo -> {
                downloadState = DownloadState.Canceled(action = Download)
            }

            else -> {
                // 已终态/已取消/已删除：无事可做。
                return false
            }
        }
        return true
    }

    private fun Task.restartImpl() {
        when (val preState = downloadState) {
            is DownloadState.Restartable -> {
                downloadState =
                    when (preState.action) {
                        Download -> ReadyWithInfo
                        FetchInfo -> Idle
                    }
            }
            else -> {
                // alpha.14：状态不符跳过而非抛异常（竞态下不杀调用方）。
                Log.w(TAG, "restart 跳过（状态不可重启）：$id $preState")
            }
        }
    }

    /**
     * Execute a custom command task
     *
     * @see Task.TypeInfo.CustomCommand
     */
    private fun Task.execute() {
        if (downloadState != Idle || type !is TypeInfo.CustomCommand) {
            Log.w(TAG, "execute 跳过（状态/类型不符）：$id $downloadState")
            return
        }
        val template = type.template
        scope
            .launch {
                DownloadUtil.executeCustomCommandTask(url, id, template, preferences) {
                        progressPercentage,
                        _,
                        text ->
                        if (shouldEmitProgress(id, progressPercentage)) {
                            val progress = progressPercentage / 100f
                            when (val preState = downloadState) {
                                is Running -> {
                                    downloadState =
                                        preState.copy(
                                            progress = progress,
                                            progressText = text,
                                        )
                                    NotificationUtil.makeNotificationForCustomCommand(
                                        notificationId = notificationId,
                                        taskId = id,
                                        progress = progressPercentage.toInt(),
                                        templateName = template.name,
                                        taskUrl = url,
                                        text = text,
                                    )
                                }
                                else -> {}
                            }
                        }
                    }
                    .onFailure { throwable ->
                        if (throwable is YoutubeDL.CanceledException) {
                            return@onFailure
                        }
                        if (isCanceledOrGone()) return@onFailure
                        lastProgressEmit.remove(id)
                        downloadState = Error(throwable = throwable, action = Download)
                        NotificationUtil.notifyError(
                            title = viewState?.title ?: url,
                            textId = R.string.fetch_info_error_msg,
                            notificationId = notificationId,
                            report = throwable.stackTraceToString(),
                        )
                    }
                    .onSuccess {
                        if (isCanceledOrGone()) return@onSuccess
                        lastProgressEmit.remove(id)
                        downloadState = Completed(null)

                        val text = appContext.getString(R.string.status_completed)

                        NotificationUtil.finishNotification(
                            notificationId = notificationId,
                            title = viewState?.title ?: url,
                            text = text,
                            intent = null,
                        )
                    }
            }
            .also { downloadState = Running(job = it, taskId = id) }
    }
}
