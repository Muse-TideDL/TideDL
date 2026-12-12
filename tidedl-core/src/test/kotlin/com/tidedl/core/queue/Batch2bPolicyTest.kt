package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.MediaKind

/**
 * 第十轮（YTDLnis 第二批下半）纯逻辑测试：
 * 定时到期/校验/退避、调度泵只放行到期任务、裁剪解析/校验/编码、
 * 自动化 Intent 白名单与安全边界。
 */
object Batch2bPolicyTest {

    private const val NOW = 1_800_000_000_000L

    fun runAll(): TestReport {
        val h = TestHarness("Batch2bPolicyTest")
        schedule(h)
        schedulerGating(h)
        clip(h)
        automation(h)
        return h.report()
    }

    private fun schedule(h: TestHarness) {
        h.eq("无定时恒到期", true, SchedulePolicy.isDue(null, NOW))
        h.eq("0 视为无定时", true, SchedulePolicy.isDue(0L, NOW))
        h.eq("未来未到期", false, SchedulePolicy.isDue(NOW + 60_000, NOW))
        h.eq("等于现在到期", true, SchedulePolicy.isDue(NOW, NOW))
        h.eq("过去到期", true, SchedulePolicy.isDue(NOW - 1, NOW))
        h.eq("延迟计算", 60_000L, SchedulePolicy.delayMillis(NOW + 60_000, NOW))
        h.eq("已到期延迟 0", 0L, SchedulePolicy.delayMillis(NOW - 5, NOW))
        h.eq("过去时间拒绝", true, SchedulePolicy.validate(NOW - 1, NOW) != null)
        h.eq("未来 1 小时合法", null, SchedulePolicy.validate(NOW + 3_600_000, NOW))
        h.eq("超 30 天拒绝", true,
            SchedulePolicy.validate(NOW + SchedulePolicy.MAX_SCHEDULE_AHEAD_MILLIS + 1, NOW) != null)
        h.eq("正好 30 天合法", null,
            SchedulePolicy.validate(NOW + SchedulePolicy.MAX_SCHEDULE_AHEAD_MILLIS, NOW))
        h.eq("退避第 0 次 30s", 30_000L, SchedulePolicy.retryBackoffMillis(0))
        h.eq("退避第 1 次 60s", 60_000L, SchedulePolicy.retryBackoffMillis(1))
        h.eq("退避封顶 1 小时", SchedulePolicy.MAX_RETRY_BACKOFF_MILLIS,
            SchedulePolicy.retryBackoffMillis(20))
        h.eq("负尝试按 0", 30_000L, SchedulePolicy.retryBackoffMillis(-3))
        h.eq("延迟 15 分钟", NOW + 900_000L, SchedulePolicy.fromDelayMinutes(15, NOW))
        h.eq("延迟 0 拒绝", null, SchedulePolicy.fromDelayMinutes(0, NOW))
        h.eq("延迟超限拒绝", null, SchedulePolicy.fromDelayMinutes(60L * 24 * 31, NOW))
    }

    private fun task(id: String, created: Long, scheduledAt: Long? = null) = DownloadTask(
        id = id,
        sourceUrl = "https://example.com/$id",
        normalizedUrl = "https://example.com/$id",
        engine = EngineId.YTDLP,
        type = MediaKind.VIDEO,
        createdAtMillis = created,
        updatedAtMillis = created,
        scheduledAtMillis = scheduledAt,
    )

    private fun schedulerGating(h: TestHarness) {
        val store = InMemoryTaskStore()
        val scheduler = InMemoryQueueScheduler(store = store, nowMillis = { NOW })
        scheduler.enqueue(task("future", created = 1, scheduledAt = NOW + 3_600_000))
        scheduler.enqueue(task("due", created = 2))
        // 队首是未到期定时任务时，后面的到期任务仍可先跑（不被堵死）。
        h.eq("泵跳过未到期取到期任务", "due", scheduler.takeNext()?.id)
        h.eq("未到期任务不被取出", null, scheduler.takeNext()?.id)
        h.eq("未到期任务保持 QUEUED", TaskStatus.QUEUED, store.getById("future")?.status)

        val store2 = InMemoryTaskStore()
        var clock = NOW
        val scheduler2 = InMemoryQueueScheduler(store = store2, nowMillis = { clock })
        scheduler2.enqueue(task("later", created = 1, scheduledAt = NOW + 60_000))
        h.eq("到点前取不到", null, scheduler2.takeNext()?.id)
        clock = NOW + 60_000
        h.eq("到点后可取", "later", scheduler2.takeNext()?.id)
    }

    private fun clip(h: TestHarness) {
        h.eq("纯秒解析", 90, ClipPolicy.parseTimestamp("90"))
        h.eq("分秒解析", 90, ClipPolicy.parseTimestamp("1:30"))
        h.eq("时分秒解析", 3723, ClipPolicy.parseTimestamp("1:02:03"))
        h.eq("90 分钟合法", 5400, ClipPolicy.parseTimestamp("90:00"))
        h.eq("1:90 非法", null, ClipPolicy.parseTimestamp("1:90"))
        h.eq("负数非法", null, ClipPolicy.parseTimestamp("-5"))
        h.eq("字母非法", null, ClipPolicy.parseTimestamp("ab"))
        h.eq("空非法", null, ClipPolicy.parseTimestamp(""))
        h.eq("四段非法", null, ClipPolicy.parseTimestamp("1:2:3:4"))

        h.eq("空输入不裁剪", emptyList<ClipSection>(), ClipPolicy.parseSections(""))
        h.eq("单段", listOf(ClipSection(30, 60)), ClipPolicy.parseSections("0:30-1:00"))
        h.eq("纯秒单段", listOf(ClipSection(30, 60)), ClipPolicy.parseSections("30-60"))
        h.eq("多段", listOf(ClipSection(30, 60), ClipSection(120, 165)),
            ClipPolicy.parseSections("0:30-1:00, 2:00-2:45"))
        h.eq("结束等于开始拒绝", null, ClipPolicy.parseSections("60-60"))
        h.eq("结束早于开始拒绝", null, ClipPolicy.parseSections("90-60"))
        h.eq("超总时长拒绝", null, ClipPolicy.parseSections("0-200", durationSec = 120))
        h.eq("等于总时长合法", listOf(ClipSection(0, 120)),
            ClipPolicy.parseSections("0-120", durationSec = 120))
        h.eq("一段非法整体拒绝", null, ClipPolicy.parseSections("0-30,xx-yy"))
        h.eq("超段数拒绝", null,
            ClipPolicy.parseSections((0..8).joinToString(",") { "${it * 10}-${it * 10 + 5}" }))
        h.eq("yt-dlp 参数", "*30-60", ClipSection(30, 60).toYtDlpArg())
        h.eq("编码往返", listOf(ClipSection(30, 60), ClipSection(120, 165)),
            ClipPolicy.decode(ClipPolicy.encode(
                listOf(ClipSection(30, 60), ClipSection(120, 165)))))
        h.eq("损坏编码回空", emptyList<ClipSection>(), ClipPolicy.decode("garbage"))
        h.eq("空编码回空", emptyList<ClipSection>(), ClipPolicy.decode(null))
        h.eq("滑杆校验合法", null, ClipPolicy.validate(ClipSection(10, 20), 100))
        h.eq("滑杆校验超长", true, ClipPolicy.validate(ClipSection(10, 200), 100) != null)
        h.eq("时间戳展示分秒", "1:30", ClipPolicy.formatTimestamp(90))
        h.eq("时间戳展示时分秒", "1:02:03", ClipPolicy.formatTimestamp(3723))
    }

    private fun automation(h: TestHarness) {
        fun parse(extras: Map<String, Any?>) = AutomationPolicy.parse(extras, NOW)

        val ok = parse(mapOf("url" to "https://x.com/a/status/1"))
        h.eq("默认快速模式", true,
            ok is AutomationPolicy.Result.Ok && ok.request.mode == AutomationPolicy.Mode.QUICK)
        val preset = parse(mapOf("url" to "https://example.com/v", "mode" to "PRESET"))
        h.eq("模式大小写不敏感", true,
            preset is AutomationPolicy.Result.Ok &&
                preset.request.mode == AutomationPolicy.Mode.PRESET)
        h.eq("未知模式拒绝", true,
            parse(mapOf("url" to "https://example.com/v", "mode" to "turbo"))
                is AutomationPolicy.Result.Rejected)
        h.eq("缺链接拒绝", true, parse(emptyMap()) is AutomationPolicy.Result.Rejected)
        h.eq("file scheme 拒绝", true,
            parse(mapOf("url" to "file:///etc/passwd")) is AutomationPolicy.Result.Rejected)
        h.eq("javascript scheme 拒绝", true,
            parse(mapOf("url" to "javascript:alert(1)")) is AutomationPolicy.Result.Rejected)
        h.eq("命令参数整体拒绝", true,
            parse(mapOf("url" to "https://example.com/v", "command" to "rm -rf"))
                is AutomationPolicy.Result.Rejected)
        h.eq("模板参数整体拒绝", true,
            parse(mapOf("url" to "https://example.com/v", "template" to "x"))
                is AutomationPolicy.Result.Rejected)

        val delayed = parse(mapOf(
            "url" to "https://example.com/v", "delay_minutes" to 30,
        ))
        h.eq("相对延迟定时", true,
            delayed is AutomationPolicy.Result.Ok &&
                delayed.request.scheduledAtMillis == NOW + 1_800_000L)
        val absolute = parse(mapOf(
            "url" to "https://example.com/v",
            "schedule_at_millis" to (NOW + 60_000).toString(),
        ))
        h.eq("绝对时刻字符串定时", true,
            absolute is AutomationPolicy.Result.Ok &&
                absolute.request.scheduledAtMillis == NOW + 60_000L)
        h.eq("过去定时拒绝", true,
            parse(mapOf("url" to "https://example.com/v", "schedule_at_millis" to NOW - 1))
                is AutomationPolicy.Result.Rejected)

        val clipped = parse(mapOf(
            "url" to "https://example.com/v", "clip" to "0:30-1:00",
            "clip_precise" to "true",
        ))
        h.eq("裁剪参数", true,
            clipped is AutomationPolicy.Result.Ok &&
                clipped.request.clipSections == listOf(ClipSection(30, 60)) &&
                clipped.request.clipPrecise)
        h.eq("坏裁剪拒绝", true,
            parse(mapOf("url" to "https://example.com/v", "clip" to "soon-later"))
                is AutomationPolicy.Result.Rejected)
        h.eq("图片模式裁剪拒绝", true,
            parse(mapOf(
                "url" to "https://example.com/v", "mode" to "image", "clip" to "0-10",
            )) is AutomationPolicy.Result.Rejected)
        h.eq("音频模式裁剪合法", true,
            parse(mapOf(
                "url" to "https://example.com/v", "mode" to "audio", "clip" to "0-10",
            )) is AutomationPolicy.Result.Ok)
    }
}
