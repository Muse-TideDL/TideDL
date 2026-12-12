package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * 第十一轮纯策略测试：订阅 diff/首次策略/间隔/上限/失败提示，
 * 烧录参数拼装/字幕挑选/无字幕判定/路径转义。
 */
object Batch3PolicyTest {

    fun runAll(): TestReport {
        val h = TestHarness("Batch3Policy")
        subscriptionInterval(h)
        subscriptionDiff(h)
        subscriptionMisc(h)
        burnGateAndArgs(h)
        burnPickSubtitle(h)
        burnFfmpegArgs(h)
        return h.report()
    }

    private fun subscriptionInterval(h: TestHarness) {
        h.check("间隔 60 合法", SubscriptionPolicy.isValidInterval(60))
        h.check("间隔 360 合法", SubscriptionPolicy.isValidInterval(360))
        h.check("间隔 1440 合法", SubscriptionPolicy.isValidInterval(1440))
        h.check("间隔 30 非法", !SubscriptionPolicy.isValidInterval(30))
        h.eq("间隔归一化 100→60", 60, SubscriptionPolicy.normalizeInterval(100))
        h.eq("间隔归一化 1000→1440", 1440, SubscriptionPolicy.normalizeInterval(1000))
        h.eq("下次检查时刻", 1_000L + 360 * 60_000L, SubscriptionPolicy.nextCheckAt(1_000L, 360))
        h.check("从未检查立即到期", SubscriptionPolicy.isDue(true, 0L, 360, 5_000L))
        h.check("停用永不到期", !SubscriptionPolicy.isDue(false, 0L, 360, 5_000L))
        h.check(
            "未到间隔不到期",
            !SubscriptionPolicy.isDue(true, 1_000L, 60, 1_000L + 59 * 60_000L),
        )
        h.check(
            "到间隔到期",
            SubscriptionPolicy.isDue(true, 1_000L, 60, 1_000L + 60 * 60_000L),
        )
    }

    private fun subscriptionDiff(h: TestHarness) {
        // 首次添加默认只记录不回溯。
        val first = SubscriptionPolicy.diff(
            seenKeys = emptyList(),
            entryKeys = listOf("yt:a", "yt:b", "yt:c"),
            firstRun = true,
        )
        h.eq("首次默认不下载", emptyList<String>(), first.toDownloadKeys)
        h.eq("首次记录现状", listOf("yt:a", "yt:b", "yt:c"), first.updatedSeenKeys)
        h.eq("首次无推迟", 0, first.deferredCount)

        // 首次下最新 N 条，其余只记录。
        val firstLatest = SubscriptionPolicy.diff(
            seenKeys = emptyList(),
            entryKeys = listOf("yt:a", "yt:b", "yt:c"),
            firstRun = true,
            firstRunLatest = 2,
        )
        h.eq("首次下最新2条", listOf("yt:a", "yt:b"), firstLatest.toDownloadKeys)
        h.eq("首次最新N仍全记录", listOf("yt:a", "yt:b", "yt:c"), firstLatest.updatedSeenKeys)

        // 首次 N 超上限钳制。
        val many = (1..30).map { "yt:$it" }
        val clamped = SubscriptionPolicy.diff(emptyList(), many, firstRun = true, firstRunLatest = 99)
        h.eq(
            "首次N钳制到上限",
            SubscriptionPolicy.MAX_FIRST_RUN_LATEST,
            clamped.toDownloadKeys.size,
        )

        // 常规检查只下新条目。
        val regular = SubscriptionPolicy.diff(
            seenKeys = listOf("yt:b", "yt:c"),
            entryKeys = listOf("yt:a", "yt:b", "yt:c"),
            firstRun = false,
        )
        h.eq("常规只下新的", listOf("yt:a"), regular.toDownloadKeys)
        h.eq("常规已见更新", listOf("yt:a", "yt:b", "yt:c"), regular.updatedSeenKeys)

        // 无新内容。
        val none = SubscriptionPolicy.diff(
            seenKeys = listOf("yt:a", "yt:b"),
            entryKeys = listOf("yt:a", "yt:b"),
            firstRun = false,
        )
        h.eq("无新内容不下载", emptyList<String>(), none.toDownloadKeys)

        // 单次上限：超出的推迟且不标记已见。
        val burst = (1..25).map { "yt:new$it" }
        val capped = SubscriptionPolicy.diff(
            seenKeys = listOf("yt:old"),
            entryKeys = burst + "yt:old",
            firstRun = false,
        )
        h.eq("单次上限20", SubscriptionPolicy.MAX_NEW_PER_CHECK, capped.toDownloadKeys.size)
        h.eq("推迟5条", 5, capped.deferredCount)
        h.check("推迟条目未标记已见", "yt:new25" !in capped.updatedSeenKeys)
        h.check("已下载条目已标记", "yt:new1" in capped.updatedSeenKeys)
        // 下次检查推迟的继续入队。
        val next = SubscriptionPolicy.diff(
            seenKeys = capped.updatedSeenKeys,
            entryKeys = burst + "yt:old",
            firstRun = false,
        )
        h.eq("推迟下次继续", 5, next.toDownloadKeys.size)
        h.eq("推迟下次无再推迟", 0, next.deferredCount)

        // 重复键只算一次；空键忽略。
        val dup = SubscriptionPolicy.diff(
            seenKeys = emptyList(),
            entryKeys = listOf("yt:a", "yt:a", "", "  ", "yt:b"),
            firstRun = false,
        )
        h.eq("重复键去重", listOf("yt:a", "yt:b"), dup.toDownloadKeys)

        // 已见上限截断。
        val seenMany = (1..600).map { "yt:seen$it" }
        val truncated = SubscriptionPolicy.diff(
            seenKeys = seenMany,
            entryKeys = listOf("yt:fresh"),
            firstRun = false,
        )
        h.eq("已见截断500", SubscriptionPolicy.MAX_SEEN_IDS, truncated.updatedSeenKeys.size)
        h.eq("已见最新在前", "yt:fresh", truncated.updatedSeenKeys.first())
    }

    private fun subscriptionMisc(h: TestHarness) {
        h.eq("条目键 extractor+id", "youtube:abc", SubscriptionPolicy.entryKey("YouTube", "abc", null))
        h.eq("条目键无extractor", "abc", SubscriptionPolicy.entryKey(null, "abc", "https://x.com/1"))
        h.eq(
            "条目键退回链接",
            "https://x.com/1",
            SubscriptionPolicy.entryKey("twitter", null, "https://x.com/1"),
        )
        h.eq("条目键全空为null", null, SubscriptionPolicy.entryKey(null, " ", null))

        h.eq("源链接合法", null, SubscriptionPolicy.validateSourceUrl("https://www.youtube.com/@chan"))
        h.check("源链接空拒绝", SubscriptionPolicy.validateSourceUrl(" ") != null)
        h.check("源链接非http拒绝", SubscriptionPolicy.validateSourceUrl("file:///etc/passwd") != null)

        h.check("仅WiFi计量网络推迟", SubscriptionPolicy.shouldDeferForNetwork(true, true))
        h.check("仅WiFi非计量不推迟", !SubscriptionPolicy.shouldDeferForNetwork(true, false))
        h.check("不限WiFi不推迟", !SubscriptionPolicy.shouldDeferForNetwork(false, true))

        h.check("连续失败3次提示", SubscriptionPolicy.shouldNoticeFailures(3))
        h.check("连续失败2次不提示", !SubscriptionPolicy.shouldNoticeFailures(2))

        val sanitized = SubscriptionPolicy.sanitizeError("ERROR cookie=abc123 token:xyz\nfailed")
        h.check("失败原因抹Cookie", !sanitized.contains("abc123"))
        h.check("失败原因去换行", !sanitized.contains("\n"))
        h.eq("失败原因为空有文案", "检查失败（无详情）", SubscriptionPolicy.sanitizeError(null))
        h.check(
            "失败原因截断",
            SubscriptionPolicy.sanitizeError("x".repeat(500)).length <= 201,
        )

        val encoded = SubscriptionPolicy.encodeSeenKeys(listOf("yt:a", "yt:b", "yt:a"))
        h.eq("已见编码去重", listOf("yt:a", "yt:b"), SubscriptionPolicy.decodeSeenKeys(encoded))
        h.eq("已见解码空", emptyList<String>(), SubscriptionPolicy.decodeSeenKeys(null))
        h.eq("已见解码空串", emptyList<String>(), SubscriptionPolicy.decodeSeenKeys(""))
    }

    private fun burnGateAndArgs(h: TestHarness) {
        h.check("视频可烧录", SubtitleBurnPolicy.shouldBurn(true, extractAudio = false, splitByChapter = false))
        h.check("关开关不烧", !SubtitleBurnPolicy.shouldBurn(false, false, false))
        h.check("纯音频不烧", !SubtitleBurnPolicy.shouldBurn(true, extractAudio = true, splitByChapter = false))
        h.check("章节拆分不烧", !SubtitleBurnPolicy.shouldBurn(true, false, splitByChapter = true))

        val burnArgs = SubtitleBurnPolicy.ytDlpSubtitleArgs(
            burnEnabled = true,
            downloadSubtitle = false,
            autoSubtitle = true,
            embedSubtitle = true,
            keepSubtitle = false,
            convertSubtitleFormat = "vtt",
        )
        h.check("烧录强制写字幕", burnArgs.writeSubs)
        h.check("烧录带自动字幕", burnArgs.writeAutoSubs)
        h.check("烧录不嵌入", !burnArgs.embedSubs)
        h.eq("烧录强制转srt", "srt", burnArgs.convertTo)

        val embedNoKeep = SubtitleBurnPolicy.ytDlpSubtitleArgs(
            burnEnabled = false,
            downloadSubtitle = true,
            autoSubtitle = false,
            embedSubtitle = true,
            keepSubtitle = false,
            convertSubtitleFormat = null,
        )
        h.check("嵌入不保留不写文件", !embedNoKeep.writeSubs && embedNoKeep.embedSubs)

        val embedKeep = SubtitleBurnPolicy.ytDlpSubtitleArgs(
            burnEnabled = false,
            downloadSubtitle = true,
            autoSubtitle = false,
            embedSubtitle = true,
            keepSubtitle = true,
            convertSubtitleFormat = "ass",
        )
        h.check("嵌入保留写文件", embedKeep.writeSubs && embedKeep.embedSubs)
        h.eq("非烧录转换沿用设置", "ass", embedKeep.convertTo)

        val noSub = SubtitleBurnPolicy.ytDlpSubtitleArgs(
            burnEnabled = false,
            downloadSubtitle = false,
            autoSubtitle = true,
            embedSubtitle = true,
            keepSubtitle = true,
            convertSubtitleFormat = "srt",
        )
        h.check(
            "不下字幕全关",
            !noSub.writeSubs && !noSub.writeAutoSubs && !noSub.embedSubs && noSub.convertTo == null,
        )
    }

    private fun burnPickSubtitle(h: TestHarness) {
        val siblings = listOf(
            "标题 [id].mp4",
            "标题 [id].en.srt",
            "标题 [id].zh-Hans.srt",
            "标题 [id].jpg",
            "别的视频.zh-Hans.srt",
        )
        h.eq(
            "按语言偏好挑字幕",
            "标题 [id].zh-Hans.srt",
            SubtitleBurnPolicy.pickSubtitleFile("标题 [id].mp4", siblings, listOf("zh-Hans", "en")),
        )
        h.eq(
            "无偏好确定性挑选",
            "标题 [id].en.srt",
            SubtitleBurnPolicy.pickSubtitleFile("标题 [id].mp4", siblings),
        )
        h.eq(
            "无字幕返回null",
            null,
            SubtitleBurnPolicy.pickSubtitleFile("标题 [id].mp4", listOf("标题 [id].mp4", "标题 [id].jpg")),
        )
        h.eq(
            "lrc不可烧录",
            null,
            SubtitleBurnPolicy.pickSubtitleFile("a.mp4", listOf("a.mp4", "a.zh.lrc")),
        )
        h.eq(
            "裁剪产物字幕匹配",
            "标题 [0-10].zh.srt",
            SubtitleBurnPolicy.pickSubtitleFile(
                "标题 [0-10].mp4",
                listOf("标题 [0-10].mp4", "标题 [0-10].zh.srt", "标题.zh.srt"),
                listOf("zh"),
            ),
        )
        h.eq(
            "无语言后缀字幕可挑",
            "a.srt",
            SubtitleBurnPolicy.pickSubtitleFile("a.mkv", listOf("a.mkv", "a.srt")),
        )
        h.check("mp4是视频", SubtitleBurnPolicy.isVideoFileName("a.mp4"))
        h.check("part不是视频", !SubtitleBurnPolicy.isVideoFileName("a.mp4.part"))
        h.check("srt不是视频", !SubtitleBurnPolicy.isVideoFileName("a.zh.srt"))
        h.check("jpg不是视频", !SubtitleBurnPolicy.isVideoFileName("a.jpg"))
    }

    private fun burnFfmpegArgs(h: TestHarness) {
        h.eq(
            "滤镜路径转义冒号",
            "/data/a\\:b.srt",
            SubtitleBurnPolicy.escapeFilterPath("/data/a:b.srt"),
        )
        h.eq(
            "滤镜路径转义单引号",
            "a'\\''b.srt",
            SubtitleBurnPolicy.escapeFilterPath("a'b.srt"),
        )
        h.eq(
            "滤镜路径转义方括号逗号",
            "标题 \\[0-10\\]\\,x.zh.srt",
            SubtitleBurnPolicy.escapeFilterPath("标题 [0-10],x.zh.srt"),
        )
        val filter = SubtitleBurnPolicy.subtitlesFilter("/data/标题.zh.srt")
        h.check("滤镜含subtitles", filter.startsWith("subtitles='"))
        h.check("滤镜含样式", filter.contains("force_style="))

        val args = SubtitleBurnPolicy.ffmpegArgs("/in.mp4", "/in.zh.srt", "/out.mp4")
        h.eq("ffmpeg首参-y", "-y", args.first())
        h.check("ffmpeg含输入", args.containsAll(listOf("-i", "/in.mp4")))
        h.check("ffmpeg含libx264", args.containsAll(listOf("-c:v", "libx264")))
        h.check("ffmpeg音频拷贝", args.containsAll(listOf("-c:a", "copy")))
        h.eq("ffmpeg末参输出", "/out.mp4", args.last())

        val fallback = SubtitleBurnPolicy.ffmpegArgs("/in.mp4", "/in.zh.srt", "/out.mp4", encoder = "mpeg4")
        h.check("兜底编码器mpeg4", fallback.containsAll(listOf("-c:v", "mpeg4")))
        h.check("兜底不用crf", !fallback.contains("-crf"))

        h.check("识别未知编码器", SubtitleBurnPolicy.isUnknownEncoder("Unknown encoder 'libx264'"))
        h.check("普通失败不误判", !SubtitleBurnPolicy.isUnknownEncoder("Invalid data found"))

        h.eq("烧录临时名", "标题.burned.mp4", SubtitleBurnPolicy.burnedTempName("标题.mkv"))
        h.eq("烧录最终名", "标题.mp4", SubtitleBurnPolicy.burnedFinalName("标题.webm"))
        h.check(
            "无字幕文案如实",
            SubtitleBurnPolicy.outcomeMessage(SubtitleBurnPolicy.BurnOutcome.NO_SUBTITLE)
                .contains("未烧录"),
        )
    }
}
