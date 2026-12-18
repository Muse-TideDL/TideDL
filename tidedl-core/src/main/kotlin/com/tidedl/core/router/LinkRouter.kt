package com.tidedl.core.router

/**
 * 链接路由层（计划书第 3 章“智能路由”）。
 *
 * 输入：用户粘贴 / 分享进来的任意链接。
 * 输出：[RouteResult]——媒体分类 + 建议引擎 + 置信度 + 失败原因。
 *
 * 本文件是纯 Kotlin（只用标准库），不依赖 Android / java.net，
 * 因此可在 JVM 单元测试里直接跑。URL 解析是手写的最小解析器
 * （scheme / host / path / query），不做 DNS、不发网络请求。
 *
 * 分类定义：
 * - VIDEO：单个视频（可附带音频轨、字幕）→ yt-dlp。
 * - AUDIO：单个音频 / 播客 / 音乐 → yt-dlp（-x 提取音频）。
 * - GALLERY：单图或图集（原图优先）→ gallery-dl。
 * - MIXED_POST：一条帖子可能同时含图片与视频（X / Instagram / 微博 /
 *   小红书等），需先预览再按媒体拆分到双引擎（见 MixedPostSplitter）。
 * - PLAYLIST：播放列表 / 频道 / 作者主页 / 标签页等“多条目集合”。
 * - UNSUPPORTED：无法确认的链接。注意：这不等于“下不了”——yt-dlp
 *   支持 1000+ 站点，未知站仍可由调用方用 yt-dlp 做一次通用 probe
 *   兜底（[RouteResult.fallbackNote]），只是路由层不为其背书。
 */
enum class MediaKind {
    VIDEO,
    AUDIO,
    GALLERY,
    MIXED_POST,
    PLAYLIST,
    UNSUPPORTED,
}

/** 路由置信度：HIGH = 域名+路径双命中；MEDIUM = 仅域名命中；LOW = 兜底/猜测。 */
enum class Confidence { HIGH, MEDIUM, LOW }

/** 最小 URL 结构。query 是“去重后的首值”映射（同名参数只取第一个）。 */
data class ParsedUrl(
    val scheme: String,
    val host: String,
    /** 以 "/" 开头、不含 query/fragment 的路径；根路径为 "/"。 */
    val path: String,
    val query: Map<String, String>,
) {
    /** 路径按 "/" 切分的非空段，如 "/shorts/abc" → ["shorts", "abc"]。 */
    val segments: List<String> get() = path.split("/").filter { it.isNotEmpty() }
    fun queryParam(name: String): String? = query[name]
    fun hasQueryParam(name: String): Boolean = query.containsKey(name)
}

data class RouteResult(
    /** 用户输入的原始链接（原样保留，供展示与日志脱敏后使用）。 */
    val inputUrl: String,
    /** 归一化后的链接：补 scheme、小写 host、去 fragment、去追踪参数。 */
    val normalizedUrl: String,
    /** 命中的站点；未知站 / 直链 / 短链时为 null。 */
    val site: Site?,
    val kind: MediaKind,
    val engine: EngineKind,
    val confidence: Confidence,
    /** 给 UI 看的人类可读说明；UNSUPPORTED 时是失败原因。 */
    val reason: String,
    /** true = 短链，需调用方先解析跳转再重新路由。 */
    val needsResolve: Boolean = false,
    /** 尽力提取的帖子/视频 ID（如 BV 号、YouTube videoId），提取不到为 null。 */
    val postId: String? = null,
    /**
     * UNSUPPORTED 时的兜底建议，例如“未知站点，可尝试 yt-dlp 通用解析”。
     * 调用方据此决定是否仍做一次 probe，而不是直接报错。
     */
    val fallbackNote: String? = null,
)

object LinkRouter {

    /** 路由前剥掉的追踪 / 分享参数（保留 v、list、t 等业务参数）。 */
    private val TRACKING_PARAMS = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "fbclid", "gclid", "si", "spm", "scm", "share_source", "share_medium",
        "vd_source", "spm_id_from",
    )

    /** 直链媒体后缀 → 分类。注意 .m3u8 是流媒体播放列表，按 VIDEO 处理。 */
    private val DIRECT_MEDIA_EXT = mapOf(
        "mp4" to MediaKind.VIDEO, "webm" to MediaKind.VIDEO,
        "mov" to MediaKind.VIDEO, "mkv" to MediaKind.VIDEO,
        "m3u8" to MediaKind.VIDEO,
        "mp3" to MediaKind.AUDIO, "m4a" to MediaKind.AUDIO,
        "flac" to MediaKind.AUDIO, "opus" to MediaKind.AUDIO,
        "ogg" to MediaKind.AUDIO, "wav" to MediaKind.AUDIO,
        "jpg" to MediaKind.GALLERY, "jpeg" to MediaKind.GALLERY,
        "png" to MediaKind.GALLERY, "webp" to MediaKind.GALLERY,
        "gif" to MediaKind.GALLERY, "avif" to MediaKind.GALLERY,
        "bmp" to MediaKind.GALLERY,
    )

    fun route(rawInput: String): RouteResult {
        val input = rawInput.trim().trim('<', '>', '"')
        if (input.isEmpty()) {
            return unsupported(input, "", "链接为空，请粘贴一个链接。")
        }
        val parsed = parseUrl(input)
            ?: return unsupported(input, input, "不是有效的 http(s) 链接。")
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            return unsupported(input, input, "只支持 http(s) 链接，暂不支持 ${parsed.scheme} 协议。")
        }
        val normalized = normalize(parsed)

        // 1) 短链：不猜，先报 needsResolve，让调用方解析跳转后再路由一次。
        if (parsed.host.lowercase() in SiteCatalog.SHORT_LINK_HOSTS) {
            return RouteResult(
                inputUrl = input, normalizedUrl = normalized, site = null,
                kind = MediaKind.UNSUPPORTED, engine = EngineKind.NONE,
                confidence = Confidence.LOW, needsResolve = true,
                reason = "这是短链（${parsed.host}），需要先解析跳转到真实链接再识别。",
                fallbackNote = "解析跳转后请用真实链接重新路由。",
            )
        }

        // 2) 直链媒体文件：不看域名，按后缀分类（CDN 直链、i.redd.it 等）。
        directMediaKind(parsed.path)?.let { kind ->
            val engine = if (kind == MediaKind.GALLERY) EngineKind.GALLERYDL else EngineKind.YTDLP
            return RouteResult(
                inputUrl = input, normalizedUrl = normalized,
                site = SiteCatalog.findByHost(parsed.host),
                kind = kind, engine = engine, confidence = Confidence.HIGH,
                reason = "直链媒体文件（.${parsed.path.substringAfterLast('.', "")}），按后缀识别。",
            )
        }

        // 3) 站点路由：域名命中 + 路径细化。
        val site = SiteCatalog.findByHost(parsed.host)
            ?: return unsupported(
                input, normalized,
                "暂未收录该站点（${parsed.host}）。",
                fallbackNote = "未知站点仍可尝试 yt-dlp 通用解析：若解析成功即可下载，失败会给出具体原因。",
            )
        val (kind, engine, postId) = classifyBySite(site, parsed)
        // 置信度：分类与站点默认不同，或成功提取到帖子/视频 ID（命中了具体路径规则）→ HIGH；
        // 否则只是“域名命中、按默认分类走”→ MEDIUM。
        val confidence = if (kind != site.defaultKind || postId != null) Confidence.HIGH else Confidence.MEDIUM
        return RouteResult(
            inputUrl = input, normalizedUrl = normalized, site = site,
            kind = kind, engine = engine, confidence = confidence,
            reason = "${site.displayName}链接，识别为${kindLabel(kind)}。",
            postId = postId,
        )
    }

    // ------------------------------------------------------------------
    // 站点内路径细化：每条规则都对应 LinkRouterTest 里的用例。
    // 新增规则时：先在测试里加用例，再在这里加分支。
    // ------------------------------------------------------------------
    private fun classifyBySite(site: Site, url: ParsedUrl): Triple<MediaKind, EngineKind, String?> {
        val path = url.path
        val seg = url.segments
        return when (site.id) {
            "youtube" -> when {
                // 播放列表：?list= 或 /playlist；频道/作者页也按集合处理。
                url.hasQueryParam("list") || path == "/playlist" ||
                    seg.getOrNull(0) in setOf("channel", "playlist") ||
                    seg.getOrNull(0)?.startsWith("@") == true ->
                    Triple(
                        MediaKind.PLAYLIST, EngineKind.YTDLP,
                        url.queryParam("list")
                            ?: seg.getOrNull(1)?.takeIf { seg.getOrNull(0) in setOf("channel", "playlist") }
                            ?: seg.getOrNull(0)?.takeIf { it.startsWith("@") },
                    )
                // 音乐站单曲 → 音频；普通 watch/shorts/live/embed 都是视频。
                url.host.startsWith("music.") ->
                    Triple(MediaKind.AUDIO, EngineKind.YTDLP, url.queryParam("v"))
                else -> Triple(
                    MediaKind.VIDEO, EngineKind.YTDLP,
                    url.queryParam("v") ?: seg.getOrNull(1)?.takeIf { seg.getOrNull(0) in setOf("shorts", "live", "embed") }
                        ?: seg.getOrNull(0)?.takeIf { url.host == "youtu.be" },
                )
            }
            "bilibili" -> when {
                seg.getOrNull(0) == "audio" ->
                    Triple(MediaKind.AUDIO, EngineKind.YTDLP, seg.getOrNull(1))
                seg.getOrNull(0) == "video" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(1))
                seg.getOrNull(0) == "bangumi" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, url.queryParam("ep_id") ?: url.queryParam("season_id"))
                url.host.startsWith("live.") ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(0))
                // 专栏 / 动态 / 作者空间：文本为主或集合，暂不承诺下载。
                seg.getOrNull(0) in setOf("read", "opus", "dynamic") ->
                    Triple(MediaKind.UNSUPPORTED, EngineKind.NONE, null)
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "tiktok" -> when {
                // @user/video/<id> 或 /t/<id> 为单视频；@user 主页为作者作品集。
                seg.any { it == "video" } || seg.getOrNull(0) == "t" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.lastOrNull())
                seg.getOrNull(0)?.startsWith("@") == true ->
                    Triple(MediaKind.PLAYLIST, EngineKind.YTDLP, seg.getOrNull(0))
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "x" -> when {
                seg.getOrNull(1) == "status" ->
                    Triple(MediaKind.MIXED_POST, EngineKind.BOTH, seg.getOrNull(2))
                // 用户主页 / 媒体时间线按集合处理。
                seg.size == 1 || seg.getOrNull(1) == "media" ->
                    Triple(MediaKind.PLAYLIST, EngineKind.BOTH, seg.getOrNull(0))
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "instagram" -> when {
                seg.getOrNull(0) == "reel" || seg.getOrNull(0) == "reels" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(1))
                seg.getOrNull(0) in setOf("p", "tv", "stories") ->
                    Triple(MediaKind.MIXED_POST, EngineKind.BOTH, seg.getOrNull(1))
                // /<username>/ 主页为作者图集。
                seg.size == 1 ->
                    Triple(MediaKind.GALLERY, EngineKind.GALLERYDL, seg.getOrNull(0))
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "pixiv" -> {
                // 语言前缀 /en/artworks/… 先剥掉；单作品 vs 批量的
                // 精确分类在 GallerySitePolicy，这里只给 kind/postId。
                val pseg = if (seg.size >= 2 && seg[0].lowercase() in
                    setOf("en", "ja", "zh", "zh-tw", "ko")
                ) seg.drop(1) else seg
                when {
                    pseg.getOrNull(0) == "novel" ->
                        Triple(MediaKind.UNSUPPORTED, EngineKind.NONE, null) // 小说为文本，不下载
                    pseg.getOrNull(0) == "artworks" &&
                        pseg.getOrNull(1)?.all { it.isDigit() } == true ->
                        Triple(MediaKind.GALLERY, EngineKind.GALLERYDL, pseg.getOrNull(1))
                    // 旧式单作品：member_illust.php?illust_id=123
                    pseg.getOrNull(0) == "member_illust.php" &&
                        url.queryParam("illust_id")?.all { it.isDigit() } == true ->
                        Triple(MediaKind.GALLERY, EngineKind.GALLERYDL, url.queryParam("illust_id"))
                    // 作者页/标签/收藏/排行等批量集合（alpha.15 仍延期，
                    // M1GallerySupport.check 给提示，postId 不冒充帖子 ID）。
                    pseg.getOrNull(0) in setOf(
                        "users", "tags", "bookmark.php", "member.php",
                        "ranking.php", "search.php", "discovery", "following",
                    ) -> Triple(MediaKind.PLAYLIST, EngineKind.GALLERYDL, null)
                    else -> Triple(site.defaultKind, site.defaultEngine, null)
                }
            }
            "danbooru" -> when {
                // 单帖：/posts/{id}（可带 query）或用户粘贴的 /posts/{id}.json。
                seg.getOrNull(0) == "posts" && seg.size == 2 &&
                    seg[1].removeSuffix(".json").all { it.isDigit() } ->
                    Triple(
                        MediaKind.GALLERY, EngineKind.GALLERYDL,
                        seg[1].removeSuffix(".json"),
                    )
                // 标签列表/pool/作者/收藏等批量集合（alpha.15 仍延期）。
                seg.getOrNull(0) in setOf(
                    "posts", "posts.json", "pools", "tags", "artists",
                    "users", "favorites", "post_versions",
                ) -> Triple(MediaKind.PLAYLIST, EngineKind.GALLERYDL, null)
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "reddit" -> when {
                url.host == "i.redd.it" ->
                    Triple(MediaKind.GALLERY, EngineKind.GALLERYDL, seg.getOrNull(0))
                url.host == "v.redd.it" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(0))
                seg.contains("comments") ->
                    Triple(MediaKind.MIXED_POST, EngineKind.BOTH, seg.getOrNull(3))
                seg.getOrNull(0) == "r" || seg.getOrNull(0) == "user" ->
                    Triple(MediaKind.PLAYLIST, EngineKind.BOTH, seg.getOrNull(1))
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "vimeo" -> when {
                seg.getOrNull(0) in setOf("channels", "album", "ondemand") ->
                    Triple(MediaKind.PLAYLIST, EngineKind.YTDLP, seg.getOrNull(1))
                else -> Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(0))
            }
            "facebook" -> when {
                seg.getOrNull(0) in setOf("watch", "reel") ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, url.queryParam("v") ?: seg.getOrNull(1))
                url.host == "fb.watch" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(0))
                seg.contains("posts") ->
                    Triple(MediaKind.MIXED_POST, EngineKind.BOTH, seg.lastOrNull())
                seg.getOrNull(0) == "photo.php" ->
                    Triple(MediaKind.MIXED_POST, EngineKind.BOTH, url.queryParam("fbid"))
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "weibo", "xiaohongshu", "tumblr" -> when {
                // 微博详情 / 小红书笔记 / Tumblr 帖子：图文视频混合。
                seg.size >= 2 ->
                    Triple(MediaKind.MIXED_POST, EngineKind.BOTH, seg.lastOrNull())
                else -> Triple(MediaKind.PLAYLIST, EngineKind.BOTH, seg.getOrNull(0))
            }
            "douyin", "kuaishou" -> when {
                seg.getOrNull(0) == "video" ->
                    Triple(MediaKind.VIDEO, EngineKind.YTDLP, seg.getOrNull(1))
                else -> Triple(site.defaultKind, site.defaultEngine, null)
            }
            "soundcloud" -> Triple(MediaKind.AUDIO, EngineKind.YTDLP, null)
            "pinterest" -> Triple(MediaKind.GALLERY, EngineKind.GALLERYDL, seg.lastOrNull())
            "deviantart", "artstation" ->
                Triple(MediaKind.GALLERY, EngineKind.GALLERYDL, seg.lastOrNull())
            else -> Triple(site.defaultKind, site.defaultEngine, null)
        }
    }

    // ------------------------------------------------------------------
    // 最小 URL 解析与归一化（纯 Kotlin，不用 java.net.URL）。
    // ------------------------------------------------------------------
    fun parseUrl(rawInput: String): ParsedUrl? {
        val input = rawInput.trim()
        if (input.isEmpty() || input.contains(' ') || input.contains('\n')) return null
        val withScheme = if ("://" in input) input else "https://$input"
        val schemeEnd = withScheme.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = withScheme.substring(0, schemeEnd).lowercase()
        var rest = withScheme.substring(schemeEnd + 3)
        // 去 fragment
        rest = rest.substringBefore('#')
        // 拆 query
        val queryPart = rest.substringAfter('?', "")
        rest = rest.substringBefore('?')
        // host[:port] + path
        val slash = rest.indexOf('/')
        val authority = if (slash < 0) rest else rest.substring(0, slash)
        val path = if (slash < 0) "/" else rest.substring(slash).ifEmpty { "/" }
        val host = authority.substringAfter('@') // 去掉可能存在的 userinfo
            .substringBefore(':').lowercase()
        if (host.isEmpty() || '.' !in host) return null
        val query = linkedMapOf<String, String>()
        if (queryPart.isNotEmpty()) {
            for (pair in queryPart.split('&')) {
                if (pair.isEmpty()) continue
                val key = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                if (key.isNotEmpty() && key !in query) query[key] = value
            }
        }
        return ParsedUrl(scheme = scheme, host = host, path = path, query = query)
    }

    private fun normalize(parsed: ParsedUrl): String {
        val keptQuery = parsed.query.filterKeys { it !in TRACKING_PARAMS }
        val queryString = keptQuery.entries.joinToString("&") { (k, v) ->
            if (v.isEmpty()) k else "$k=$v"
        }
        val sb = StringBuilder()
        sb.append(parsed.scheme).append("://").append(parsed.host).append(parsed.path)
        if (queryString.isNotEmpty()) sb.append('?').append(queryString)
        return sb.toString()
    }

    private fun directMediaKind(path: String): MediaKind? {
        val ext = path.substringAfterLast('.', "").lowercase().substringBefore('?')
        if (ext.isEmpty() || '.' !in path.substringAfterLast('/')) return null
        return DIRECT_MEDIA_EXT[ext]
    }

    private fun unsupported(
        input: String,
        normalized: String,
        reason: String,
        fallbackNote: String? = null,
    ): RouteResult = RouteResult(
        inputUrl = input, normalizedUrl = normalized, site = null,
        kind = MediaKind.UNSUPPORTED, engine = EngineKind.NONE,
        confidence = Confidence.LOW, reason = reason, fallbackNote = fallbackNote,
    )

    fun kindLabel(kind: MediaKind): String = when (kind) {
        MediaKind.VIDEO -> "视频"
        MediaKind.AUDIO -> "音频"
        MediaKind.GALLERY -> "图集"
        MediaKind.MIXED_POST -> "混合帖子（图文/视频）"
        MediaKind.PLAYLIST -> "播放列表/合集"
        MediaKind.UNSUPPORTED -> "暂不支持"
    }
}
