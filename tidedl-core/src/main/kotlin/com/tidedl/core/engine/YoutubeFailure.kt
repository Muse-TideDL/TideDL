package com.tidedl.core.engine

import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.SiteCatalog

/**
 * YouTube 失败分类与本地统计（第十二轮，alpha.11）。
 *
 * 背景（父代理评估）：TideDL 随包 QuickJS + yt-dlp 2026.12.06，
 * 默认 player_client 即最优（android_vr 需 GVS PO Token 只剩 360p、
 * web_safari/tv 直接失败），PO Token 本地生成需 Node/Deno 运行时、
 * curl-cffi 需重打随包 Python，本轮均不落地。本文件做的是评估后
 * 认为真正有用的部分：把 yt-dlp 的英文报错分类，给用户定向中文
 * 引导（去登录 Cookie / 等一等 / 换网络等），并在本地统计各分类
 * 次数，让「YouTube 到底卡在哪」有数据而不是猜。
 *
 * 纯 Kotlin 标准库、无 Android 类型；文案映射与持久化在 app 层。
 */

/** YouTube 失败分类。顺序即故障排查页的展示顺序。 */
enum class YoutubeFailureCategory {
    /** 触发机器人检测：Sign in to confirm you're not a bot 等。 */
    BOT_CHECK,

    /** 需要登录（或会员专属）：未登录拿不到。 */
    LOGIN_REQUIRED,

    /** 要求 PO Token（Proof of Origin / GVS）。 */
    PO_TOKEN_REQUIRED,

    /** 年龄限制：需登录且账号满龄。 */
    AGE_RESTRICTED,

    /** 地区限制：当前国家/地区不可看。 */
    REGION_BLOCKED,

    /** 私人视频 / 已删除 / 账号已终止。 */
    PRIVATE_OR_REMOVED,

    /** 限流：HTTP 429 / Too Many Requests / session rate-limited。 */
    RATE_LIMITED,

    /** 网络问题：超时、连接失败、DNS、SSL 等。 */
    NETWORK,

    /** 格式不可用：Requested format is not available / Only images 等。 */
    FORMAT_UNAVAILABLE,

    /** 未能识别的失败。 */
    UNKNOWN,
}

object YoutubeFailureClassifier {

    /**
     * 是否 YouTube 链接（youtube.com 及子域含 music.、youtu.be、
     * youtube-nocookie.com），复用站点目录判定，避免与路由漂移。
     * 非法/无 host 的输入返回 false。
     */
    fun isYoutubeUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = LinkRouter.parseUrl(url.trim())?.host ?: return false
        // parseUrl 的 host 可能带 :port，站点匹配前剥掉。
        val bareHost = host.substringBefore(':')
        return SiteCatalog.findByHost(bareHost)?.id == SiteCatalog.YOUTUBE.id
    }

    /**
     * 只对 YouTube 链接分类：非 YouTube 链接返回 null（调用方不
     * 展示 YouTube 定向提示、不计入 YouTube 统计），避免把 X 等
     * 站点的同名报错误判成 YouTube 问题。
     */
    fun classifyForUrl(url: String?, errorText: String?): YoutubeFailureCategory? {
        if (!isYoutubeUrl(url)) return null
        return classify(errorText)
    }

    /**
     * 按错误文本分类（大小写不敏感，空/空白 → UNKNOWN）。
     *
     * 匹配顺序有讲究（先具体、后通用）：
     * PO Token → 机器人检测 → 年龄 → 限流 → 地区 → 私人/删除 →
     * 登录 → 格式 → 网络。例：「Sign in to confirm you're not a bot」
     * 含 sign in 但必须是 BOT_CHECK 不是 LOGIN；「Private video.
     * Sign in if you've been granted access」必须是 PRIVATE；
     * PO Token 报错常伴 403，必须先于通用判断命中。
     */
    fun classify(errorText: String?): YoutubeFailureCategory {
        if (errorText.isNullOrBlank()) return YoutubeFailureCategory.UNKNOWN
        // 归一化：小写 + 弯引号转直引号（yt-dlp 报错里两种都出现过）。
        val text = errorText.lowercase()
            .replace('’', '\'')
            .replace('‘', '\'')
        fun anyOf(vararg needles: String): Boolean = needles.any { it in text }

        return when {
            anyOf(
                "po token", "po_token", "potoken", "proof of origin",
                "gvs po", "missing a po", "requires a po",
            ) -> YoutubeFailureCategory.PO_TOKEN_REQUIRED

            anyOf(
                "not a bot", "unusual traffic", "captcha",
                "confirm you are not a bot", "bot detection",
            ) -> YoutubeFailureCategory.BOT_CHECK

            anyOf(
                "confirm your age", "age-restricted", "age restricted",
                "inappropriate for some users", "age verification",
                "verify your age", "age gate",
            ) -> YoutubeFailureCategory.AGE_RESTRICTED

            anyOf(
                "too many requests", "rate-limited", "rate limited",
                "rate limit", "http error 429", "error 429", ": 429",
            ) -> YoutubeFailureCategory.RATE_LIMITED

            anyOf(
                "available in your country", "blocked it in your country",
                "not available in your country", "in your country",
                "geo-restricted", "geo restricted", "region-locked",
                "not available in your region",
            ) -> YoutubeFailureCategory.REGION_BLOCKED

            anyOf(
                "private video", "video is private", "this video is private",
                "has been removed", "removed by the uploader",
                "video unavailable", "no longer available",
                "account associated with this video has been terminated",
                "uploader has closed", "this video is not available",
                "video has been deleted",
            ) -> YoutubeFailureCategory.PRIVATE_OR_REMOVED

            anyOf(
                "please sign in", "sign in to", "login required",
                "log in to", "requires authentication",
                "authentication required", "use --cookies",
                "members-only", "members only", "join this channel",
                "channel's members", "registered users",
                "sign in if", "cookies are no longer valid",
                "login to confirm",
            ) -> YoutubeFailureCategory.LOGIN_REQUIRED

            anyOf(
                "requested format is not available",
                "requested format not available",
                "format is not available", "only images are available",
                "no video formats found", "no formats found",
                "no suitable formats",
            ) -> YoutubeFailureCategory.FORMAT_UNAVAILABLE

            anyOf(
                "timed out", "timeout", "connection reset",
                "connection refused", "connection aborted",
                "connection error", "urlopen error", "getaddrinfo",
                "name or service not known",
                "temporary failure in name resolution",
                "network is unreachable", "eof occurred",
                "certificate verify failed", "remote end closed",
                "ssl:", "ssl error", "broken pipe",
            ) -> YoutubeFailureCategory.NETWORK

            else -> YoutubeFailureCategory.UNKNOWN
        }
    }
}

/**
 * YouTube 失败本地统计模型：各分类计数 + 最近失败时间。
 * 只存计数与时间，不存链接/标题/任何凭据；app 层负责 MMKV 持久化
 * 与无痕模式门控，这里只做可单测的纯逻辑与编解码。
 * 口径：只记失败（每次失败记录 +1，同一链接重试再失败再 +1），
 * 成功不计数，因此没有「失败率」分母，故障排查页只展示次数。
 */
data class YoutubeFailureStats(
    val counts: Map<YoutubeFailureCategory, Int> = emptyMap(),
    val lastFailureAtMillis: Long = 0L,
) {
    val total: Int get() = counts.values.sum()

    fun countOf(category: YoutubeFailureCategory): Int = counts[category] ?: 0
}

object YoutubeFailureStatsPolicy {

    val EMPTY = YoutubeFailureStats()

    /** 记一次失败（不可变风格，返回新统计）。 */
    fun record(
        stats: YoutubeFailureStats,
        category: YoutubeFailureCategory,
        nowMillis: Long,
    ): YoutubeFailureStats {
        val updated = stats.counts.toMutableMap()
        updated[category] = (updated[category] ?: 0) + 1
        return YoutubeFailureStats(
            counts = updated,
            lastFailureAtMillis = maxOf(stats.lastFailureAtMillis, nowMillis),
        )
    }

    /**
     * 编码为单行字符串存 MMKV：`v1|last=<millis>|BOT_CHECK=2,UNKNOWN=1`。
     * 零计数分类不写，空统计编码为 `v1|last=0|`。
     */
    fun encode(stats: YoutubeFailureStats): String {
        val body = YoutubeFailureCategory.entries
            .filter { stats.countOf(it) > 0 }
            .joinToString(",") { "${it.name}=${stats.countOf(it)}" }
        return "v1|last=${stats.lastFailureAtMillis}|$body"
    }

    /**
     * 解码（容错：空/损坏/未知分类名/负数一律忽略对应项，
     * 整体不可解析时返回空统计，绝不抛异常拖垮故障排查页）。
     */
    fun decode(raw: String?): YoutubeFailureStats {
        if (raw.isNullOrBlank()) return EMPTY
        val parts = raw.split('|')
        if (parts.size < 3 || parts[0] != "v1") return EMPTY
        val last = parts[1].removePrefix("last=").toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val counts = mutableMapOf<YoutubeFailureCategory, Int>()
        if (parts[2].isNotBlank()) {
            for (pair in parts[2].split(',')) {
                val name = pair.substringBefore('=', "")
                val value = pair.substringAfter('=', "").toIntOrNull() ?: continue
                if (value <= 0) continue
                val category = YoutubeFailureCategory.entries
                    .firstOrNull { it.name == name } ?: continue
                counts[category] = value
            }
        }
        return YoutubeFailureStats(counts = counts, lastFailureAtMillis = last)
    }
}
