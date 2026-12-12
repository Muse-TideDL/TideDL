package com.tidedl.core.engine

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.YoutubeFailureCategory.AGE_RESTRICTED
import com.tidedl.core.engine.YoutubeFailureCategory.BOT_CHECK
import com.tidedl.core.engine.YoutubeFailureCategory.FORMAT_UNAVAILABLE
import com.tidedl.core.engine.YoutubeFailureCategory.LOGIN_REQUIRED
import com.tidedl.core.engine.YoutubeFailureCategory.NETWORK
import com.tidedl.core.engine.YoutubeFailureCategory.PO_TOKEN_REQUIRED
import com.tidedl.core.engine.YoutubeFailureCategory.PRIVATE_OR_REMOVED
import com.tidedl.core.engine.YoutubeFailureCategory.RATE_LIMITED
import com.tidedl.core.engine.YoutubeFailureCategory.REGION_BLOCKED
import com.tidedl.core.engine.YoutubeFailureCategory.UNKNOWN

/**
 * YouTube 失败分类与本地统计测试（第十二轮）。
 * 样例取 yt-dlp 真实英文报错形态（含 ERROR: [youtube] 前缀）。
 */
object YoutubeFailureTest {

    fun runAll(): TestReport {
        val h = TestHarness("YoutubeFailureTest")
        fun c(text: String?) = YoutubeFailureClassifier.classify(text)

        // --- 机器人检测（不能被 sign in 抢成 LOGIN） ---
        h.eq(
            "bot 直引号",
            BOT_CHECK,
            c("ERROR: [youtube] aqz-KE-bpKQ: Sign in to confirm you're not a bot. " +
                "This helps protect our community. Learn more"),
        )
        h.eq(
            "bot 弯引号",
            BOT_CHECK,
            c("ERROR: [youtube] x: Sign in to confirm you’re not a bot"),
        )
        h.eq("bot unusual traffic", BOT_CHECK,
            c("Our systems have detected unusual traffic from your computer network"))
        h.eq("bot 大写", BOT_CHECK, c("SIGN IN TO CONFIRM YOU'RE NOT A BOT"))

        // --- PO Token（优先于伴随的 403/登录措辞） ---
        h.eq(
            "po token gvs",
            PO_TOKEN_REQUIRED,
            c("WARNING: [youtube] The https formats require a GVS PO Token; " +
                "only 360p is available"),
        )
        h.eq(
            "po token 403 伴随",
            PO_TOKEN_REQUIRED,
            c("ERROR: unable to download video data: HTTP Error 403: Forbidden; " +
                "a PO Token is required for this client"),
        )
        h.eq("po_token 下划线", PO_TOKEN_REQUIRED,
            c("Missing po_token for player client"))

        // --- 年龄限制（不能被 sign in 抢成 LOGIN） ---
        h.eq(
            "age sign in confirm age",
            AGE_RESTRICTED,
            c("ERROR: [youtube] x: Sign in to confirm your age. " +
                "This video may be inappropriate for some users."),
        )
        h.eq("age-restricted", AGE_RESTRICTED,
            c("This video is age-restricted and only available on YouTube"))

        // --- 登录/会员 ---
        h.eq(
            "login please sign in",
            LOGIN_REQUIRED,
            c("ERROR: [youtube] x: Please sign in to view this video"),
        )
        h.eq(
            "login cookies 提示",
            LOGIN_REQUIRED,
            c("ERROR: This video is only available for registered users. " +
                "Use --cookies to pass cookies"),
        )
        h.eq(
            "members only",
            LOGIN_REQUIRED,
            c("Join this channel to get access to members-only content like this video"),
        )
        h.eq(
            "cookies 失效",
            LOGIN_REQUIRED,
            c("WARNING: [youtube] The provided YouTube account cookies are no longer valid"),
        )

        // --- 地区限制（不能被 not available 抢成 PRIVATE） ---
        h.eq(
            "region country",
            REGION_BLOCKED,
            c("ERROR: [youtube] x: This video is not available in your country"),
        )
        h.eq(
            "region uploader",
            REGION_BLOCKED,
            c("The uploader has not made this video available in your country"),
        )
        h.eq(
            "region blocked",
            REGION_BLOCKED,
            c("This video contains content from SME, who has blocked it in your country"),
        )

        // --- 私人/删除（不能被 sign in if 抢成 LOGIN） ---
        h.eq(
            "private sign in if",
            PRIVATE_OR_REMOVED,
            c("ERROR: [youtube] x: Private video. Sign in if you've been granted access to this video"),
        )
        h.eq(
            "removed",
            PRIVATE_OR_REMOVED,
            c("ERROR: [youtube] x: Video unavailable. This video has been removed by the uploader"),
        )
        h.eq(
            "terminated",
            PRIVATE_OR_REMOVED,
            c("Video unavailable. The account associated with this video has been terminated"),
        )

        // --- 限流 ---
        h.eq("429", RATE_LIMITED,
            c("ERROR: unable to download video data: HTTP Error 429: Too Many Requests"))
        h.eq(
            "rate-limited session",
            RATE_LIMITED,
            c("The current session has been rate-limited by YouTube for up to an hour"),
        )

        // --- 格式不可用 ---
        h.eq(
            "format requested",
            FORMAT_UNAVAILABLE,
            c("ERROR: [youtube] x: Requested format is not available. " +
                "Use --list-formats for a list of available formats"),
        )
        h.eq(
            "only images",
            FORMAT_UNAVAILABLE,
            c("ERROR: [youtube] x: Only images are available for download. " +
                "Use --list-formats to see them"),
        )

        // --- 网络 ---
        h.eq("timeout", NETWORK,
            c("ERROR: Unable to download webpage: The read operation timed out"))
        h.eq(
            "connection reset",
            NETWORK,
            c("ERROR: unable to download video data: Connection reset by peer"),
        )
        h.eq(
            "dns",
            NETWORK,
            c("ERROR: Unable to download API page: <urlopen error [Errno -2] " +
                "Name or service not known>"),
        )
        h.eq("ssl", NETWORK,
            c("ERROR: Unable to download webpage: SSL: CERTIFICATE_VERIFY_FAILED"))

        // --- 未知/空 ---
        h.eq("null 未知", UNKNOWN, c(null))
        h.eq("空串未知", UNKNOWN, c(""))
        h.eq("空白未知", UNKNOWN, c("   "))
        h.eq(
            "裸 403 未知（不误导查网络）",
            UNKNOWN,
            c("ERROR: Unable to download webpage: HTTP Error 403: Forbidden"),
        )
        h.eq("无关报错未知", UNKNOWN, c("ERROR: Postprocessing failed: ffmpeg not found"))

        // --- 只对 YouTube 链接启用 ---
        val botText = "Sign in to confirm you're not a bot"
        h.eq("youtube.com 分类", BOT_CHECK,
            YoutubeFailureClassifier.classifyForUrl("https://www.youtube.com/watch?v=x", botText))
        h.eq("youtu.be 分类", BOT_CHECK,
            YoutubeFailureClassifier.classifyForUrl("https://youtu.be/dQw4w9WgXcQ", botText))
        h.eq("music.youtube 分类", BOT_CHECK,
            YoutubeFailureClassifier.classifyForUrl("https://music.youtube.com/watch?v=x", botText))
        h.eq("m.youtube 分类", BOT_CHECK,
            YoutubeFailureClassifier.classifyForUrl("https://m.youtube.com/watch?v=x", botText))
        h.eq("无 scheme youtube", BOT_CHECK,
            YoutubeFailureClassifier.classifyForUrl("youtube.com/watch?v=x", botText))
        h.eq("X 链接不误判", null,
            YoutubeFailureClassifier.classifyForUrl("https://x.com/user/status/123", botText))
        h.eq("bilibili 不误判", null,
            YoutubeFailureClassifier.classifyForUrl("https://www.bilibili.com/video/BV1", botText))
        h.eq("假 youtube 域名不误判", null,
            YoutubeFailureClassifier.classifyForUrl("https://youtube.com.evil.example/watch?v=x", botText))
        h.eq("空链接不分类", null,
            YoutubeFailureClassifier.classifyForUrl(null, botText))
        h.check("isYoutubeUrl youtu.be",
            YoutubeFailureClassifier.isYoutubeUrl("https://youtu.be/abc"))
        h.check("isYoutubeUrl 非 youtube",
            !YoutubeFailureClassifier.isYoutubeUrl("https://vimeo.com/123"))

        // --- 统计模型 ---
        var stats = YoutubeFailureStatsPolicy.EMPTY
        h.eq("空统计总计", 0, stats.total)
        stats = YoutubeFailureStatsPolicy.record(stats, BOT_CHECK, 1_000L)
        stats = YoutubeFailureStatsPolicy.record(stats, BOT_CHECK, 2_000L)
        stats = YoutubeFailureStatsPolicy.record(stats, NETWORK, 1_500L)
        h.eq("bot 计数", 2, stats.countOf(BOT_CHECK))
        h.eq("network 计数", 1, stats.countOf(NETWORK))
        h.eq("未记分类为 0", 0, stats.countOf(PO_TOKEN_REQUIRED))
        h.eq("总计", 3, stats.total)
        h.eq("最近失败时间取最大", 2_000L, stats.lastFailureAtMillis)

        val encoded = YoutubeFailureStatsPolicy.encode(stats)
        h.eq("编解码往返", stats, YoutubeFailureStatsPolicy.decode(encoded))
        h.eq(
            "空统计编解码往返",
            YoutubeFailureStatsPolicy.EMPTY,
            YoutubeFailureStatsPolicy.decode(
                YoutubeFailureStatsPolicy.encode(YoutubeFailureStatsPolicy.EMPTY)
            ),
        )
        h.eq("解码 null", YoutubeFailureStatsPolicy.EMPTY,
            YoutubeFailureStatsPolicy.decode(null))
        h.eq("解码损坏", YoutubeFailureStatsPolicy.EMPTY,
            YoutubeFailureStatsPolicy.decode("garbage"))
        val tolerant = YoutubeFailureStatsPolicy.decode("v1|last=5000|BOT_CHECK=3,NOPE=9,NETWORK=-1,UNKNOWN=2")
        h.eq("解码容错 bot", 3, tolerant.countOf(BOT_CHECK))
        h.eq("解码容错丢未知分类与负数总计", 5, tolerant.total)
        h.eq("解码容错 last", 5_000L, tolerant.lastFailureAtMillis)

        return h.report()
    }
}
