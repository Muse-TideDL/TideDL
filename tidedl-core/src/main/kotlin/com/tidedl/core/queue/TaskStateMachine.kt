package com.tidedl.core.queue

/**
 * 任务状态机（计划书第 4 章 P0“任务队列”）。
 *
 * 状态只有六个，迁移全部列在这里，任何地方（UI、调度器、恢复逻辑）
 * 改状态都必须走 [transition]，非法迁移直接失败而不是静默乱跳。
 * 这是“杀进程后任务可恢复”验收点的前提：状态只能按这张表走，
 * 重启恢复时才敢把 DOWNLOADING 改回 QUEUED。
 *
 * ```
 * QUEUED ──► DOWNLOADING ──► COMPLETED
 *    │            │  ├─► PAUSED ──► QUEUED（继续）
 *    │            │  └─► FAILED ──► QUEUED（重试）
 *    │            └─► CANCELLED
 *    └─► PAUSED（开始前暂停） / CANCELLED
 * PAUSED ──► CANCELLED
 * FAILED ──► CANCELLED
 * COMPLETED / CANCELLED：终态，不可再迁移
 * ```
 */
object TaskStateMachine {

    /** 允许的迁移表。没列出的迁移一律非法。 */
    private val ALLOWED: Map<TaskStatus, Set<TaskStatus>> = mapOf(
        TaskStatus.QUEUED to setOf(
            TaskStatus.DOWNLOADING, TaskStatus.PAUSED, TaskStatus.CANCELLED,
        ),
        TaskStatus.DOWNLOADING to setOf(
            TaskStatus.PAUSED, TaskStatus.FAILED,
            TaskStatus.COMPLETED, TaskStatus.CANCELLED,
        ),
        TaskStatus.PAUSED to setOf(
            TaskStatus.QUEUED, TaskStatus.CANCELLED,
        ),
        TaskStatus.FAILED to setOf(
            TaskStatus.QUEUED, TaskStatus.CANCELLED,
        ),
        TaskStatus.COMPLETED to emptySet(),
        TaskStatus.CANCELLED to emptySet(),
    )

    fun canTransition(from: TaskStatus, to: TaskStatus): Boolean =
        ALLOWED[from]?.contains(to) == true

    /**
     * 执行一次状态迁移。成功返回新任务（带更新时间戳），
     * 非法迁移返回 Result.failure(IllegalStateException)，调用方按失败处理。
     * 手动重试（FAILED → QUEUED）走 [retry]，不要直接用本函数绕过它。
     */
    fun transition(task: DownloadTask, to: TaskStatus): Result<DownloadTask> {
        if (!canTransition(task.status, to)) {
            return Result.failure(
                IllegalStateException(
                    "非法状态迁移：${task.status} → $to（任务 ${task.id}）",
                ),
            )
        }
        return Result.success(task.withStatus(to))
    }

    /** 暂停：在途则 DOWNLOADING → PAUSED，未开始则 QUEUED → PAUSED。 */
    fun pause(task: DownloadTask): Result<DownloadTask> = transition(task, TaskStatus.PAUSED)

    /** 继续：PAUSED → QUEUED（回到队列等调度，不直接变 DOWNLOADING）。 */
    fun resume(task: DownloadTask): Result<DownloadTask> = transition(task, TaskStatus.QUEUED)

    /** 取消：任何非终态 → CANCELLED。 */
    fun cancel(task: DownloadTask): Result<DownloadTask> = transition(task, TaskStatus.CANCELLED)

    /**
     * 手动重试：FAILED → QUEUED，清空上次错误信息，retryCount 归零。
     *
     * maxRetries 只限制自动重试（[DownloadTask.canAutoRetry]），不限制
     * 用户手动重试：用户已经看过失败原因还决定再下一次，状态机不得以
     * “已达重试上限”拒绝（与 DownloadTask.retryCount 注释“达到 maxRetries
     * 后不再自动重试，等用户手动重试”一致）。归零让手动重试后的任务重新
     * 获得一整轮自动重试额度，而不是刚入队就带着耗尽的计数。
     */
    fun retry(task: DownloadTask): Result<DownloadTask> {
        if (task.status != TaskStatus.FAILED) {
            return Result.failure(
                IllegalStateException("只有 FAILED 的任务可以重试，当前状态：${task.status}"),
            )
        }
        return Result.success(
            task.copy(
                status = TaskStatus.QUEUED,
                retryCount = 0,
                errorMessage = null,
                errorCode = null,
                updatedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    /** 标记失败：DOWNLOADING → FAILED，并记录原因（重试判断用 errorCode）。 */
    fun fail(task: DownloadTask, errorCode: String, errorMessage: String): Result<DownloadTask> {
        return transition(task, TaskStatus.FAILED).map {
            it.copy(errorCode = errorCode, errorMessage = errorMessage)
        }
    }

    /** 标记完成：DOWNLOADING → COMPLETED，写最终文件路径与 100% 进度。 */
    fun complete(task: DownloadTask, outputPath: String): Result<DownloadTask> {
        return transition(task, TaskStatus.COMPLETED).map {
            it.copy(outputPath = outputPath, progress = 1f)
        }
    }
}
