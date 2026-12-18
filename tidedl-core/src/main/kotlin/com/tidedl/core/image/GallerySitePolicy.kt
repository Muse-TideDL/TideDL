package com.tidedl.core.image

import com.tidedl.core.engine.ErrorCode
import com.tidedl.core.naming.FilenameBudget
import com.tidedl.core.naming.NamingTemplate
import com.tidedl.core.router.LinkRouter

/**
 * M2-lite 原生图集策略（alpha.15）：Pixiv 单作品 + Danbooru 单帖，
 * 不引入 gallery-dl。纯逻辑层，不发网络请求：
 *
 * - [classify] 识别链接：单作品/单帖放行，作者页/标签/收藏/pool 等
 *   批量链接判为延期（[GalleryLink.DeferredBatch]），与单作品严格区分；
 * - app 层按 [pixivIllustApiUrl] / [pixivPagesApiUrl] /
 *   [danbooruPostApiUrl] 发请求（带 Cookie 与否由 app 按站点档案决定），
 *   把响应文本交回 [parsePixivIllust] → [parsePixivPages] 或
 *   [parseDanbooruPost] 解析；HTTP 状态码非 2xx 时先过
 *   [classifyHttpStatus]；
 * - 图片下载/预览请求头走 [headersForImageUrl]（pximg 域必须带
 *   Referer，否则 403）；文件名走 [buildFileName]（字节预算）；
 *   重复检查身份走 [identityForUrl]（siteId + postId）。
 *
 * 接口形态假设（构造 fixture 按此写，见 GallerySitePolicyTest）：
 * - Pixiv 网页 ajax：`GET /ajax/illust/{id}` 返回
 *   `{error:Boolean, message:String, body:{illustId, illustTitle,
 *   userId, userName, pageCount, illustType(0插画/1漫画/2ugoira),
 *   width, height, xRestrict, urls:{mini,thumb,small,regular,original}}}`；
 *   `GET /ajax/illust/{id}/pages` 返回 `{error, message, body:[
 *   {urls:{thumb_mini,small,regular,original}, width, height}]}`。
 *   出错时 `error:true` 且 `body` 常为空数组，原因只在 `message`
 *   （语言随账号/请求语言，可能是日/英/中文），故错误分类按多语种
 *   关键词启发式匹配，匹配不到如实报接口异常并保留原文 detail。
 * - Danbooru：`GET /posts/{id}.json` 返回帖子对象本身
 *   （id/file_url/large_file_url/preview_file_url/file_ext/
 *   image_width/image_height/file_size/is_deleted/is_banned/
 *   is_pending/has_children/tag_string_artist/uploader_id…）；
 *   无权限/被封禁帖子的 `file_url` 为空或缺失；出错时可能返回
 *   `{success:false, error:…, message:…}`。
 *
 * 诚实边界：ugoira、Danbooru 视频/zip 动图明确报不支持，不拿
 * 封面帧冒充原图；原图字段缺失时不拿 regular/large 冒充原图。
 */

/** M2-lite 支持的图站。siteId 与 SiteCatalog 的 Site.id 一致。 */
enum class GallerySite(val siteId: String, val displayName: String) {
    PIXIV("pixiv", "Pixiv"),
    DANBOORU("danbooru", "Danbooru"),
}

/** 重复检查身份：同一作品换分享参数/旧式链接/语言前缀也能认出。 */
data class GalleryPostIdentity(val siteId: String, val postId: String) {
    /** 去重键，如 "pixiv/12345678"。 */
    val dedupKey: String get() = "$siteId/$postId"
}

/** 一条链接在图集策略下的分类。 */
sealed interface GalleryLink {

    /** 单作品/单帖：放行原生图集流程。 */
    data class SingleWork(
        val site: GallerySite,
        val postId: String,
        /** 规范链接（去 query/语言前缀/旧式形态），供展示与去重。 */
        val canonicalUrl: String,
    ) : GalleryLink {
        val identity: GalleryPostIdentity get() = GalleryPostIdentity(site.siteId, postId)
    }

    /** 作者页/标签/收藏/pool 等批量链接：延期，不建任务，只提示。 */
    data class DeferredBatch(
        val site: GallerySite,
        /** 人话提示（app 可按站点覆盖文案）。 */
        val message: String,
    ) : GalleryLink

    /** 是该站链接但形态不支持（如 Pixiv 小说、作品 ID 非数字）。 */
    data class Unsupported(
        val site: GallerySite,
        val message: String,
    ) : GalleryLink

    /** 不是 Pixiv/Danbooru 链接，本策略不管。 */
    data object NotGallerySite : GalleryLink
}

/** 图集解析/请求失败分类。app 按 kind 映射字符串资源与下一步按钮。 */
enum class GalleryErrorKind {
    /** 登录墙/无权限：Pixiv error 含登录形态、Danbooru file_url 空等。 */
    LOGIN_REQUIRED,

    /** 不存在或已删除。 */
    NOT_FOUND_OR_DELETED,

    /** Pixiv ugoira 动图，暂不支持。 */
    UGOIRA_UNSUPPORTED,

    /** Danbooru 视频/zip 动图等非图片文件，暂不支持按图片下载。 */
    UNSUPPORTED_MEDIA,

    /** JSON 形态与预期不符，疑似站点接口变更。 */
    API_CHANGED,

    /** 网络失败（由 app 传 HTTP 状态码分类，或无状态码的连接失败）。 */
    NETWORK,
}

/**
 * 图集失败。字段口径与 [NativeImageExtractor.ExtractionFailure] 一致
 * （code + 人话 message），另加 kind 供 app 精确映射、detail 保留
 * 站点原文（截断后）供排查，UI 默认只展示 message。
 */
data class GalleryFailure(
    val kind: GalleryErrorKind,
    val code: ErrorCode,
    val message: String,
    /** 站点返回的原始 message（截断 200 字），无则 null；不含 Cookie。 */
    val detail: String? = null,
    /** 是否值得重试（网络类为 true；登录类登录后可重试也为 true）。 */
    val recoverable: Boolean = false,
    /** 下一步建议，如“登录后重试”。 */
    val suggestedAction: String? = null,
)

/** 解析成功的一件作品/一帖：标题、作者与原图清单。 */
data class GalleryWork(
    val site: GallerySite,
    val postId: String,
    val title: String,
    val author: String,
    val authorId: String? = null,
    /** 原图清单（url=original、previewUrl=预览图、isOriginal=true）。 */
    val images: List<ImageItem>,
    /** 作品实际页数（已知时）；未知时等于已解析张数。 */
    val totalCount: Int = images.size,
    val warnings: List<String> = emptyList(),
) {
    val siteId: String get() = site.siteId
    val identity: GalleryPostIdentity get() = GalleryPostIdentity(site.siteId, postId)
    val extractedCount: Int get() = images.size
    val isIncomplete: Boolean get() = totalCount > images.size
}

/** 图集解析结果：成功给 [GalleryWork]，失败给 [GalleryFailure]，不抛异常。 */
sealed interface GalleryParseResult {
    data class Success(val work: GalleryWork) : GalleryParseResult
    data class Failure(val failure: GalleryFailure) : GalleryParseResult
}

/**
 * Pixiv illust 接口的元数据（第一阶段解析结果）。
 * app 流程：先 [GallerySitePolicy.parsePixivIllust]，失败（登录墙/
 * 已删/ugoira）直接提示、不再请求 pages；成功后再请求 pages 并调
 * [GallerySitePolicy.parsePixivPages]。单页作品在 pages 请求失败时
 * 可用 [GallerySitePolicy.pixivWorkFromIllustOnly] 以 illust 的
 * urls.original 兜底。
 */
data class PixivIllustMeta(
    val postId: String,
    val title: String,
    val author: String,
    val authorId: String?,
    val pageCount: Int,
    /** 0=插画，1=漫画（2=ugoira 已在解析阶段判失败，不会到这里）。 */
    val illustType: Int,
    val width: Int?,
    val height: Int?,
    /** xRestrict：0=全年龄，1=R-18，2=R-18G；未知为 null。仅记录，不拦截。 */
    val xRestrict: Int?,
    /** illust.urls.original（多页时为第一页原图）；缺失为 null。 */
    val originalUrl: String?,
    /** illust.urls.regular/small（预览用）；缺失为 null。 */
    val previewUrl: String?,
)

/** [GallerySitePolicy.parsePixivIllust] 的结果。 */
sealed interface PixivIllustResult {
    data class Success(val meta: PixivIllustMeta) : PixivIllustResult
    data class Failure(val failure: GalleryFailure) : PixivIllustResult
}

object GallerySitePolicy {

    /** pximg 图片域要求的 Referer。 */
    const val PIXIV_REFERER: String = "https://www.pixiv.net/"

    /** 批量链接的延期提示（单作品已支持，批量仍延期）。 */
    const val BATCH_DEFERRED_MESSAGE: String =
        "作者页、标签、收藏等批量图集暂不支持，请粘贴单个作品/帖子链接。"

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp")
    private val VIDEO_EXTS = setOf("mp4", "webm", "mov", "mkv", "swf")

    /** Pixiv 语言前缀段（/en/artworks/… 等）。 */
    private val PIXIV_LOCALES = setOf("en", "ja", "zh", "zh-tw", "ko")

    // ------------------------------------------------------------------
    // URL 识别
    // ------------------------------------------------------------------

    /**
     * 识别一条链接。只认 Pixiv / Danbooru 域名；其余返回
     * [GalleryLink.NotGallerySite]（含无法解析的输入）。
     */
    fun classify(url: String): GalleryLink {
        val parsed = LinkRouter.parseUrl(url) ?: return GalleryLink.NotGallerySite
        val host = parsed.host
        return when {
            host == "pixiv.net" || host.endsWith(".pixiv.net") -> classifyPixiv(parsed)
            host == "danbooru.donmai.us" -> classifyDanbooru(parsed)
            else -> GalleryLink.NotGallerySite
        }
    }

    private fun classifyPixiv(parsed: com.tidedl.core.router.ParsedUrl): GalleryLink {
        var seg = parsed.segments
        // 语言前缀：/en/artworks/123、/zh-tw/users/123 …
        if (seg.size >= 2 && seg[0].lowercase() in PIXIV_LOCALES) {
            seg = seg.drop(1)
        }
        return when (seg.getOrNull(0)) {
            "artworks" -> {
                val id = seg.getOrNull(1)?.let { normalizePostId(it) }
                if (id != null && seg.size == 2) {
                    GalleryLink.SingleWork(GallerySite.PIXIV, id, canonicalUrl(GallerySite.PIXIV, id)!!)
                } else {
                    GalleryLink.Unsupported(GallerySite.PIXIV, "无法识别的 Pixiv 作品链接，请粘贴完整的作品页链接。")
                }
            }
            // 旧式：member_illust.php?mode=medium&illust_id=123
            "member_illust.php" -> {
                val id = parsed.queryParam("illust_id")?.let { normalizePostId(it) }
                if (id != null) {
                    GalleryLink.SingleWork(GallerySite.PIXIV, id, canonicalUrl(GallerySite.PIXIV, id)!!)
                } else {
                    GalleryLink.Unsupported(GallerySite.PIXIV, "无法识别的 Pixiv 作品链接，请粘贴完整的作品页链接。")
                }
            }
            "novel" -> GalleryLink.Unsupported(
                GallerySite.PIXIV,
                "Pixiv 小说为文本内容，暂不支持下载。",
            )
            // users/tags/bookmark.php/member.php/ranking.php/search.php/
            // discovery/following/mypage 及站内其余页面：一律按批量延期，
            // 不猜测为单作品。
            else -> GalleryLink.DeferredBatch(GallerySite.PIXIV, BATCH_DEFERRED_MESSAGE)
        }
    }

    private fun classifyDanbooru(parsed: com.tidedl.core.router.ParsedUrl): GalleryLink {
        val seg = parsed.segments
        if (seg.getOrNull(0) == "posts" && seg.size == 2) {
            // /posts/{id}（可带 ?q=… 等 query）；也认用户粘贴的 /posts/{id}.json。
            val rawId = seg[1].removeSuffix(".json")
            val id = normalizePostId(rawId)
            return if (id != null) {
                GalleryLink.SingleWork(GallerySite.DANBOORU, id, canonicalUrl(GallerySite.DANBOORU, id)!!)
            } else {
                GalleryLink.Unsupported(GallerySite.DANBOORU, "无法识别的 Danbooru 帖子链接，请粘贴完整的帖子页链接。")
            }
        }
        // /posts（标签列表）、/pools/{id}、/tags、/artists、/users/{id}、
        // /favorites 等：一律按批量延期。
        return GalleryLink.DeferredBatch(GallerySite.DANBOORU, BATCH_DEFERRED_MESSAGE)
    }

    /** 作品/帖子 ID 归一化：纯数字、去前导零；非法或为 0 返回 null。 */
    fun normalizePostId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.all { it.isDigit() }) return null
        val normalized = trimmed.trimStart('0')
        return normalized.ifEmpty { null }
    }

    /** 规范链接；postId 非法返回 null。 */
    fun canonicalUrl(site: GallerySite, postId: String): String? {
        val id = normalizePostId(postId) ?: return null
        return when (site) {
            GallerySite.PIXIV -> "https://www.pixiv.net/artworks/$id"
            GallerySite.DANBOORU -> "https://danbooru.donmai.us/posts/$id"
        }
    }

    /**
     * 重复检查身份提取：仅单作品/单帖返回身份，批量/不支持/非图站
     * 链接返回 null（作者页 ID 不能当帖子身份，否则误拦）。
     * 供 DownloadGuards 的 siteId+postId 判定填充候选身份。
     */
    fun identityForUrl(url: String): GalleryPostIdentity? =
        (classify(url) as? GalleryLink.SingleWork)?.identity

    // ------------------------------------------------------------------
    // API URL 构建（postId 非法返回 null，app 不要拿 null 去发请求）
    // ------------------------------------------------------------------

    /** Pixiv 作品元数据接口：/ajax/illust/{id}。 */
    fun pixivIllustApiUrl(postId: String): String? =
        normalizePostId(postId)?.let { "https://www.pixiv.net/ajax/illust/$it" }

    /** Pixiv 分页原图接口：/ajax/illust/{id}/pages。 */
    fun pixivPagesApiUrl(postId: String): String? =
        normalizePostId(postId)?.let { "https://www.pixiv.net/ajax/illust/$it/pages" }

    /** Danbooru 单帖接口：/posts/{id}.json。 */
    fun danbooruPostApiUrl(postId: String): String? =
        normalizePostId(postId)?.let { "https://danbooru.donmai.us/posts/$it.json" }

    // ------------------------------------------------------------------
    // Pixiv 解析
    // ------------------------------------------------------------------

    /**
     * 解析 /ajax/illust/{id} 响应。
     * @param expectedPostId 链接里提取的作品 ID；与响应 illustId
     *   不一致时判接口异常（防串帖）。不传则以响应 illustId 为准。
     */
    fun parsePixivIllust(jsonText: String, expectedPostId: String? = null): PixivIllustResult {
        val root = JsonParser.parse(jsonText) as? JsonValue.Obj
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        pixivErrorFailure(root)?.let { return PixivIllustResult.Failure(it) }
        val body = root.getObj("body")
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))

        val bodyId = body.stringOrLong("illustId")?.let { normalizePostId(it) }
        val expected = expectedPostId?.let { normalizePostId(it) }
        if (expected != null && bodyId != null && expected != bodyId) {
            return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        }
        val postId = expected ?: bodyId
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))

        val illustType = body.getLong("illustType")?.toInt()
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        if (illustType == 2) {
            return PixivIllustResult.Failure(
                GalleryFailure(
                    kind = GalleryErrorKind.UGOIRA_UNSUPPORTED,
                    code = ErrorCode.UNSUPPORTED_URL,
                    message = "该作品是 Pixiv 动图（ugoira），暂不支持下载。",
                ),
            )
        }
        if (illustType != 0 && illustType != 1) {
            return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        }
        val pageCount = body.getLong("pageCount")?.toInt()
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        if (pageCount <= 0) {
            return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        }
        // 标题/作者字段必须存在（值可为空串，如无标题作品）；缺字段按接口变更处理。
        val rawTitle = body.getString("illustTitle")
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        val rawAuthor = body.getString("userName")
            ?: return PixivIllustResult.Failure(apiChanged(GallerySite.PIXIV))
        val urls = body.getObj("urls")
        return PixivIllustResult.Success(
            PixivIllustMeta(
                postId = postId,
                title = rawTitle.trim().ifEmpty { "无标题作品" },
                author = rawAuthor.trim().ifEmpty { "未知作者" },
                authorId = body.stringOrLong("userId")?.takeIf { it.isNotBlank() },
                pageCount = pageCount,
                illustType = illustType,
                width = body.getLong("width")?.toInt()?.takeIf { it > 0 },
                height = body.getLong("height")?.toInt()?.takeIf { it > 0 },
                xRestrict = body.getLong("xRestrict")?.toInt(),
                originalUrl = urls?.getString("original")?.takeIf { it.isNotBlank() },
                previewUrl = urls?.firstNonBlank("regular", "small", "thumb"),
            ),
        )
    }

    /** 解析 /ajax/illust/{id}/pages 响应，与 [meta] 合成统一作品结构。 */
    fun parsePixivPages(jsonText: String, meta: PixivIllustMeta): GalleryParseResult {
        val root = JsonParser.parse(jsonText) as? JsonValue.Obj
            ?: return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
        pixivErrorFailure(root)?.let { return GalleryParseResult.Failure(it) }
        val pages = root.getArray("body")
            ?: return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
        if (pages.isEmpty()) {
            return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
        }
        val images = mutableListOf<ImageItem>()
        for ((index, page) in pages.withIndex()) {
            val pageObj = page as? JsonValue.Obj
                ?: return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
            val urls = pageObj.getObj("urls")
                ?: return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
            val original = urls.getString("original")?.takeIf { it.isNotBlank() }
                ?: return GalleryParseResult.Failure(
                    // 有 regular/small 却没有 original：多为未登录/无权限的降级响应；
                    // 不拿缩略图冒充原图，如实报登录墙。两者皆无则按接口变更。
                    if (urls.firstNonBlank("regular", "small", "thumb_mini") != null) {
                        loginRequired(GallerySite.PIXIV)
                    } else {
                        apiChanged(GallerySite.PIXIV)
                    },
                )
            val ext = normalizedExt(NativeImageExtractor.extensionFromUrl(original))
            if (ext == null || ext !in IMAGE_EXTS) {
                return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
            }
            images += ImageItem(
                index = index,
                url = original,
                width = pageObj.getLong("width")?.toInt()?.takeIf { it > 0 },
                height = pageObj.getLong("height")?.toInt()?.takeIf { it > 0 },
                ext = ext,
                isOriginal = true,
                siteId = GallerySite.PIXIV.siteId,
                previewUrl = urls.firstNonBlank("regular", "small", "thumb_mini"),
            )
        }
        val warnings = if (images.size != meta.pageCount) {
            listOf("该作品共 ${meta.pageCount} 页，仅解析到 ${images.size} 页，请以实际下载为准。")
        } else {
            emptyList()
        }
        return GalleryParseResult.Success(
            GalleryWork(
                site = GallerySite.PIXIV,
                postId = meta.postId,
                title = meta.title,
                author = meta.author,
                authorId = meta.authorId,
                images = images,
                totalCount = meta.pageCount,
                warnings = warnings,
            ),
        )
    }

    /**
     * 便捷组合：illust + pages 两份响应一次解析。
     * app 若想在 ugoira/登录墙时省掉 pages 请求，用两阶段 API。
     */
    fun parsePixivWork(
        illustJsonText: String,
        pagesJsonText: String,
        expectedPostId: String? = null,
    ): GalleryParseResult = when (val illust = parsePixivIllust(illustJsonText, expectedPostId)) {
        is PixivIllustResult.Failure -> GalleryParseResult.Failure(illust.failure)
        is PixivIllustResult.Success -> parsePixivPages(pagesJsonText, illust.meta)
    }

    /**
     * 仅凭 illust 元数据合成单页作品（pages 请求失败时的兜底）。
     * 多页作品或 illust 未给 original 时返回失败，不猜分页 URL。
     */
    fun pixivWorkFromIllustOnly(meta: PixivIllustMeta): GalleryParseResult {
        if (meta.pageCount != 1) {
            return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
        }
        val original = meta.originalUrl
            ?: return GalleryParseResult.Failure(loginRequired(GallerySite.PIXIV))
        val ext = normalizedExt(NativeImageExtractor.extensionFromUrl(original))
        if (ext == null || ext !in IMAGE_EXTS) {
            return GalleryParseResult.Failure(apiChanged(GallerySite.PIXIV))
        }
        return GalleryParseResult.Success(
            GalleryWork(
                site = GallerySite.PIXIV,
                postId = meta.postId,
                title = meta.title,
                author = meta.author,
                authorId = meta.authorId,
                images = listOf(
                    ImageItem(
                        index = 0,
                        url = original,
                        width = meta.width,
                        height = meta.height,
                        ext = ext,
                        isOriginal = true,
                        siteId = GallerySite.PIXIV.siteId,
                        previewUrl = meta.previewUrl,
                    ),
                ),
                totalCount = 1,
            ),
        )
    }

    /** Pixiv 响应 error:true 时的失败分类；error 非 true 返回 null。 */
    private fun pixivErrorFailure(root: JsonValue.Obj): GalleryFailure? {
        val error = (root.get("error") as? JsonValue.Bool)?.value ?: return null
        if (!error) return null
        return classifySiteErrorMessage(GallerySite.PIXIV, root.getString("message"))
    }

    // ------------------------------------------------------------------
    // Danbooru 解析
    // ------------------------------------------------------------------

    /**
     * 解析 /posts/{id}.json 响应。
     * @param expectedPostId 链接里提取的帖子 ID；不一致判接口异常。
     */
    fun parseDanbooruPost(jsonText: String, expectedPostId: String? = null): GalleryParseResult {
        val root = JsonParser.parse(jsonText) as? JsonValue.Obj
            ?: return GalleryParseResult.Failure(apiChanged(GallerySite.DANBOORU))
        // Danbooru 出错形态：{success:false, error:…, message:…}
        if ((root.get("success") as? JsonValue.Bool)?.value == false) {
            val raw = root.getString("message") ?: root.getString("error")
            return GalleryParseResult.Failure(classifySiteErrorMessage(GallerySite.DANBOORU, raw))
        }
        val bodyId = root.getLong("id")?.toString()?.let { normalizePostId(it) }
            ?: return GalleryParseResult.Failure(apiChanged(GallerySite.DANBOORU))
        val expected = expectedPostId?.let { normalizePostId(it) }
        if (expected != null && expected != bodyId) {
            return GalleryParseResult.Failure(apiChanged(GallerySite.DANBOORU))
        }
        if (root.bool("is_deleted") == true) {
            return GalleryParseResult.Failure(notFound(GallerySite.DANBOORU))
        }
        if (root.bool("is_banned") == true) {
            return GalleryParseResult.Failure(
                loginRequired(
                    GallerySite.DANBOORU,
                    message = "该帖已被封禁或需要更高权限，无法获取原图。",
                ),
            )
        }
        val fileUrl = root.getString("file_url")?.takeIf { it.isNotBlank() }
            ?: return GalleryParseResult.Failure(loginRequired(GallerySite.DANBOORU))
        val ext = normalizedExt(root.getString("file_ext"))
            ?: normalizedExt(NativeImageExtractor.extensionFromUrl(fileUrl))
        if (ext == null || ext !in IMAGE_EXTS) {
            val message = when {
                ext in VIDEO_EXTS -> "该帖是视频文件，暂不支持按图片下载。"
                ext == "zip" -> "该帖是动图（ugoira）文件，暂不支持下载。"
                else -> "该帖的文件类型暂不支持按图片下载。"
            }
            return GalleryParseResult.Failure(
                GalleryFailure(
                    kind = GalleryErrorKind.UNSUPPORTED_MEDIA,
                    code = ErrorCode.UNSUPPORTED_URL,
                    message = message,
                    detail = ext?.let { "file_ext=$it" },
                ),
            )
        }
        val artistTags = root.getString("tag_string_artist").orEmpty()
            .split(' ')
            .map { it.trim().replace('_', ' ') }
            .filter { it.isNotEmpty() }
        val author = if (artistTags.isEmpty()) "未知作者" else artistTags.joinToString("、")
        val warnings = mutableListOf<String>()
        if (root.bool("is_pending") == true) {
            warnings += "该帖尚待审核，之后可能被删除。"
        }
        if (root.bool("has_children") == true) {
            warnings += "该帖还有子帖，本次只下载当前帖。"
        }
        return GalleryParseResult.Success(
            GalleryWork(
                site = GallerySite.DANBOORU,
                postId = bodyId,
                title = "Danbooru 帖子 $bodyId",
                author = author,
                authorId = root.getLong("uploader_id")?.toString(),
                images = listOf(
                    ImageItem(
                        index = 0,
                        url = fileUrl,
                        width = root.getLong("image_width")?.toInt()?.takeIf { it > 0 },
                        height = root.getLong("image_height")?.toInt()?.takeIf { it > 0 },
                        ext = ext,
                        isOriginal = true,
                        siteId = GallerySite.DANBOORU.siteId,
                        fileSizeBytes = root.getLong("file_size")?.takeIf { it > 0 },
                        previewUrl = root.firstNonBlank("large_file_url", "preview_file_url"),
                    ),
                ),
                totalCount = 1,
                warnings = warnings,
            ),
        )
    }

    // ------------------------------------------------------------------
    // 错误分类（HTTP 状态码 / 站点 message）
    // ------------------------------------------------------------------

    /**
     * 按 HTTP 状态码分类。2xx 返回 null（继续解析响应体）；
     * 其余返回失败。app 拿到非 2xx 且响应体是站点错误 JSON 时，
     * 也可直接把响应体交给对应 parse 函数按 message 分类。
     */
    fun classifyHttpStatus(site: GallerySite, statusCode: Int): GalleryFailure? = when {
        statusCode in 200..299 -> null
        statusCode == 401 || statusCode == 403 -> loginRequired(site)
        statusCode == 404 || statusCode == 410 -> notFound(site)
        statusCode == 429 -> GalleryFailure(
            kind = GalleryErrorKind.NETWORK,
            code = ErrorCode.NETWORK,
            message = "请求过于频繁（HTTP 429），请稍后再试。",
            recoverable = true,
            suggestedAction = "稍后重试",
        )
        statusCode == 408 || statusCode in 500..599 || statusCode in 300..399 -> GalleryFailure(
            kind = GalleryErrorKind.NETWORK,
            code = ErrorCode.NETWORK,
            message = "网络请求失败（HTTP $statusCode），请检查网络后重试。",
            recoverable = true,
            suggestedAction = "检查网络后重试",
        )
        else -> apiChanged(site, detail = "HTTP $statusCode")
    }

    /** 无 HTTP 状态码的连接失败（超时、DNS、断网等）。 */
    fun networkFailure(site: GallerySite, detail: String? = null): GalleryFailure =
        GalleryFailure(
            kind = GalleryErrorKind.NETWORK,
            code = ErrorCode.NETWORK,
            message = "网络请求失败，请检查网络后重试。",
            detail = detail?.take(200),
            recoverable = true,
            suggestedAction = "检查网络后重试",
        )

    /**
     * 按站点错误 message 关键词分类（日/英/中文启发式）。
     * 识别不出时报接口异常并保留原文 detail，不猜登录/删除。
     */
    fun classifySiteErrorMessage(site: GallerySite, rawMessage: String?): GalleryFailure {
        val raw = rawMessage?.trim().orEmpty()
        val lower = raw.lowercase()
        val deletedKeywords = listOf(
            "削除", "存在しない", "存在しません", "deleted", "not found",
            "does not exist", "不存在", "已删除", "被删除",
        )
        val loginKeywords = listOf(
            "ログイン", "login", "log in", "登录", "登入", "認証",
            "authentication", "unauthorized", "permission", "権限", "权限",
            "非公開", "private", "restricted", "限定", "r-18", "年齢",
        )
        return when {
            deletedKeywords.any { it in lower } -> notFound(site, detail = raw.take(200))
            loginKeywords.any { it in lower } -> loginRequired(site, detail = raw.take(200))
            else -> apiChanged(site, detail = raw.take(200).ifEmpty { null })
        }
    }

    private fun loginRequired(
        site: GallerySite,
        message: String? = null,
        detail: String? = null,
    ): GalleryFailure = GalleryFailure(
        kind = GalleryErrorKind.LOGIN_REQUIRED,
        code = ErrorCode.NEED_LOGIN,
        message = message ?: when (site) {
            GallerySite.PIXIV -> "该作品需要登录或无权查看，请先登录 Pixiv 后重试。"
            GallerySite.DANBOORU -> "该帖的原图需要登录或更高权限，请先登录 Danbooru 后重试。"
        },
        detail = detail,
        recoverable = true,
        suggestedAction = "登录 ${site.displayName} 后重试",
    )

    private fun notFound(site: GallerySite, detail: String? = null): GalleryFailure =
        GalleryFailure(
            kind = GalleryErrorKind.NOT_FOUND_OR_DELETED,
            code = ErrorCode.NOT_FOUND,
            message = when (site) {
                GallerySite.PIXIV -> "该作品不存在或已被删除。"
                GallerySite.DANBOORU -> "该帖不存在或已被删除。"
            },
            detail = detail,
        )

    private fun apiChanged(site: GallerySite, detail: String? = null): GalleryFailure =
        GalleryFailure(
            kind = GalleryErrorKind.API_CHANGED,
            code = ErrorCode.UNKNOWN,
            message = "${site.displayName} 接口返回异常，可能已变更，请更新应用后重试。",
            detail = detail,
            suggestedAction = "更新应用后重试",
        )

    // ------------------------------------------------------------------
    // Referer 策略
    // ------------------------------------------------------------------

    /**
     * 该图片 URL 是否需要 Pixiv Referer：仅 pximg 域
     * （pximg.net 本身或 *.pximg.net，如 i.pximg.net）需要；
     * 仿冒域（i.pximg.net.evil.com、evilpximg.net）不命中，
     * 其他站点图片一律不加，避免把 Referer 泄给无关 CDN。
     * 原图与预览图（regular/small 同在 pximg 域）都适用。
     */
    fun needsPixivReferer(url: String): Boolean {
        val host = LinkRouter.parseUrl(url)?.host ?: return false
        return host == "pximg.net" || host.endsWith(".pximg.net")
    }

    /** 需要时返回 [PIXIV_REFERER]，否则 null。 */
    fun refererFor(url: String): String? = if (needsPixivReferer(url)) PIXIV_REFERER else null

    /** 下载/预览该图片时应附加的请求头（不需要时为空 Map）。 */
    fun headersForImageUrl(url: String): Map<String, String> =
        refererFor(url)?.let { mapOf("Referer" to it) } ?: emptyMap()

    // ------------------------------------------------------------------
    // 文件名（标题 + 作者 + 序号，字节预算）
    // ------------------------------------------------------------------

    /**
     * 图集文件名：`{标题} - {作者} - {序号}.{ext}`，如
     * `夏日 - 米山舞 - 001.jpg`。
     *
     * 字节预算：整段（含扩展名与序号）不超过
     * [FilenameBudget.MAX_SEGMENT_BYTES]（180 字节，留余量给 .part
     * 等后追加后缀，远低于 255 字节上限）。超预算时先压作者
     * （最多约 60 字节），再截标题并加 "…"；序号与扩展名永不截断。
     * 非法字符清理走 [NamingTemplate.sanitizeComponent]。
     *
     * @param index 1 起的序号（ImageItem.index + 1）。
     * @param ext 扩展名，未知/非法时默认 jpg。
     */
    fun buildFileName(title: String?, author: String?, index: Int, ext: String?): String {
        val safeExt = ext?.lowercase()?.trimStart('.')
            ?.takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() } }
            ?: "jpg"
        val suffix = " - ${(index.coerceAtLeast(1)).toString().padStart(3, '0')}.$safeExt"
        val cleanTitle = NamingTemplate.sanitizeComponent(title).ifEmpty { "无标题作品" }
        val cleanAuthor = NamingTemplate.sanitizeComponent(author).ifEmpty { "未知作者" }
        // 可用预算 = 整段上限 - 序号后缀 - 标题/作者间分隔符 " - "。
        val available = FilenameBudget.MAX_SEGMENT_BYTES -
            FilenameBudget.utf8Bytes(suffix) - 3
        if (FilenameBudget.utf8Bytes(cleanTitle) + FilenameBudget.utf8Bytes(cleanAuthor) <= available) {
            return "$cleanTitle - $cleanAuthor$suffix"
        }
        // 作者最多占约 1/3（上限 60 字节），其余全给标题。
        val authorBudget = minOf(60, available / 3).coerceAtLeast(12)
        val authorPart = FilenameBudget.truncateUtf8(cleanAuthor, authorBudget)
            .trimEnd(' ', '.', '-')
            .ifEmpty { "未知作者" }
        val titleBudget = (available - FilenameBudget.utf8Bytes(authorPart)).coerceAtLeast(12)
        val titlePart = if (FilenameBudget.utf8Bytes(cleanTitle) <= titleBudget) {
            cleanTitle
        } else {
            // 截断加省略号（占 3 字节，计入预算）。
            FilenameBudget.truncateUtf8(cleanTitle, titleBudget - 3)
                .trimEnd(' ', '.', '-') + "…"
        }
        return "$titlePart - $authorPart$suffix"
    }

    /**
     * 作品 → 下载请求列表（文件名走 [buildFileName]，去重键
     * site/postId/序号）。落盘目录仍由 ImageDownloader 按
     * `{站点}/{作者}/{帖子ID}/` 解析，这里只给文件名。
     * @param selectedOnly true 时只含勾选的图片（默认）。
     */
    fun buildDownloadRequests(
        work: GalleryWork,
        selectedOnly: Boolean = true,
    ): List<NativeImageExtractor.ImageDownloadRequest> =
        work.images
            .filter { !selectedOnly || it.selected }
            .map { image ->
                NativeImageExtractor.ImageDownloadRequest(
                    image = image,
                    url = image.url,
                    fileName = buildFileName(work.title, work.author, image.index + 1, image.ext),
                    siteId = work.siteId,
                    postId = work.postId,
                    dedupKey = "${work.identity.dedupKey}/${image.index + 1}",
                )
            }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 扩展名归一化：小写、去点、jpeg→jpg；空返回 null。 */
    private fun normalizedExt(raw: String?): String? {
        val ext = raw?.lowercase()?.trimStart('.')?.takeIf { it.isNotEmpty() } ?: return null
        return if (ext == "jpeg") "jpg" else ext
    }

    private fun JsonValue.Obj.bool(key: String): Boolean? =
        (get(key) as? JsonValue.Bool)?.value

    /** 字段可能是字符串也可能是数字（illustId/userId 两形态都见过）。 */
    private fun JsonValue.Obj.stringOrLong(key: String): String? =
        getString(key) ?: getLong(key)?.toString()

    private fun JsonValue.Obj.firstNonBlank(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { getString(it)?.takeIf { v -> v.isNotBlank() } }
}
