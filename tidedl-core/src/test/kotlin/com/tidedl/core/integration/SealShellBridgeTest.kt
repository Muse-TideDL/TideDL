package com.tidedl.core.integration

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.cookie.NetscapeCookieParser
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.MixedPostSplitter
import com.tidedl.core.engine.YtDlpEngine
import com.tidedl.core.integration.SealPreviewMapper.SealFormatInput
import com.tidedl.core.integration.SealPreviewMapper.SealProbeInput
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind

/**
 * Stage-0 外壳集成测试：路由 → 预览映射 → 拆分 → 参数生成与校验 →
 * 命名渲染 → Cookie 文本解析，整条链路的纯 Kotlin 部分。
 *
 * 注意：这里只测“已实现的部分”。真实下载执行、Room、Keystore、
 * OkHttp 图片下载都在壳工程 / 真机验证，不在本模块假装测通。
 */
object SealShellBridgeTest {

    /** X 混合帖 JSON：2 图 + 1 视频（formats 非空）。 */
    private val X_MIXED_JSON = """
        {
          "id": "1234567891",
          "title": "mixed post",
          "uploader": "someuser",
          "formats": [{"format_id": "18", "ext": "mp4", "width": 1280, "height": 720}],
          "thumbnails": [
            {"url": "https://pbs.twimg.com/media/EEE555?format=jpg&name=small", "width": 680, "height": 680},
            {"url": "https://pbs.twimg.com/media/FFF666?format=jpg&name=small", "width": 680, "height": 680}
          ]
        }
    """.trimIndent()

    private val NETSCAPE_SAMPLE = """
        # Netscape HTTP Cookie File
        #HttpOnly_.youtube.com	TRUE	/	TRUE	1790000000	SID	abc123
        .youtube.com	TRUE	/	FALSE	0	SSID	xyz
        badline-without-tabs
        .example.com	TRUE	/	FALSE	not-a-number	BAD	skipme
    """.trimIndent()

    fun runAll(): TestReport {
        val h = TestHarness("SealShellBridgeTest")

        // --- 1. 路由 → 预览映射 → 拆分（X 混合帖全链路）---
        val route = LinkRouter.route("https://x.com/someuser/status/1234567891")
        h.eq("X 帖子路由为 MIXED_POST", MediaKind.MIXED_POST, route.kind)
        val input = SealProbeInput(
            sourceUrl = route.normalizedUrl,
            siteId = route.site?.id,
            title = "mixed post",
            author = "someuser",
            thumbnailUrl = null,
            durationSeconds = null,
            formats = listOf(
                SealFormatInput("18", "720p", "mp4", "avc1", "mp4a", 1280.0, 720.0, null, null),
            ),
            rawDumpJson = X_MIXED_JSON,
        )
        val probe = SealPreviewMapper.toProbeResult(input)
        h.eq("混合帖 probe 含 3 个媒体项（1 视频 + 2 图）", 3, probe.mediaItems.size)
        h.check("混合帖 probe 有原图", probe.isOriginalQuality)
        h.check("图片项走 NATIVE_IMAGE", probe.mediaItems.any { it.preferredEngine == EngineId.NATIVE_IMAGE })
        h.check("视频项走 YTDLP", probe.mediaItems.any { it.preferredEngine == EngineId.YTDLP })
        val preview = SealPreviewMapper.toPreviewModel(input)
        h.check("预览模型识别为混合帖", preview.isMixed)
        h.eq("预览模型有 2 张图", 2, preview.images.size)
        h.check("预览模型图片全部原图", preview.images.all { it.isOriginal })
        val parent = DownloadTask.newQueued(
            sourceUrl = route.normalizedUrl,
            normalizedUrl = route.normalizedUrl,
            engine = EngineId.YTDLP,
            type = MediaKind.MIXED_POST,
            siteId = route.site?.id,
            title = "mixed post",
            author = "someuser",
        )
        val plan = MixedPostSplitter.split(probe, parent)
        h.check("混合帖拆成多个子任务", plan.split)
        h.eq("混合帖拆成 2 个子任务", 2, plan.subtasks.size)
        h.check("子任务共享 groupId", plan.subtasks.all { it.groupId == plan.groupId })
        h.check("图片子任务引擎为 NATIVE_IMAGE", plan.subtasks.any { it.engine == EngineId.NATIVE_IMAGE })
        h.check("视频子任务引擎为 YTDLP", plan.subtasks.any { it.engine == EngineId.YTDLP })

        // --- 2. 纯视频预览：无 raw JSON 时不做图片提取 ---
        val videoOnly = SealPreviewMapper.toProbeResult(
            SealProbeInput(
                sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                siteId = "youtube",
                title = "test video",
                author = "author",
                thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                durationSeconds = 213,
                formats = listOf(
                    SealFormatInput("137", "1080p", "mp4", "avc1", "none", 1920.0, 1080.0, 320000000.0, null),
                    SealFormatInput("140", null, "m4a", "none", "mp4a", null, null, 12000000.0, null),
                ),
                rawDumpJson = null,
            )
        )
        h.eq("纯视频 probe 有 1 个媒体项", 1, videoOnly.mediaItems.size)
        h.eq("纯视频 probe 格式 2 个", 2, videoOnly.formats.size)
        h.check("音频格式判定正确", videoOnly.formats[1].isAudioOnly)
        h.check("视频格式标签含 1080p", videoOnly.formats[0].label.contains("1080p"))

        // --- 3. 偏好映射：P0 字段搬运与空白归一化 ---
        val options = SealOptionsMapper.toDownloadOptions(
            SealPreferencesInput(
                audioOnly = false,
                selectedFormatId = "  ",
                formatSorter = "res:1080",
                audioFormat = "flac",
                subtitleLangs = listOf("zh-CN", ""),
                embedSubtitles = true,
                autoSubtitles = true,
                autoTranslatedSubtitles = false,
                convertSubtitleFormat = "exe",
                embedThumbnail = true,
                writeThumbnail = true,
                cookieProfileId = "profile-1",
                useAria2c = true,
                concurrentFragments = 4,
                maxDownloadRateKbps = 500,
                proxyUrl = "",
                forceIpv4 = true,
                restrictFilenames = true,
            )
        )
        h.eq("空白 formatId 归一化为 null", null, options.selectedFormatId)
        h.eq("排序器保留", "res:1080", options.formatSorter)
        h.eq("非法音频格式回落 mp3", "mp3", options.audioFormat)
        h.eq("字幕语言去空白", listOf("zh-CN"), options.subtitleLangs)
        h.eq("非法字幕转码格式忽略", null, options.convertSubtitleFormat)
        h.eq("aria2c 保留", true, options.useAria2c)
        h.eq("空白代理忽略", null, options.proxyUrl)

        // --- 4. 参数生成 + 校验：正常参数无 ERROR ---
        val task = DownloadTask.newQueued(
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            normalizedUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            engine = EngineId.YTDLP,
            type = MediaKind.VIDEO,
            siteId = "youtube",
            title = "test video",
        )
        val engine = YtDlpEngine()
        val args = engine.buildCommandArgs(
            task = task,
            outputDir = "/storage/emulated/0/Download",
            outputTemplate = "%(title).200B.%(ext)s",
            options = SealOptionsMapper.toDownloadOptions(
                SealPreferencesInput(selectedFormatId = "137+140", maxDownloadRateKbps = 500)
            ),
        )
        val issues = ArgsDiffChecker.checkGenerated(args)
        h.check("正常参数无 ERROR", issues.none { it.severity == ArgsDiffChecker.Severity.ERROR })
        h.check("参数末尾是源链接", args.last() == task.sourceUrl)
        h.check("参数含 -f 137+140", args.contains("-f") && args.contains("137+140"))

        // --- 5. 参数校验：互斥与禁令 ---
        val badArgs = listOf("--no-mtime", "-f", "137", "-S", "res", "--cookies", "/data/cookies.txt", "https://example.com/v")
        val badIssues = ArgsDiffChecker.checkGenerated(badArgs)
        h.check("同时 -f 与 -S 报 ERROR", badIssues.any { it.arg == "-f/-S" && it.severity == ArgsDiffChecker.Severity.ERROR })
        h.check("固定名 cookies.txt 报 ERROR", badIssues.any { it.arg == "--cookies" && it.severity == ArgsDiffChecker.Severity.ERROR })
        val ariaArgs = listOf("--no-mtime", "--downloader", "libaria2c.so", "--concurrent-fragments", "4", "https://example.com/v")
        h.check("aria2c 与并发分片互斥报 ERROR", ArgsDiffChecker.checkGenerated(ariaArgs).any { it.severity == ArgsDiffChecker.Severity.ERROR })

        // --- 6. 参数 diff：Q-13 已知项识别 ---
        val reference = listOf("--no-mtime", "-f", "137", "-P", "/sdcard/Download", "--playlist-items", "1", "https://example.com/v")
        val generated = listOf("--no-mtime", "-f", "137", "-o", "/sdcard/Download/%(title)s.%(ext)s", "https://example.com/v")
        val diffs = ArgsDiffChecker.diff(reference, generated)
        h.check("diff 检出 -P 为仅参考侧有", diffs.any { it.token == "-P" && it.kind == ArgsDiffChecker.DiffKind.ONLY_IN_REFERENCE })
        h.check("-P 属于 Q-13 已知差异", diffs.filter { it.token == "-P" }.all { ArgsDiffChecker.isExpectedDiff(it) })
        h.check("diff 检出 -o 为仅生成侧有", diffs.any { it.token == "-o" && it.kind == ArgsDiffChecker.DiffKind.ONLY_IN_GENERATED })
        h.check("-o 不属于已知差异（须人工确认）", diffs.filter { it.token == "-o" }.none { ArgsDiffChecker.isExpectedDiff(it) })
        h.eq("相同参数表无差异", 0, ArgsDiffChecker.diff(args, args).size)

        // --- 7. 命名桥 ---
        h.eq(
            "视频命名渲染",
            "someuser/2026-12-06 mixed post [720p].mp4",
            NamingBridge.suggestedVideoPath("mixed post", "someuser", "20261206", "720p", "mp4"),
        )
        h.eq(
            "图集命名渲染",
            "x/someuser/1234567891/001.jpg",
            NamingBridge.suggestedGalleryPath("x", "someuser", "1234567891", 1, "jpg"),
        )
        h.check("非法字符被清理", !NamingBridge.suggestedVideoPath("a/b:c", "x", null, null, "mp4").contains(":"))
        h.check("非法字符被清理（斜杠）", !NamingBridge.suggestedVideoPath("a/b:c", "x", null, null, "mp4").contains("a/b"))

        // --- 8. Netscape 解析 ---
        val parsed = NetscapeCookieParser.parseNetscape(NETSCAPE_SAMPLE)
        h.eq("Netscape 解析出 2 条", 2, parsed.entries.size)
        h.eq("Netscape 跳过 2 行坏数据", 2, parsed.skipped)
        h.eq("首条域名", ".youtube.com", parsed.entries[0].domain)
        h.check("首条 httpOnly", parsed.entries[0].httpOnly)
        h.eq("首条值", "abc123", parsed.entries[0].value)
        h.eq("会话 Cookie 过期为 0", 0L, parsed.entries[1].expiresAtSeconds)
        val header = NetscapeCookieParser.parseCookieHeader("SID=abc123; SSID=xyz; BADSEGMENT; =noname", ".youtube.com")
        h.eq("请求头解析出 2 条", 2, header.entries.size)
        h.eq("请求头跳过 2 段", 2, header.skipped)
        h.eq("请求头域名取传入值", ".youtube.com", header.entries[0].domain)
        h.eq("空域名请求头返回空", 0, NetscapeCookieParser.parseCookieHeader("A=b", "").entries.size)

        return h.report()
    }
}
