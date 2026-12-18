package com.tidedl.core.router

/**
 * 站点目录：每个站点一条记录，只描述“域名 + 默认分类 + 默认引擎”。
 *
 * 设计说明（对应计划书第 3 章“智能路由”）：
 * - 路由分两步：先按域名命中站点（[SiteCatalog]），再按路径细化分类（[LinkRouter]）。
 *   这样新增站点时只改目录，不动路由逻辑。
 * - [defaultKind] 是该站点最常见的形态；路径规则命中时会被更精确的分类覆盖。
 * - gallery-dl 与 yt-dlp 的站点支持以各自上游文档为准；这里只收录
 *   计划书点名的主流站 + 常见直链，不承诺“万能”。
 * - 本文件不含任何上游 Seal 源码，域名表为公开常识整理。
 */
data class Site(
    /** 稳定 ID，用作任务的 site 字段与归档模板里的 {site}。 */
    val id: String,
    val displayName: String,
    /**
     * 域名匹配项：精确域名（如 "youtube.com"）或通配（如 "*.youtube.com"，
     * 匹配任意级子域名）。匹配时忽略大小写与开头的 "www."。
     */
    val hosts: List<String>,
    /** 该站点最常见的媒体形态。 */
    val defaultKind: MediaKind,
    /** 该站点默认走哪个引擎。混合形态站点用 [EngineKind.BOTH]。 */
    val defaultEngine: EngineKind,
    /** 给 UI / 日志的备注，例如“短链需先解析”。 */
    val note: String = "",
)

/** 路由要用的引擎建议。BOTH = 混合帖子，需预览后按媒体拆分（见 MixedPostSplitter）。 */
enum class EngineKind {
    YTDLP,
    GALLERYDL,
    BOTH,
    /** 无可用引擎：未知站 / 短链未解析 / 非媒体链接。 */
    NONE,
}

object SiteCatalog {

    val YOUTUBE = Site(
        id = "youtube",
        displayName = "YouTube",
        hosts = listOf("youtube.com", "*.youtube.com", "youtu.be", "youtube-nocookie.com"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
    )
    val BILIBILI = Site(
        id = "bilibili",
        displayName = "哔哩哔哩",
        hosts = listOf("bilibili.com", "*.bilibili.com", "b23.tv"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
        note = "b23.tv 为短链，需先解析再路由",
    )
    val TIKTOK = Site(
        id = "tiktok",
        displayName = "TikTok",
        hosts = listOf("tiktok.com", "*.tiktok.com", "vm.tiktok.com"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
        note = "vm.tiktok.com 为短链，需先解析再路由",
    )
    val X = Site(
        id = "x",
        displayName = "X",
        hosts = listOf("x.com", "twitter.com", "*.twitter.com", "t.co"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
        note = "t.co 为短链，需先解析再路由",
    )
    val INSTAGRAM = Site(
        id = "instagram",
        displayName = "Instagram",
        hosts = listOf("instagram.com", "*.instagram.com"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
    )
    val PIXIV = Site(
        id = "pixiv",
        displayName = "Pixiv",
        hosts = listOf("pixiv.net", "*.pixiv.net"),
        defaultKind = MediaKind.GALLERY,
        // alpha.15 起单作品走原生图集（GallerySitePolicy），批量仍延期；
        // EngineKind 无原生图片枚举，路由层仍报 GALLERYDL 占位，
        // 实际放行/延期判定以 M1GallerySupport.check 为准。
        defaultEngine = EngineKind.GALLERYDL,
        note = "单作品原生图集支持，作者页/标签等批量延期",
    )
    val DANBOORU = Site(
        id = "danbooru",
        displayName = "Danbooru",
        hosts = listOf("danbooru.donmai.us"),
        defaultKind = MediaKind.GALLERY,
        defaultEngine = EngineKind.GALLERYDL,
        note = "单帖原生图集支持，标签/pool 等批量延期",
    )
    val REDDIT = Site(
        id = "reddit",
        displayName = "Reddit",
        hosts = listOf("reddit.com", "*.reddit.com", "i.redd.it", "v.redd.it"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
    )
    val VIMEO = Site(
        id = "vimeo",
        displayName = "Vimeo",
        hosts = listOf("vimeo.com", "*.vimeo.com"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
    )
    val SOUNDCLOUD = Site(
        id = "soundcloud",
        displayName = "SoundCloud",
        hosts = listOf("soundcloud.com", "*.soundcloud.com"),
        defaultKind = MediaKind.AUDIO,
        defaultEngine = EngineKind.YTDLP,
    )
    val NICOVIDEO = Site(
        id = "nicovideo",
        displayName = "niconico",
        hosts = listOf("nicovideo.jp", "*.nicovideo.jp"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
    )
    val TWITCH = Site(
        id = "twitch",
        displayName = "Twitch",
        hosts = listOf("twitch.tv", "*.twitch.tv", "clips.twitch.tv"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
    )
    val DAILYMOTION = Site(
        id = "dailymotion",
        displayName = "Dailymotion",
        hosts = listOf("dailymotion.com", "*.dailymotion.com", "dai.ly"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
        note = "dai.ly 为短链，需先解析再路由",
    )
    val FACEBOOK = Site(
        id = "facebook",
        displayName = "Facebook",
        hosts = listOf("facebook.com", "*.facebook.com", "fb.watch"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
    )
    val WEIBO = Site(
        id = "weibo",
        displayName = "微博",
        hosts = listOf("weibo.com", "*.weibo.com", "weibo.cn"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
    )
    val XIAOHONGSHU = Site(
        id = "xiaohongshu",
        displayName = "小红书",
        hosts = listOf("xiaohongshu.com", "*.xiaohongshu.com", "xhslink.com"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
        note = "xhslink.com 为短链，需先解析再路由",
    )
    val DOUYIN = Site(
        id = "douyin",
        displayName = "抖音",
        hosts = listOf("douyin.com", "*.douyin.com", "v.douyin.com"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
        note = "v.douyin.com 为短链，需先解析再路由",
    )
    val KUAISHOU = Site(
        id = "kuaishou",
        displayName = "快手",
        hosts = listOf("kuaishou.com", "*.kuaishou.com", "v.kuaishou.com"),
        defaultKind = MediaKind.VIDEO,
        defaultEngine = EngineKind.YTDLP,
    )
    val DEVIANTART = Site(
        id = "deviantart",
        displayName = "DeviantArt",
        hosts = listOf("deviantart.com", "*.deviantart.com"),
        defaultKind = MediaKind.GALLERY,
        defaultEngine = EngineKind.GALLERYDL,
    )
    val ARTSTATION = Site(
        id = "artstation",
        displayName = "ArtStation",
        hosts = listOf("artstation.com", "*.artstation.com"),
        defaultKind = MediaKind.GALLERY,
        defaultEngine = EngineKind.GALLERYDL,
    )
    val PINTEREST = Site(
        id = "pinterest",
        displayName = "Pinterest",
        hosts = listOf("pinterest.com", "*.pinterest.com", "pin.it"),
        defaultKind = MediaKind.GALLERY,
        defaultEngine = EngineKind.GALLERYDL,
        note = "pin.it 为短链，需先解析再路由",
    )
    val TUMBLR = Site(
        id = "tumblr",
        displayName = "Tumblr",
        hosts = listOf("tumblr.com", "*.tumblr.com"),
        defaultKind = MediaKind.MIXED_POST,
        defaultEngine = EngineKind.BOTH,
    )

    /** 所有站点，按收录顺序。新增站点：在此加一条记录，并在 LinkRouter 里补路径规则（如需）。 */
    val ALL: List<Site> = listOf(
        YOUTUBE, BILIBILI, TIKTOK, X, INSTAGRAM, PIXIV, DANBOORU, REDDIT, VIMEO,
        SOUNDCLOUD, NICOVIDEO, TWITCH, DAILYMOTION, FACEBOOK, WEIBO,
        XIAOHONGSHU, DOUYIN, KUAISHOU, DEVIANTART, ARTSTATION, PINTEREST, TUMBLR,
    )

    /** 按站点 id 找站点；未知 id 返回 null。 */
    fun findById(id: String): Site? = ALL.firstOrNull { it.id == id }

    /**
     * 档案 siteKey → WebView 登录页 URL。
     * 已知站点 id 用目录里的首个非通配域名；归一化域名直接拼 https；
     * 其他值原样拼 https（打不开时用户可在对话框里改 URL）。
     */
    fun loginUrlForSiteKey(siteKey: String): String {
        // Pixiv 定向 www：ajax 在 www.pixiv.net，登录档案的 Cookie
        // domain 须能匹配该 host（裸域 pixiv.net 的精确域 Cookie
        // 发不到 www 子域，登录墙会误判未登录）。
        if (siteKey == "pixiv") return "https://www.pixiv.net"
        val host = findById(siteKey)?.hosts?.firstOrNull { !it.startsWith("*.") } ?: siteKey
        return if (host.startsWith("http://") || host.startsWith("https://")) host
        else "https://$host"
    }

    /** 按域名找站点：精确匹配优先，其次 "*.xxx" 通配。找不到返回 null。 */
    fun findByHost(rawHost: String): Site? {
        val host = rawHost.lowercase().removePrefix("www.")
        // 精确匹配
        ALL.firstOrNull { site -> site.hosts.any { it.equals(host, ignoreCase = true) } }
            ?.let { return it }
        // 通配匹配："*.youtube.com" 匹配 "music.youtube.com" 等任意级子域名
        return ALL.firstOrNull { site ->
            site.hosts.any { pattern ->
                pattern.startsWith("*.") && host.endsWith(pattern.removePrefix("*"))
            }
        }
    }

    /** 已知短链域名：路由前必须先跟随跳转拿到真实链接，否则只能报 UNSUPPORTED。 */
    val SHORT_LINK_HOSTS: Set<String> = setOf(
        "b23.tv", "vm.tiktok.com", "t.co", "dai.ly", "xhslink.com",
        "v.douyin.com", "pin.it", "bit.ly", "tinyurl.com",
    )
}
