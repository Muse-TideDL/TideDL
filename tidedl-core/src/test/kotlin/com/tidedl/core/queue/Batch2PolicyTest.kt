package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId
import com.tidedl.core.naming.FilenameBudget
import com.tidedl.core.naming.RenamePolicy
import com.tidedl.core.playlist.PlaylistBatchPolicy
import com.tidedl.core.playlist.PlaylistBatchPolicy.BatchOptions
import com.tidedl.core.playlist.PlaylistBatchPolicy.EntryInfo
import com.tidedl.core.playlist.PlaylistBatchPolicy.SortField
import com.tidedl.core.router.MediaKind

/**
 * 第九轮（YTDLnis 第二批上半）纯逻辑测试：
 * 队列滑动口径、暂停状态机/并发名额、播放列表排序与批量模板、
 * 改名字节截断与非法字符清理。
 */
object Batch2PolicyTest {

    private fun task(id: String, created: Long, status: TaskStatus = TaskStatus.QUEUED) =
        DownloadTask(
            id = id,
            sourceUrl = "https://example.com/$id",
            normalizedUrl = "https://example.com/$id",
            engine = EngineId.YTDLP,
            type = MediaKind.VIDEO,
            status = status,
            createdAtMillis = created,
            updatedAtMillis = created,
        )

    fun runAll(): TestReport {
        val h = TestHarness("Batch2PolicyTest")
        queuePolicy(h)
        pauseScheduler(h)
        playlistSort(h)
        playlistBatch(h)
        rename(h)
        return h.report()
    }

    private fun queuePolicy(h: TestHarness) {
        h.eq("下载中右滑=暂停", QueueActionPolicy.SwipeAction.PAUSE,
            QueueActionPolicy.startToEndAction(TaskStatus.DOWNLOADING))
        h.eq("排队中右滑=暂停", QueueActionPolicy.SwipeAction.PAUSE,
            QueueActionPolicy.startToEndAction(TaskStatus.QUEUED))
        h.eq("已暂停右滑=继续", QueueActionPolicy.SwipeAction.RESUME,
            QueueActionPolicy.startToEndAction(TaskStatus.PAUSED))
        h.eq("失败右滑=重试", QueueActionPolicy.SwipeAction.RETRY,
            QueueActionPolicy.startToEndAction(TaskStatus.FAILED))
        h.eq("已完成右滑=无", QueueActionPolicy.SwipeAction.NONE,
            QueueActionPolicy.startToEndAction(TaskStatus.COMPLETED))
        h.eq("已取消右滑=无", QueueActionPolicy.SwipeAction.NONE,
            QueueActionPolicy.startToEndAction(TaskStatus.CANCELLED))
        for (status in TaskStatus.entries) {
            h.eq("左滑删除 $status", QueueActionPolicy.SwipeAction.DELETE,
                QueueActionPolicy.endToStartAction(status))
        }
        h.check("进行中删除须确认", QueueActionPolicy.deleteNeedsConfirm(TaskStatus.DOWNLOADING))
        h.check("排队中删除须确认", QueueActionPolicy.deleteNeedsConfirm(TaskStatus.QUEUED))
        h.check("已暂停删除非强制确认档", !QueueActionPolicy.deleteNeedsConfirm(TaskStatus.PAUSED))
        h.eq("暂停撤销=继续", QueueActionPolicy.SwipeAction.RESUME,
            QueueActionPolicy.undoAction(QueueActionPolicy.SwipeAction.PAUSE))
        h.eq("继续撤销=暂停", QueueActionPolicy.SwipeAction.PAUSE,
            QueueActionPolicy.undoAction(QueueActionPolicy.SwipeAction.RESUME))
        h.eq("删除无撤销动作", QueueActionPolicy.SwipeAction.NONE,
            QueueActionPolicy.undoAction(QueueActionPolicy.SwipeAction.DELETE))
    }

    private fun pauseScheduler(h: TestHarness) {
        // 并发名额：3 个在跑时第 4 个排队；暂停一个后名额释放给排队者。
        val store = InMemoryTaskStore()
        val scheduler = InMemoryQueueScheduler(store = store, maxConcurrent = 3)
        val tasks = (1..4).map { task("task_$it", created = it.toLong()) }
        tasks.forEach { scheduler.enqueue(it) }
        val started = generateSequence { scheduler.takeNext() }.take(4).toList()
        h.eq("并发上限 3", 3, started.size)
        h.eq("第 4 个仍排队", TaskStatus.QUEUED, store.getById("task_4")?.status)
        h.check("暂停在跑任务成功", scheduler.pause("task_1").isSuccess)
        h.eq("暂停后状态 PAUSED", TaskStatus.PAUSED, store.getById("task_1")?.status)
        h.eq("暂停释放名额", 2, scheduler.activeCount())
        h.eq("排队者被泵启动", "task_4", scheduler.takeNext()?.id)
        h.eq("名额重新占满", 3, scheduler.activeCount())

        // 排队中暂停：不被泵启动；继续后重新排队等名额。
        val store2 = InMemoryTaskStore()
        val scheduler2 = InMemoryQueueScheduler(store = store2, maxConcurrent = 1)
        scheduler2.enqueue(task("task_a", created = 1))
        scheduler2.enqueue(task("task_b", created = 2))
        h.eq("先启动 a", "task_a", scheduler2.takeNext()?.id)
        h.check("排队中 b 可暂停", scheduler2.pause("task_b").isSuccess)
        scheduler2.onTaskFinished("task_a", "/tmp/a.mp4", null, null)
        h.eq("暂停的 b 不被泵启动", null, scheduler2.takeNext()?.id)
        h.check("继续 b 成功", scheduler2.resume("task_b").isSuccess)
        h.eq("继续后 b 回队列", TaskStatus.QUEUED, store2.getById("task_b")?.status)
        h.eq("继续后 b 被泵启动", "task_b", scheduler2.takeNext()?.id)

        // 暂停保留进度；终态不可暂停；已暂停不可重复暂停。
        val store3 = InMemoryTaskStore()
        val scheduler3 = InMemoryQueueScheduler(store = store3, maxConcurrent = 3)
        scheduler3.enqueue(task("task_p", created = 1))
        scheduler3.takeNext()
        scheduler3.onProgress("task_p", downloadedBytes = 500, totalBytes = 1000, progress = 0.5f)
        scheduler3.pause("task_p")
        h.eq("暂停保留进度", 0.5f, store3.getById("task_p")?.progress)
        h.eq("暂停保留已下字节", 500L, store3.getById("task_p")?.downloadedBytes)
        h.check("重复暂停失败", scheduler3.pause("task_p").isFailure)
        scheduler3.enqueue(task("task_done", created = 2))
        scheduler3.takeNext()
        scheduler3.onTaskFinished("task_done", "/tmp/d.mp4", null, null)
        h.check("已完成不可暂停", scheduler3.pause("task_done").isFailure)
        h.check("已完成不可继续", scheduler3.resume("task_done").isFailure)
    }

    private fun playlistSort(h: TestHarness) {
        val entries = listOf(
            EntryInfo(1, "banana", "zoe", 300.0, 1000L),
            EntryInfo(2, "Apple", "amy", 60.0, null),
            EntryInfo(3, null, null, null, 500L),
            EntryInfo(4, "cherry", "amy", 120.0, 2000L),
        )
        h.eq("原始序", listOf(1, 2, 3, 4),
            PlaylistBatchPolicy.sorted(entries, SortField.ORIGINAL).map { it.index })
        h.eq("标题升序空值沉底", listOf(2, 1, 4, 3),
            PlaylistBatchPolicy.sorted(entries, SortField.TITLE).map { it.index })
        h.eq("标题降序空值仍沉底", listOf(4, 1, 2, 3),
            PlaylistBatchPolicy.sorted(entries, SortField.TITLE, ascending = false).map { it.index })
        h.eq("时长升序", listOf(2, 4, 1, 3),
            PlaylistBatchPolicy.sorted(entries, SortField.DURATION).map { it.index })
        h.eq("作者升序同值按序号", listOf(2, 4, 1, 3),
            PlaylistBatchPolicy.sorted(entries, SortField.AUTHOR).map { it.index })
        h.eq("日期升序无日期沉底", listOf(3, 1, 4, 2),
            PlaylistBatchPolicy.sorted(entries, SortField.DATE).map { it.index })
        h.eq("日期降序无日期沉底", listOf(4, 1, 3, 2),
            PlaylistBatchPolicy.sorted(entries, SortField.DATE, ascending = false).map { it.index })
        h.check("有日期可展示日期排序", PlaylistBatchPolicy.hasAnyDate(entries))
        h.check("全无日期不展示", !PlaylistBatchPolicy.hasAnyDate(
            entries.map { it.copy(dateEpochSec = null) }))
    }

    private fun playlistBatch(h: TestHarness) {
        val base = "%(title).140B.%(ext)s"
        h.check("空批量是 noop", BatchOptions().isNoop)
        h.check("改类型非 noop", !BatchOptions(extractAudio = true).isNoop)
        h.eq("无批量模板不变", base,
            PlaylistBatchPolicy.outputTemplateFor(base, BatchOptions()))
        h.check("无批量模板未改", !PlaylistBatchPolicy.templateChanged(base, BatchOptions()))
        h.eq("序号前缀（标题预算被序号占到 126B）", "%(playlist_index)03d - %(title).126B.%(ext)s",
            PlaylistBatchPolicy.outputTemplateFor(base, BatchOptions(indexPrefix = true)))
        h.eq("播放列表子目录", "%(playlist).150B/%(title).140B.%(ext)s",
            PlaylistBatchPolicy.outputTemplateFor(base, BatchOptions(playlistSubdir = true)))
        h.eq("子目录+序号", "%(playlist).150B/%(playlist_index)03d - %(title).126B.%(ext)s",
            PlaylistBatchPolicy.outputTemplateFor(
                base, BatchOptions(playlistSubdir = true, indexPrefix = true)))
        h.eq("空基础模板用默认", "%(playlist_index)03d - %(title).126B.%(ext)s",
            PlaylistBatchPolicy.outputTemplateFor("", BatchOptions(indexPrefix = true)))
        // 已有子目录/序号不重复加。
        val already = "%(playlist).150B/%(playlist_index)03d - %(title).126B.%(ext)s"
        h.eq("不重复加前缀", already,
            PlaylistBatchPolicy.outputTemplateFor(
                already, BatchOptions(playlistSubdir = true, indexPrefix = true)))
        // 自定义模板带目录段时序号加在文件名段。
        h.eq("序号加在最后一段", "%(uploader).100B/%(playlist_index)03d - %(title).100B.%(ext)s",
            PlaylistBatchPolicy.outputTemplateFor(
                "%(uploader).100B/%(title).100B.%(ext)s", BatchOptions(indexPrefix = true)))
        // 批量模板仍受字节守卫：长文本总预算不超 150。
        val guarded = PlaylistBatchPolicy.outputTemplateFor(
            "%(title)s.%(ext)s", BatchOptions(indexPrefix = true))
        h.check("批量模板过字节守卫", guarded.contains(".140B") || guarded.contains("B.%(ext)s"))
        h.eq("守卫后模板稳定", guarded, FilenameBudget.guardOutputTemplate(guarded))
    }

    private fun rename(h: TestHarness) {
        h.eq("清理路径分隔符", "a_b_c", RenamePolicy.sanitizeStem("a/b\\c"))
        h.eq("清理非法字符", "a_b_c_d_e_f_g_h",
            RenamePolicy.sanitizeStem("a:b*c?d\"e<f>g|h"))
        h.eq("去首尾点空格", "标题", RenamePolicy.sanitizeStem("  ..标题..  "))
        h.eq("控制字符删除", "ab", RenamePolicy.sanitizeStem("a\u0001b"))
        h.eq("路径穿越被清理", "_.._etc_passwd",
            RenamePolicy.sanitizeStem("../../etc/passwd"))
        val short = RenamePolicy.evaluate("我的视频")
        h.eq("短名生效", "我的视频", short.effective)
        h.eq("短名字节数", 12, short.effectiveBytes)
        h.check("短名未截断", !short.truncated)
        h.check("短名是改名", short.isRename)
        val empty = RenamePolicy.evaluate("   ")
        h.check("空名不改名", !empty.isRename)
        val longTitle = "长".repeat(60) // 180 字节
        val longEval = RenamePolicy.evaluate(longTitle)
        h.eq("长中文名截断前字节", 180, longEval.cleanedBytes)
        h.check("长中文名被截断", longEval.truncated)
        h.check("截断后不超 140B", longEval.effectiveBytes <= RenamePolicy.STEM_BUDGET_BYTES)
        h.eq("截断不劈多字节字", 46, longEval.effective.length) // 46*3=138
        val ascii = RenamePolicy.evaluate("a".repeat(200))
        h.eq("ASCII 截断到 140", 140, ascii.effectiveBytes)
        h.check("与原标题相同不算改名", RenamePolicy.isSameAsOriginal("标题", "标题"))
        h.check("与原标题不同算改名", !RenamePolicy.isSameAsOriginal("新标题", "标题"))
        h.check("原标题为空不判同", !RenamePolicy.isSameAsOriginal("标题", null))
        val sanitized = RenamePolicy.evaluate("a/b")
        h.check("清理被标记", sanitized.sanitized)
        h.check("未清理不标记", !RenamePolicy.evaluate("abc").sanitized)
    }
}
