package com.tidedl.app.tidedl

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.tidedl.app.download.Task
import com.tidedl.app.download.TaskFactory
import com.tidedl.app.tidedl.db.SubscriptionDao
import com.tidedl.app.tidedl.db.SubscriptionEntity
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.PlaylistEntry
import com.tidedl.app.util.PlaylistResult
import com.tidedl.app.util.VideoInfo
import com.tidedl.core.engine.EngineId
import com.tidedl.core.queue.DownloadCandidate
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.DuplicateDecision
import com.tidedl.core.queue.SubscriptionMode
import com.tidedl.core.queue.SubscriptionPolicy
import com.tidedl.core.router.MediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 第十一轮订阅源监控（借鉴 YTDLnis observe sources 设计思路，自研实现）。
 *
 * 口径：
 * - 检查 = 一次 flat playlist probe（--flat-playlist --dump-single-json，
 *   复用 DownloadUtil.getPlaylistOrVideoInfo，Cookie 走现有 vault 租借），
 *   不为每个条目跑全量 probe；新条目入队后由任务自己 fetchInfo。
 * - 新内容判定见 core SubscriptionPolicy.diff：已见 ID 只下新的；
 *   首次添加默认只记录现状不回溯（可选下最新 N 条）；单次上限 20 条，
 *   超出的下次继续，不冲爆队列。
 * - 自动入队走调度器（队列可见可取消），入队前过重复下载检查：
 *   已下载/已在队列的条目跳过不重复下。失败条目由任务本身的失败
 *   链接机制兜底，订阅层只记最近检查结果与连续失败次数，不刷屏。
 * - 周期唤醒由 SubscriptionWorker（WorkManager）负责；本类只做
 *   「查哪些到期源 + 执行检查」。厂商省电可能延迟检查，属后台边界，
 *   管理页可手动立即检查。
 */
class SubscriptionManager(
    private val context: Context,
    private val dao: SubscriptionDao,
    private val adapter: TideDlSchedulerAdapter,
    private val bridge: TideDlBridge,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()

    private val _subscriptions = MutableStateFlow<List<SubscriptionEntity>>(emptyList())
    val subscriptions: StateFlow<List<SubscriptionEntity>> = _subscriptions.asStateFlow()

    data class CheckOutcome(
        val enqueued: Int,
        val skippedDuplicate: Int,
        val deferred: Int,
        val message: String,
        val failed: Boolean = false,
    )

    fun refresh() {
        scope.launch { refreshInternal() }
    }

    private fun refreshInternal() {
        runCatching { _subscriptions.value = dao.getAll() }
            .onFailure { Log.w(TAG, "刷新订阅列表失败", it) }
    }

    /** 启动时调用：刷新列表 + 有启用源则确保周期检查已排。 */
    fun start() {
        scope.launch {
            refreshInternal()
            if (_subscriptions.value.any { it.enabled }) {
                SubscriptionWorker.schedulePeriodic(context)
            }
        }
    }

    suspend fun add(
        url: String,
        mode: SubscriptionMode,
        intervalMinutes: Int,
        wifiOnly: Boolean,
        firstRunLatest: Int,
    ): Result<SubscriptionEntity> = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        SubscriptionPolicy.validateSourceUrl(trimmed)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        val route = bridge.route(trimmed)
        if (dao.getByNormalizedUrl(route.normalizedUrl) != null) {
            return@withContext Result.failure(
                IllegalStateException("这个源已经订阅过了"),
            )
        }
        val now = System.currentTimeMillis()
        val entity = SubscriptionEntity(
            id = "sub_${now}_${(0..999999).random()}",
            sourceUrl = trimmed,
            normalizedUrl = route.normalizedUrl,
            title = null,
            mode = mode.name,
            intervalMinutes = SubscriptionPolicy.normalizeInterval(intervalMinutes),
            enabled = true,
            wifiOnly = wifiOnly,
            firstRunLatest = firstRunLatest.coerceIn(
                0, SubscriptionPolicy.MAX_FIRST_RUN_LATEST,
            ),
            firstRunDone = false,
            seenKeys = "",
            lastCheckAtMillis = 0L,
            lastResult = null,
            consecutiveFailures = 0,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        dao.upsert(entity)
        refreshInternal()
        SubscriptionWorker.schedulePeriodic(context)
        // 添加后立即做首次检查（记录现状/下最新 N 条），结果回管理页。
        scope.launch { checkOne(entity.id, manual = true) }
        Result.success(entity)
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val sub = dao.getById(id) ?: return@withContext
        dao.upsert(
            sub.copy(
                enabled = enabled,
                updatedAtMillis = System.currentTimeMillis(),
            )
        )
        refreshInternal()
        if (enabled) SubscriptionWorker.schedulePeriodic(context)
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
        refreshInternal()
    }

    /** 手动立即检查（忽略间隔与仅 Wi-Fi，用户当下意图优先）。 */
    suspend fun checkNow(id: String): CheckOutcome = checkOne(id, manual = true)

    /**
     * 周期检查入口（Worker 调用）：查所有到期启用源。
     * 返回是否全部成功（Worker 据此决定退避重试）。
     */
    suspend fun checkDue(): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val due = dao.getAll().filter { sub ->
            SubscriptionPolicy.isDue(sub.enabled, sub.lastCheckAtMillis, sub.intervalMinutes, now)
        }
        var allOk = true
        for (sub in due) {
            if (SubscriptionPolicy.shouldDeferForNetwork(sub.wifiOnly, isMetered())) {
                Log.i(TAG, "订阅 ${sub.id} 仅 Wi-Fi 且当前计量网络，推迟检查")
                continue
            }
            val outcome = checkOne(sub.id, manual = false)
            if (outcome.failed) allOk = false
        }
        refreshInternal()
        allOk
    }

    private fun isMetered(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    private suspend fun checkOne(id: String, manual: Boolean): CheckOutcome =
        withContext(Dispatchers.IO) {
            checkMutex.withLock {
                val sub = dao.getById(id)
                    ?: return@withLock CheckOutcome(0, 0, 0, "订阅源不存在", failed = true)
                if (!sub.enabled && !manual) {
                    return@withLock CheckOutcome(0, 0, 0, "已停用")
                }
                val now = System.currentTimeMillis()
                val preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
                val probe = DownloadUtil.getPlaylistOrVideoInfo(
                    sub.normalizedUrl,
                    preferences,
                    showToast = false,
                    playlistEnd = SubscriptionPolicy.PROBE_ENTRY_LIMIT,
                )
                val info = probe.getOrNull()
                if (info == null) {
                    val reason = SubscriptionPolicy.sanitizeError(
                        probe.exceptionOrNull()?.message,
                    )
                    val failures = sub.consecutiveFailures + 1
                    dao.upsert(
                        sub.copy(
                            lastCheckAtMillis = now,
                            lastResult = "检查失败：$reason",
                            consecutiveFailures = failures,
                            updatedAtMillis = now,
                        )
                    )
                    refreshInternal()
                    Log.w(TAG, "订阅检查失败 ${sub.normalizedUrl}（连续 $failures 次）：$reason")
                    return@withLock CheckOutcome(0, 0, 0, "检查失败：$reason", failed = true)
                }

                val entries: List<PlaylistEntry>
                val sourceTitle: String?
                when (info) {
                    is PlaylistResult -> {
                        entries = info.entries.orEmpty()
                            .take(SubscriptionPolicy.PROBE_ENTRY_LIMIT)
                        sourceTitle = info.title ?: info.channel ?: info.uploader
                    }
                    is VideoInfo -> {
                        // 单视频链接也能订阅：当作只有一个条目的源。
                        entries = listOf(
                            PlaylistEntry(
                                id = info.id,
                                url = info.webpageUrl ?: info.originalUrl,
                                title = info.title,
                                uploader = info.uploader ?: info.channel,
                            )
                        )
                        sourceTitle = info.uploader ?: info.channel ?: info.title
                    }
                    else -> {
                        entries = emptyList()
                        sourceTitle = sub.title
                    }
                }
                val extractorKey = (info as? PlaylistResult)?.extractorKey
                    ?: (info as? VideoInfo)?.extractorKey
                val entryByKey = LinkedHashMap<String, PlaylistEntry>()
                for (entry in entries) {
                    val key = SubscriptionPolicy.entryKey(
                        extractorKey, entry.id, entryUrlOf(entry, extractorKey),
                    ) ?: continue
                    entryByKey.putIfAbsent(key, entry)
                }
                val firstRun = !sub.firstRunDone
                val diff = SubscriptionPolicy.diff(
                    seenKeys = SubscriptionPolicy.decodeSeenKeys(sub.seenKeys),
                    entryKeys = entryByKey.keys.toList(),
                    firstRun = firstRun,
                    firstRunLatest = sub.firstRunLatest,
                )

                var enqueued = 0
                var skippedDuplicate = 0
                var skippedNoUrl = 0
                val mode = runCatching { SubscriptionMode.valueOf(sub.mode) }
                    .getOrDefault(SubscriptionMode.VIDEO)
                for (key in diff.toDownloadKeys) {
                    val entry = entryByKey[key] ?: continue
                    val entryUrl = entryUrlOf(entry, extractorKey)
                    if (entryUrl == null) {
                        skippedNoUrl++
                        continue
                    }
                    when (enqueueEntry(sub, mode, entry, entryUrl, preferences)) {
                        EnqueueResult.ENQUEUED -> enqueued++
                        EnqueueResult.DUPLICATE -> skippedDuplicate++
                        EnqueueResult.FAILED -> {
                            FailedLinkStore.record(
                                entryUrl,
                                bridge.route(entryUrl).normalizedUrl,
                                "subscription enqueue failed",
                                entry.title,
                                "subscription",
                            )
                        }
                    }
                }

                val message = buildString {
                    when {
                        firstRun && enqueued == 0 ->
                            append("首次检查：已记录 ${entryByKey.size} 条现状，之后只下新内容")
                        enqueued > 0 -> append("发现新内容，已入队 $enqueued 条")
                        else -> append("无新内容")
                    }
                    if (skippedDuplicate > 0) append("，跳过已下载 $skippedDuplicate 条")
                    if (diff.deferredCount > 0) {
                        append("，另有 ${diff.deferredCount} 条下次检查继续入队")
                    }
                    if (skippedNoUrl > 0) append("，$skippedNoUrl 条无可用链接已跳过")
                }
                dao.upsert(
                    sub.copy(
                        title = sourceTitle ?: sub.title,
                        firstRunDone = true,
                        seenKeys = SubscriptionPolicy.encodeSeenKeys(diff.updatedSeenKeys),
                        lastCheckAtMillis = now,
                        lastResult = message,
                        consecutiveFailures = 0,
                        updatedAtMillis = now,
                    )
                )
                refreshInternal()
                Log.i(TAG, "订阅检查完成 ${sub.normalizedUrl}：$message")
                CheckOutcome(enqueued, skippedDuplicate, diff.deferredCount, message)
            }
        }

    private enum class EnqueueResult { ENQUEUED, DUPLICATE, FAILED }

    private suspend fun enqueueEntry(
        sub: SubscriptionEntity,
        mode: SubscriptionMode,
        entry: PlaylistEntry,
        entryUrl: String,
        preferences: DownloadUtil.DownloadPreferences,
    ): EnqueueResult {
        val route = bridge.route(entryUrl)
        val candidate = DownloadCandidate(
            normalizedUrl = route.normalizedUrl,
            siteId = route.site?.id,
            postId = entry.id ?: route.postId,
            engine = if (mode == SubscriptionMode.IMAGE) {
                EngineId.NATIVE_IMAGE
            } else {
                EngineId.YTDLP
            },
            type = when (mode) {
                SubscriptionMode.IMAGE -> MediaKind.GALLERY
                SubscriptionMode.AUDIO -> MediaKind.AUDIO
                SubscriptionMode.VIDEO -> MediaKind.VIDEO
            },
            selectedFormatId = null,
        )
        val (decision, _) = runCatching { adapter.duplicateCheck(candidate) }
            .getOrElse { DuplicateDecision.ALLOW to null }
        if (decision != DuplicateDecision.ALLOW) {
            Log.i(TAG, "订阅条目已下载/已在队列，跳过：$entryUrl")
            return EnqueueResult.DUPLICATE
        }
        return if (mode == SubscriptionMode.IMAGE) {
            val task = DownloadTask(
                id = DownloadTask.generateId(),
                sourceUrl = entryUrl,
                normalizedUrl = route.normalizedUrl,
                engine = EngineId.NATIVE_IMAGE,
                type = MediaKind.GALLERY,
                siteId = route.site?.id,
                title = entry.title,
                author = entry.uploader ?: entry.channel,
                thumbnailUrl = entry.thumbnails?.lastOrNull()?.url,
                postId = entry.id ?: route.postId,
            )
            // 图片请求列表由泵按任务重建（probe 抽图），与重启恢复同一路径。
            if (adapter.enqueueImageTaskForRebuild(task).isSuccess) {
                EnqueueResult.ENQUEUED
            } else {
                EnqueueResult.FAILED
            }
        } else {
            val task = adapter.buildDownloadTask(
                route = route,
                extractAudio = mode == SubscriptionMode.AUDIO,
                selectedFormatId = null,
                title = entry.title,
                author = entry.uploader ?: entry.channel,
                thumbnailUrl = entry.thumbnails?.lastOrNull()?.url,
                postId = entry.id ?: route.postId,
                hasInfo = false,
            )
            val sealTask = Task(
                url = entryUrl,
                preferences = preferences.copy(
                    extractAudio = mode == SubscriptionMode.AUDIO,
                    downloadPlaylist = false,
                    burnSubtitle = false,
                ),
            )
            val sealState = Task.State(
                Task.DownloadState.Idle,
                null,
                Task.ViewState(url = entryUrl, title = entry.title ?: entryUrl),
            )
            if (adapter.enqueuePair(
                    task, TaskFactory.TaskWithState(sealTask, sealState),
                ).isSuccess
            ) {
                EnqueueResult.ENQUEUED
            } else {
                EnqueueResult.FAILED
            }
        }
    }

    /** flat 条目链接：http 直用；YouTube 只有 ID 时拼 watch 链接；其余无链接返回 null。 */
    private fun entryUrlOf(entry: PlaylistEntry, extractorKey: String?): String? {
        val url = entry.url?.trim().orEmpty()
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        val id = entry.id?.trim().orEmpty()
        if (id.isNotEmpty() && extractorKey?.contains("youtube", ignoreCase = true) == true) {
            return "https://www.youtube.com/watch?v=$id"
        }
        return null
    }

    companion object {
        private const val TAG = "SubscriptionManager"
    }
}
