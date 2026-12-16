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

        // 辅助方法：手动重试不受 maxRetries 限制（上限只管自动重试），
        // 且 retryCount 归零、重新获得一整轮自动重试额度。
        val failed = sampleTask(TaskStatus.FAILED, retryCount = 1)
            .copy(errorMessage = "网络错误", errorCode = "NETWORK")
        val retried = TaskStateMachine.retry(failed)
        h.check("手动重试成功", retried.isSuccess)
        h.eq("手动重试后状态 QUEUED", TaskStatus.QUEUED, retried.getOrNull()?.status)
        h.eq("手动重试后计数归零", 0, retried.getOrNull()?.retryCount)
        h.eq("手动重试后错误清空", null, retried.getOrNull()?.errorMessage)
        h.eq("手动重试后错误码清空", null, retried.getOrNull()?.errorCode)

        val exhausted = sampleTask(TaskStatus.FAILED, retryCount = 3, maxRetries = 3)
        h.check("自动重试额度耗尽时 canAutoRetry=false", !exhausted.canAutoRetry)
        val manualAfterExhausted = TaskStateMachine.retry(exhausted)
        h.check("达自动重试上限后手动重试仍成功", manualAfterExhausted.isSuccess)
        h.eq("上限后手动重试计数归零", 0, manualAfterExhausted.getOrNull()?.retryCount)
        h.check(
            "上限后手动重试恢复自动重试额度",
            manualAfterExhausted.getOrNull()?.canAutoRetry == true,
        )
        val wayOver = sampleTask(TaskStatus.FAILED, retryCount = 99, maxRetries = 3)
        h.check("计数远超上限手动重试仍成功", TaskStateMachine.retry(wayOver).isSuccess)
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

        // forget：删除运行中任务回收名额并通知，排队者可被启动。
        run {
            val store3 = InMemoryTaskStore()
            val scheduler3 = InMemoryQueueScheduler(store3, maxConcurrent = 1)
            var taskChanged = 0
            var queueChanged = 0
            var lastActive = -1
            scheduler3.addListener(object : QueueListener {
                override fun onTaskChanged(task: DownloadTask) { taskChanged++ }
                override fun onQueueChanged(activeCount: Int, queuedCount: Int) {
                    queueChanged++
                    lastActive = activeCount
                }
            })
            scheduler3.enqueue(sampleTask(TaskStatus.QUEUED).copy(id = "f1"))
            scheduler3.enqueue(sampleTask(TaskStatus.QUEUED).copy(id = "f2"))
            h.eq("forget 前启动 f1", "f1", scheduler3.takeNext()?.id)
            h.eq("forget 前名额占满", 1, scheduler3.activeCount())
            h.eq("名额满时 f2 不能启动", null, scheduler3.takeNext()?.id)
            val queueChangedBefore = queueChanged
            // 模拟 app 删除：先删任务行，再 forget 回收名额。
            store3.deleteById("f1")
            scheduler3.forget("f1")
            h.eq("forget 后名额回收", 0, scheduler3.activeCount())
            h.check("forget 通知队列变化", queueChanged > queueChangedBefore)
            h.eq("forget 通知时 activeCount 已回收", 0, lastActive)
            h.eq("forget 后排队者可启动", "f2", scheduler3.takeNext()?.id)
            // 重复 forget / forget 不存在任务：安全空操作，不误伤名额。
            scheduler3.forget("f1")
            scheduler3.forget("不存在")
            h.eq("重复 forget 不误伤在跑名额", 1, scheduler3.activeCount())
            h.check("forget 期间有任务变化通知", taskChanged > 0)
        }

        // onTaskFinished 非法迁移不释放名额；合法迁移才释放。
        run {
            val store4 = InMemoryTaskStore()
            val scheduler4 = InMemoryQueueScheduler(store4, maxConcurrent = 1)
            var notified = 0
            scheduler4.addListener(object : QueueListener {
                override fun onTaskChanged(task: DownloadTask) { notified++ }
                override fun onQueueChanged(activeCount: Int, queuedCount: Int) { notified++ }
            })
            scheduler4.enqueue(sampleTask(TaskStatus.QUEUED).copy(id = "x1"))
            scheduler4.enqueue(sampleTask(TaskStatus.QUEUED).copy(id = "x2"))
            h.eq("非法迁移测试启动 x1", "x1", scheduler4.takeNext()?.id)
            // store 状态被外部改成 QUEUED（与 activeIds 脱节）后收到完成
            // 回调：QUEUED → COMPLETED 非法，不得释放名额/落盘/通知。
            store4.upsert(store4.getById("x1")!!.copy(status = TaskStatus.QUEUED))
            val notifiedBefore = notified
            scheduler4.onTaskFinished("x1", "/tmp/x.mp4", null, null)
            h.eq("非法完成回调不释放名额", 1, scheduler4.activeCount())
            h.eq("非法完成回调不改状态", TaskStatus.QUEUED, store4.getById("x1")?.status)
            h.eq("非法完成回调不通知", notifiedBefore, notified)
            // 状态恢复为 DOWNLOADING 后合法完成：释放名额并通知。
            store4.upsert(store4.getById("x1")!!.copy(status = TaskStatus.DOWNLOADING))
            scheduler4.onTaskFinished("x1", "/tmp/x.mp4", null, null)
            h.eq("合法完成释放名额", 0, scheduler4.activeCount())
            h.eq("合法完成状态 COMPLETED", TaskStatus.COMPLETED, store4.getById("x1")?.status)
            h.check("合法完成有通知", notified > notifiedBefore)
            h.eq("合法完成后排队者可启动", "x2", scheduler4.takeNext()?.id)
        }

        // onProgress 只更新 store、不通知（防泵风暴）。
        run {
            val store5 = InMemoryTaskStore()
            val scheduler5 = InMemoryQueueScheduler(store5, maxConcurrent = 1)
            var notified = 0
            scheduler5.addListener(object : QueueListener {
                override fun onTaskChanged(task: DownloadTask) { notified++ }
                override fun onQueueChanged(activeCount: Int, queuedCount: Int) { notified++ }
            })
            scheduler5.enqueue(sampleTask(TaskStatus.QUEUED).copy(id = "p1"))
            scheduler5.takeNext()
            val notifiedBefore = notified
            scheduler5.onProgress("p1", downloadedBytes = 500, totalBytes = 1000, progress = 0.5f)
            scheduler5.onProgress("p1", downloadedBytes = 800, totalBytes = 1000, progress = 0.8f)
            h.eq("onProgress 不触发任何通知", notifiedBefore, notified)
            h.eq("onProgress 仍更新进度", 0.8f, store5.getById("p1")?.progress)
            h.eq("onProgress 仍更新已下字节", 800L, store5.getById("p1")?.downloadedBytes)
            h.eq("onProgress 不影响名额", 1, scheduler5.activeCount())
        }
        return h.report()
    }
}
