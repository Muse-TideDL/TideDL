package com.tidedl.core.queue

import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.Engine
import com.tidedl.core.engine.ProgressListener

/**
 * 统一队列调度器（计划书第 4 章 P0“任务队列”、第 6 章“前台服务 + WorkManager”）。
 *
 * 职责边界：
 * - 调度器只管“哪个任务在跑、并发几个、暂停/继续/取消/重试”，
 *   不直接执行下载：执行交给 [Engine.download]，进度由 [ProgressListener]
 *   回调回来再写回 [TaskStore]。
 * - 并发数默认 2（移动网络下 1；设置里可改）。不要无上限并发：
 *   站点限流与手机发热都会报复。
 * - 进程重启恢复：见 [recoverAfterRestart]，规则写死在这里，
 *   UI 与前台服务都调同一个方法，不各自发明恢复逻辑。
 *
 * 真实集成（TODO，接入 Seal 壳时做）：
 * - 本文件提供的 [InMemoryQueueScheduler] 是单进程内存调度，
 *   供测试与 M0 验证用；生产实现应跑在前台服务里（见
 *   service/android/DownloadForegroundService.kt），用协程/线程池
 *   驱动 Engine.download，并把状态变更写回 Room。
 * - 定时订阅检查（P1）交给 WorkManager，不要塞进本调度器。
 * - 通知栏进度、速度、剩余时间由前台服务根据 DownloadProgress 拼，
 *   调度器只负责回传进度数据。
 */

/**
 * 调度器回调：UI / 前台服务订阅任务**状态**变化用。
 * 进度更新（[QueueScheduler.onProgress]）不触发本回调：进度不是状态变更，
 * 每次进度都通知会让订阅方反复泵队列（泵风暴）；进度展示走 store 的
 * 持久化数据流（如 Room Flow），不走这里。
 */
interface QueueListener {
    fun onTaskChanged(task: DownloadTask)
    fun onQueueChanged(activeCount: Int, queuedCount: Int)
}

interface QueueScheduler {
    var maxConcurrent: Int
    fun enqueue(task: DownloadTask): Result<DownloadTask>
    fun enqueueAll(tasks: List<DownloadTask>): List<Result<DownloadTask>>
    fun pause(taskId: String): Result<DownloadTask>
    fun resume(taskId: String): Result<DownloadTask>
    fun cancel(taskId: String): Result<DownloadTask>
    fun retry(taskId: String): Result<DownloadTask>
    /** 供前台服务调用：取出下一个可执行的 QUEUED 任务并置为 DOWNLOADING。 */
    fun takeNext(): DownloadTask?
    /** 引擎执行结束后的回调：成功写 outputPath，失败写 errorCode/message。 */
    fun onTaskFinished(taskId: String, outputPath: String?, errorCode: String?, errorMessage: String?)
    /** 只更新进度并落 store，不通知 [QueueListener]（见其注释）。 */
    fun onProgress(taskId: String, downloadedBytes: Long, totalBytes: Long?, progress: Float)

    /**
     * 忘记一个任务（删除任务时调用）：清掉它占用的并发名额并通知队列变化，
     * 让排队任务能被泵启动。任务行本身的删除由调用方负责（store / Room），
     * 本方法只回收调度器内部记账；任务不在运行中（或已不存在）时为空操作
     * 加一次队列变化通知，重复调用安全。
     */
    fun forget(taskId: String)
    fun activeCount(): Int
    fun queuedCount(): Int
    fun addListener(listener: QueueListener)
    fun removeListener(listener: QueueListener)

    /**
     * 进程重启恢复（P0 验收点“杀进程后任务可恢复”）：
     * - DOWNLOADING → QUEUED：上次退出时正在下的任务已无在途执行，
     *   回到队列等调度；断点续传靠引擎的 .part 文件（不要删 .part）。
     * - QUEUED 保持 QUEUED；PAUSED 保持 PAUSED（尊重用户上次的暂停）。
     * - FAILED 保持 FAILED：等用户手动重试，不自动复活。
     * - COMPLETED / CANCELLED 不动。
     * 返回恢复报告，供启动日志与 UI 提示（“已恢复 N 个未完成任务”）用。
     */
    fun recoverAfterRestart(stored: List<DownloadTask>): RecoveryReport
}

data class RecoveryReport(
    val requeuedIds: List<String>,
    val keptPausedIds: List<String>,
    val keptFailedIds: List<String>,
) {
    val requeuedCount: Int get() = requeuedIds.size
}

/**
 * 内存调度器实现：纯 Kotlin，无协程、无 Android。
 * 执行模型是“拉取式”：前台服务循环调 [takeNext] 拿任务执行，
 * 执行完调 [onTaskFinished]；[maxConcurrent] 由调用方（服务）保证，
 * 这里只做记账与状态校验，不自己起线程。
 * 这样设计是为了让同一套状态逻辑既能跑在测试里，也能跑在服务里。
 */
class InMemoryQueueScheduler(
    private val store: TaskStore,
    /** 阶段 1 准入条件 5：与 Seal 现状一致定为 3（M1_INTEGRATION §3），不是默认的 2。 */
    override var maxConcurrent: Int = 3,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : QueueScheduler {

    private val listeners = mutableListOf<QueueListener>()
    private val activeIds = mutableSetOf<String>()

    override fun enqueue(task: DownloadTask): Result<DownloadTask> {
        if (task.status != TaskStatus.QUEUED) {
            return Result.failure(
                IllegalStateException("入队只接受 QUEUED 任务，当前：${task.status}"),
            )
        }
        store.upsert(task)
        notifyChanged(task)
        return Result.success(task)
    }

    override fun enqueueAll(tasks: List<DownloadTask>): List<Result<DownloadTask>> =
        tasks.map { enqueue(it) }

    override fun pause(taskId: String): Result<DownloadTask> =
        // 名额先回收再通知：订阅方收到通知立刻泵队列时，activeCount
        // 必须已经反映释放后的值，否则泵看到名额仍满、本轮不启动排队者。
        mutate(taskId, beforeNotify = { activeIds.remove(taskId) }) {
            TaskStateMachine.pause(it)
        }

    override fun resume(taskId: String): Result<DownloadTask> =
        mutate(taskId) { TaskStateMachine.resume(it) }

    override fun cancel(taskId: String): Result<DownloadTask> =
        mutate(taskId, beforeNotify = { activeIds.remove(taskId) }) {
            TaskStateMachine.cancel(it)
        }

    override fun retry(taskId: String): Result<DownloadTask> =
        mutate(taskId) { TaskStateMachine.retry(it) }

    override fun takeNext(): DownloadTask? {
        if (activeIds.size >= maxConcurrent) return null
        // 第十轮定时门控：只取到期任务；未到期定时任务不堵后面的到期任务。
        val now = nowMillis()
        val next = store.getByStatus(TaskStatus.QUEUED)
            .filter { SchedulePolicy.isDue(it.scheduledAtMillis, now) }
            .sortedBy { it.createdAtMillis }
            .firstOrNull() ?: return null
        val started = TaskStateMachine.transition(next, TaskStatus.DOWNLOADING).getOrNull()
            ?: return null
        activeIds += started.id
        store.upsert(started)
        notifyChanged(started)
        return started
    }

    override fun onTaskFinished(
        taskId: String,
        outputPath: String?,
        errorCode: String?,
        errorMessage: String?,
    ) {
        val task = store.getById(taskId) ?: return
        val updated = when {
            outputPath != null ->
                TaskStateMachine.complete(task, outputPath).getOrNull()
            errorCode != null ->
                TaskStateMachine.fail(task, errorCode, errorMessage ?: "下载失败").getOrNull()
                    // 失败且还有自动重试额度时，由调用方决定是否立即重入队；
                    // 这里不自动重入队，避免失败循环烧流量。UI 提供“重试”按钮。
                    ?.let { it }
            else -> TaskStateMachine.cancel(task).getOrNull()
        }
        // 非法迁移（如 store 里已是 PAUSED/QUEUED 却收到完成回调）时
        // 不释放名额、不落盘、不通知：任务的真实状态没变，它占的名额
        // 也不能凭一次对不上的回调被回收，否则并发记账与状态脱节。
        // 名额的正当回收路径是 pause/cancel/forget/迁移成功。
        if (updated == null) return
        activeIds.remove(taskId)
        store.upsert(updated)
        notifyChanged(updated)
    }

    override fun onProgress(taskId: String, downloadedBytes: Long, totalBytes: Long?, progress: Float) {
        val task = store.getById(taskId) ?: return
        if (task.status != TaskStatus.DOWNLOADING) return
        val updated = task.copy(
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes ?: task.totalBytes,
            progress = progress.coerceIn(0f, 1f),
            updatedAtMillis = nowMillis(),
        )
        // 只落 store、不 notifyChanged：进度不是状态变更，通知会让
        // 订阅方每次进度都刷新快照 + 泵队列（泵风暴）。进度展示
        // 依赖 store 的数据流（Room Flow），不依赖 QueueListener。
        store.upsert(updated)
    }

    override fun forget(taskId: String) {
        activeIds.remove(taskId)
        val task = store.getById(taskId)
        if (task != null) {
            notifyChanged(task)
        } else {
            // 任务行已被调用方删掉：没有任务对象可发 onTaskChanged，
            // 但名额已回收，必须发队列变化让订阅方泵启动排队者。
            notifyQueueChanged()
        }
    }

    override fun activeCount(): Int = activeIds.size
    override fun queuedCount(): Int = store.getByStatus(TaskStatus.QUEUED).size

    override fun addListener(listener: QueueListener) {
        listeners += listener
    }

    override fun removeListener(listener: QueueListener) {
        listeners -= listener
    }

    override fun recoverAfterRestart(stored: List<DownloadTask>): RecoveryReport {
        val requeued = mutableListOf<String>()
        val keptPaused = mutableListOf<String>()
        val keptFailed = mutableListOf<String>()
        for (task in stored) {
            when (task.status) {
                TaskStatus.DOWNLOADING -> {
                    // 正在下 → 回队列；进度与断点信息保留在任务里，引擎续传用。
                    val back = task.copy(status = TaskStatus.QUEUED, updatedAtMillis = nowMillis())
                    store.upsert(back)
                    requeued += task.id
                }
                TaskStatus.PAUSED -> keptPaused += task.id
                TaskStatus.FAILED -> keptFailed += task.id
                else -> Unit
            }
        }
        activeIds.clear()
        return RecoveryReport(requeued, keptPaused, keptFailed)
    }

    private fun mutate(
        taskId: String,
        beforeNotify: () -> Unit = {},
        change: (DownloadTask) -> Result<DownloadTask>,
    ): Result<DownloadTask> {
        val task = store.getById(taskId)
            ?: return Result.failure(NoSuchElementException("任务不存在：$taskId"))
        return change(task).onSuccess {
            // beforeNotify 只在迁移成功时跑（如回收名额），且在通知前，
            // 让订阅方泵队列时看到的是迁移后的记账。
            beforeNotify()
            store.upsert(it)
            notifyChanged(it)
        }
    }

    private fun notifyChanged(task: DownloadTask) {
        listeners.toList().forEach { it.onTaskChanged(task) }
        notifyQueueChanged()
    }

    private fun notifyQueueChanged() {
        listeners.toList().forEach { it.onQueueChanged(activeIds.size, queuedCount()) }
    }
}

/** 把调度器与引擎接起来的最小胶水（供前台服务参考，不直接执行下载）。 */
object SchedulerEngineBridge {
    /**
     * 选引擎：按任务的 engine 字段取对应实现；未知引擎返回 null，
     * 调用方按 UNSUPPORTED 处理。原生图片引擎由壳工程传入
     * （M1 新增；未传入时图片任务返回 null，不静默走 gallery-dl）。
     */
    fun engineFor(
        task: DownloadTask,
        ytDlp: Engine,
        galleryDl: Engine,
        nativeImage: Engine? = null,
    ): Engine? =
        when (task.engine) {
            com.tidedl.core.engine.EngineId.YTDLP -> ytDlp
            com.tidedl.core.engine.EngineId.GALLERYDL -> galleryDl
            com.tidedl.core.engine.EngineId.NATIVE_IMAGE -> nativeImage
        }

    /** 引擎回调的进度 → 调度器的 onProgress（图集按“项数”估算时 totalBytes 为项数）。 */
    fun progressListener(scheduler: QueueScheduler): ProgressListener = { progress ->
        scheduler.onProgress(
            taskId = progress.taskId,
            downloadedBytes = progress.downloadedBytes,
            totalBytes = progress.totalBytes,
            progress = progress.fraction ?: 0f,
        )
    }

    /** 默认下载选项：从任务字段还原（格式/画质/Cookie）。 */
    fun optionsFor(task: DownloadTask): DownloadOptions = DownloadOptions(
        audioOnly = task.type == com.tidedl.core.router.MediaKind.AUDIO,
        selectedFormatId = task.selectedFormatId,
        cookieProfileId = task.cookieProfileId,
        maxRetries = task.maxRetries,
    )
}
