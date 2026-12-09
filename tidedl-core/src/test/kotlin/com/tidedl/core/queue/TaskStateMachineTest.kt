package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.MediaKind

/** 任务状态机测试：合法迁移成功、非法迁移失败、重试计数。 */
object TaskStateMachineTest {

    private fun sampleTask(status: TaskStatus, retryCount: Int = 0, maxRetries: Int = 3): DownloadTask =
        DownloadTask.newQueued(
            sourceUrl = "https://www.youtube.com/watch?v=abc",
            normalizedUrl = "https://www.youtube.com/watch?v=abc",
            engine = EngineId.YTDLP,
            type = MediaKind.VIDEO,
        ).copy(status = status, retryCount = retryCount, maxRetries = maxRetries)

    fun runAll(): TestReport {
        val h = TestHarness("TaskStateMachineTest")

        // 合法迁移
        h.check("QUEUED → DOWNLOADING", TaskStateMachine.transition(sampleTask(TaskStatus.QUEUED), TaskStatus.DOWNLOADING).isSuccess)
        h.check("QUEUED → PAUSED", TaskStateMachine.transition(sampleTask(TaskStatus.QUEUED), TaskStatus.PAUSED).isSuccess)
        h.check("DOWNLOADING → PAUSED", TaskStateMachine.transition(sampleTask(TaskStatus.DOWNLOADING), TaskStatus.PAUSED).isSuccess)
        h.check("DOWNLOADING → COMPLETED", TaskStateMachine.transition(sampleTask(TaskStatus.DOWNLOADING), TaskStatus.COMPLETED).isSuccess)
        h.check("DOWNLOADING → FAILED", TaskStateMachine.transition(sampleTask(TaskStatus.DOWNLOADING), TaskStatus.FAILED).isSuccess)
        h.check("PAUSED → QUEUED（继续）", TaskStateMachine.transition(sampleTask(TaskStatus.PAUSED), TaskStatus.QUEUED).isSuccess)
        h.check("FAILED → QUEUED（重试）", TaskStateMachine.transition(sampleTask(TaskStatus.FAILED), TaskStatus.QUEUED).isSuccess)
        h.check("QUEUED → CANCELLED", TaskStateMachine.transition(sampleTask(TaskStatus.QUEUED), TaskStatus.CANCELLED).isSuccess)

        // 非法迁移
        h.check("QUEUED → COMPLETED 非法", TaskStateMachine.transition(sampleTask(TaskStatus.QUEUED), TaskStatus.COMPLETED).isFailure)
        h.check("PAUSED → DOWNLOADING 非法（须经 QUEUED）", TaskStateMachine.transition(sampleTask(TaskStatus.PAUSED), TaskStatus.DOWNLOADING).isFailure)
        h.check("COMPLETED → QUEUED 非法（终态）", TaskStateMachine.transition(sampleTask(TaskStatus.COMPLETED), TaskStatus.QUEUED).isFailure)
        h.check("CANCELLED → QUEUED 非法（终态）", TaskStateMachine.transition(sampleTask(TaskStatus.CANCELLED), TaskStatus.QUEUED).isFailure)
        h.check("FAILED → COMPLETED 非法", TaskStateMachine.transition(sampleTask(TaskStatus.FAILED), TaskStatus.COMPLETED).isFailure)

        // 辅助方法
        val failed = sampleTask(TaskStatus.FAILED, retryCount = 1)
        val retried = TaskStateMachine.retry(failed)
        h.check("重试成功", retried.isSuccess)
        h.eq("重试后状态 QUEUED", TaskStatus.QUEUED, retried.getOrNull()?.status)
        h.eq("重试后计数 +1", 2, retried.getOrNull()?.retryCount)
        h.eq("重试后错误清空", null, retried.getOrNull()?.errorMessage)

        val exhausted = sampleTask(TaskStatus.FAILED, retryCount = 3, maxRetries = 3)
        h.check("达重试上限后重试失败", TaskStateMachine.retry(exhausted).isFailure)
        h.check("非 FAILED 任务重试失败", TaskStateMachine.retry(sampleTask(TaskStatus.QUEUED)).isFailure)

        val completed = TaskStateMachine.complete(sampleTask(TaskStatus.DOWNLOADING), "/storage/video.mp4")
        h.eq("完成写 outputPath", "/storage/video.mp4", completed.getOrNull()?.outputPath)
        h.eq("完成进度 1.0", 1f, completed.getOrNull()?.progress)

        val failedWithReason = TaskStateMachine.fail(sampleTask(TaskStatus.DOWNLOADING), "NEED_LOGIN", "需要登录后查看")
        h.eq("失败写 errorCode", "NEED_LOGIN", failedWithReason.getOrNull()?.errorCode)
        h.eq("失败写 errorMessage", "需要登录后查看", failedWithReason.getOrNull()?.errorMessage)

        // 调度器：并发上限、恢复
        val store = InMemoryTaskStore()
        val scheduler = InMemoryQueueScheduler(store, maxConcurrent = 2)
        val t1 = sampleTask(TaskStatus.QUEUED).copy(id = "t1")
        val t2 = sampleTask(TaskStatus.QUEUED).copy(id = "t2")
        val t3 = sampleTask(TaskStatus.QUEUED).copy(id = "t3")
        scheduler.enqueue(t1)
        scheduler.enqueue(t2)
        scheduler.enqueue(t3)
        h.check("takeNext 取到 t1", scheduler.takeNext()?.id == "t1")
        h.check("takeNext 取到 t2", scheduler.takeNext()?.id == "t2")
        h.eq("达到并发上限后 takeNext 为 null", null, scheduler.takeNext())
        h.eq("activeCount 为 2", 2, scheduler.activeCount())
        h.check("暂停 t1 成功", scheduler.pause("t1").isSuccess)
        h.eq("暂停后 activeCount 为 1", 1, scheduler.activeCount())
        h.check("继续 t1 回到队列", scheduler.resume("t1").isSuccess)
        h.eq("继续后状态 QUEUED", TaskStatus.QUEUED, store.getById("t1")?.status)
        h.check("取消 t3 成功", scheduler.cancel("t3").isSuccess)
        h.eq("取消后状态 CANCELLED", TaskStatus.CANCELLED, store.getById("t3")?.status)

        // 进程重启恢复：DOWNLOADING → QUEUED，PAUSED/FAILED 保持。
        // 用全新 store，避免前面调度测试的任务干扰恢复报告。
        val store2 = InMemoryTaskStore()
        val scheduler2 = InMemoryQueueScheduler(store2, maxConcurrent = 2)
        val stored = listOf(
            sampleTask(TaskStatus.DOWNLOADING).copy(id = "r1"),
            sampleTask(TaskStatus.PAUSED).copy(id = "r2"),
            sampleTask(TaskStatus.FAILED).copy(id = "r3"),
            sampleTask(TaskStatus.COMPLETED).copy(id = "r4"),
        )
        stored.forEach { store2.upsert(it) }
        val report = scheduler2.recoverAfterRestart(store2.getRecoverable())
        h.eq("恢复回队列 1 个", listOf("r1"), report.requeuedIds)
        h.eq("保持暂停 1 个", listOf("r2"), report.keptPausedIds)
        h.eq("保持失败 1 个", listOf("r3"), report.keptFailedIds)
        h.eq("恢复后 r1 状态 QUEUED", TaskStatus.QUEUED, store2.getById("r1")?.status)
        return h.report()
    }
}
