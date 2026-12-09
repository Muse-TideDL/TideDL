package com.tidedl.core.image

import com.tidedl.core.engine.ErrorCode

/**
 * 方案 B 原生图片提取器（M1，M0_GALLERYDL.md §5.2 / §8.1）。
 *
 * 只做 URL 判定与提取逻辑（纯 Kotlin 标准库，零第三方依赖）：
 * - X/Twitter、Instagram：解析 yt-dlp `--dump-json` 的 `thumbnails` 数组；
 * - 直链图片：按后缀或 Content-Type 判定；
 * - 下载执行不在这里：OkHttp 下载、断点续传、限速、Cookie 请求头都由
 *   壳工程接（见 [ImageDownloadRequest] 与 NativeImageEngine 的 TODO）。
 *
 * 不做的事：不发网络请求、不读 Cookie、不碰文件系统、不猜测原图——
 * 拿不到原图字段时如实标“缩略图”，不冒充。
 */
object NativeImageExtractor {

    /** 直链图片认定的后缀（M0_GALLERYDL.md §5.1；与 LinkRouter 的直链表一致的子集）。 */
    val DIRECT_IMAGE_EXTS: Set<String> = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")

    private val VIDEO_EXTS: Set<String> = setOf("mp4", "webm", "mkv", "mov", "m3u8")

    // ------------------------------------------------------------------
    // 直链图片判定
    // ------------------------------------------------------------------

    /**
     * 直链是否为图片：URL 路径后缀在 [DIRECT_IMAGE_EXTS] 内，
     * 或响应 `Content-Type` 以 `image/` 开头（由调用方在拿到响应头后复核）。
     * 只有一侧命中即认定；两者都命中时以后缀为准取扩展名。
     */
    fun isDirectImageUrl(url: String, contentType: String? = null): Boolean {
        contentType?.trim()?.lowercase()?.let { ct ->
            if (ct.startsWith("image/")) return true
        }
        val ext = extensionFromUrl(url)?.lowercase()
        return ext != null && ext in DIRECT_IMAGE_EXTS
    }

    /** 从 URL 路径取后缀（去掉 query/fragment；无后缀返回 null）。 */
    fun extensionFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val lastSegment = path.substringAfterLast('/')
        if ('.' !in lastSegment) return null
        return lastSegment.substringAfterLast('.').takeIf { it.isNotEmpty() }
    }

    /** 从 Content-Type 取扩展名；非图片类型返回 null。 */
    fun extensionFromContentType(contentType: String?): String? = when (
        contentType?.trim()?.lowercase()?.substringBefore(';')?.trim()
    ) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/avif" -> "avif"
        else -> null
    }

    /**
     * 直链转 ImageItem：直链本身即原图（[ImageItem.isOriginal] = true）。
     * 不是图片直链返回 null（调用方按非图片链接处理）。
     */
    fun directImageItem(url: String, contentType: String? = null, siteId: String? = null): ImageItem? {
        if (!isDirectImageUrl(url, contentType)) return null
        val ext = extensionFromUrl(url)?.lowercase() ?: extensionFromContentType(contentType)
        return ImageItem(index = 0, url = url, ext = ext, isOriginal = true, siteId = siteId)
    }

    // ------------------------------------------------------------------
    // X/Twitter 原图改写
    // ------------------------------------------------------------------

    /**
     * 把 X 图片 CDN 地址改写为原图：
     * `pbs.twimg.com/media/<id>?format=<fmt>&name=<size>` → `name=orig`。
     * - 已是 `name=orig` 的原样返回；
     * - 没有 `name` 参数的补一个 `name=orig`（缺省尺寸是小图，不是原图）；
     * - 非 pbs.twimg.com/media/ 的地址原样返回（不乱改别的 CDN）。
     * 其余 query 参数原样保留、顺序不变；扩展名跟随 `format` 参数。
     */
    fun rewriteTwitterOriginal(url: String): String {
        val base = url.substringBefore('?')
        val host = base.substringAfter("://", "").substringBefore('/')
        if (host.lowercase() != "pbs.twimg.com") return url
        val path = base.substringAfter(host, "")
        if (!path.startsWith("/media/")) return url
        val query = url.substringAfter('?', "")
        val params = if (query.isEmpty()) mutableListOf<Pair<String, String>>() else
            query.split('&').map { pair ->
                pair.substringBefore('=') to pair.substringAfter('=', "")
            }.toMutableList()
        val nameIndex = params.indexOfFirst { (k, _) -> k == "name" }
        if (nameIndex >= 0) {
            if (params[nameIndex].second == "orig") return url
            params[nameIndex] = "name" to "orig"
        } else {
            params += "name" to "orig"
        }
        val queryString = params.joinToString("&") { (k, v) -> if (v.isEmpty()) k else "$k=$v" }
        return "$base?$queryString"
    }

    /** 该 URL 是否已是 X 原图地址（改写后 `name=orig`）。 */
    fun isTwitterOriginalUrl(url: String): Boolean {
        val query = url.substringAfter('?', "")
        return query.split('&').any { it == "name=orig" }
    }

    // ------------------------------------------------------------------
    // yt-dlp --dump-json 解析
    // ------------------------------------------------------------------

    /** 提取失败（整体失败，不是“0 张图”）：UI 直接展示 [message]。 */
    data class ExtractionFailure(
        val code: ErrorCode,
        val message: String,
    )

    /**
     * 一次提取的结果。
     * - [totalCount] 是帖子实际图片数（已知时）；未知时等于提取到的张数。
     * - [isIncomplete] 为 true 表示轮播/图集没拿全（totalCount > extractedCount），
     *   UI 必须如实标注，不得用已拿到的图冒充全集。
     * - [failure] 非空表示整体失败（无图也无视频），此时 [images] 为空。
     * - 有视频无图片不是失败：images 为空、hasVideo 为 true、warnings 里有一条说明。
     */
    data class ImageExtraction(
        val images: List<ImageItem>,
        val totalCount: Int,
        val extractedCount: Int,
        val hasVideo: Boolean,
        val warnings: List<String> = emptyList(),
        val failure: ExtractionFailure? = null,
    ) {
        val isIncomplete: Boolean get() = totalCount > extractedCount
        val isSuccess: Boolean get() = failure == null
    }

    /**
     * 从 yt-dlp `--dump-json` 文本提取图片。
     *
     * @param jsonText yt-dlp `--dump-json` 的完整输出（单帖；轮播帖可能带
     *   `entries` 数组，逐条取 thumbnails 再合并）。
     * @param siteId 来源站点 ID（"x" / "instagram" 等），用于原图规则与报错文案。
     * @param expectedTotalCount 调用方已知的帖子实际图片数（如 UI 解析到的轮播
     *   计数）；不传时读 JSON 的 `playlist_count`，都没有则视为“拿全了”。
     */
    fun extractFromYtDlpJson(
        jsonText: String,
        siteId: String,
        expectedTotalCount: Int? = null,
    ): ImageExtraction {
        val root = JsonParser.parse(jsonText) as? JsonValue.Obj
            ?: return ImageExtraction(
                images = emptyList(), totalCount = 0, extractedCount = 0, hasVideo = false,
                failure = ExtractionFailure(
                    ErrorCode.UNKNOWN,
                    "无法解析预览结果，请重试或更新 yt-dlp 内核后重试。",
                ),
            )

        val hasVideo = hasVideoContent(root)
        val thumbnails = collectThumbnails(root)
        val images = buildImages(thumbnails, siteId)

        val totalCount = (expectedTotalCount ?: root.getLong("playlist_count")?.toInt()
            ?: images.size).coerceAtLeast(images.size)
        val warnings = mutableListOf<String>()
        if (totalCount > images.size) {
            warnings += "仅能预览 $totalCount 张中的 ${images.size} 张，该轮播可能不完整，请以实际下载为准。"
        }

        if (images.isEmpty() && !hasVideo) {
            val message = when (siteId.lowercase()) {
                "x" -> "该推文不包含可下载的图片或视频"
                "instagram" -> "该帖子不包含可下载的图片或视频"
                else -> "该内容不包含可下载的图片或视频"
            }
            return ImageExtraction(
                images = emptyList(), totalCount = 0, extractedCount = 0, hasVideo = false,
                failure = ExtractionFailure(
                    code = ErrorCode.NOT_FOUND,
                    message = message,
                ),
            )
        }
        if (images.isEmpty() && hasVideo) {
            warnings += "该帖子不含图片，仅有视频。"
        }
        return ImageExtraction(
            images = images,
            totalCount = totalCount,
            extractedCount = images.size,
            hasVideo = hasVideo,
            warnings = warnings,
        )
    }

    /** 顶层 + 各 entry 的 thumbnails 数组合并（轮播帖的 JSON 常是 entries 结构）。 */
    private fun collectThumbnails(root: JsonValue.Obj): List<JsonValue.Obj> {
        val out = mutableListOf<JsonValue.Obj>()
        root.getArray("thumbnails")?.forEach { if (it is JsonValue.Obj) out += it }
        root.getArray("entries")?.forEach { entry ->
            if (entry is JsonValue.Obj) {
                entry.getArray("thumbnails")?.forEach { if (it is JsonValue.Obj) out += it }
            }
        }
        return out
    }

    /** JSON 里是否有视频内容：formats 非空，或 ext 为视频后缀，或有 duration。 */
    private fun hasVideoContent(root: JsonValue.Obj): Boolean {
        val formats = root.getArray("formats")
        if (!formats.isNullOrEmpty()) return true
        val ext = root.getString("ext")?.lowercase()
        if (ext != null && ext in VIDEO_EXTS) return true
        if (root.getLong("duration") != null) return true
        return root.getArray("entries")?.any { entry ->
            entry is JsonValue.Obj &&
                (!entry.getArray("formats").isNullOrEmpty() || entry.getString("ext")?.lowercase() in VIDEO_EXTS)
        } == true
    }

    /**
     * thumbnails → 去重编号后的 ImageItem 列表。
     * 去重键：X 用 media id（同一张图常以 small/medium/large 出现多次），
     * 其余用去掉 query 后的 URL；同键保留分辨率最大的一张（并列取先出现的）。
     * 序号按首次出现顺序编（0 起）。
     */
    private fun buildImages(thumbnails: List<JsonValue.Obj>, siteId: String): List<ImageItem> {
        data class Candidate(
            val url: String,
            val width: Int?,
            val height: Int?,
            val ext: String?,
            val isOriginal: Boolean,
            val firstSeen: Int,
        ) {
            val area: Long get() = (width ?: 0).toLong() * (height ?: 0).toLong()
        }
        val bestByKey = linkedMapOf<String, Candidate>()
        thumbnails.forEachIndexed { position, thumb ->
            val rawUrl = thumb.getString("url") ?: return@forEachIndexed
            val isTwitter = rawUrl.contains("pbs.twimg.com/media/", ignoreCase = true)
            val url = if (isTwitter) rewriteTwitterOriginal(rawUrl) else rawUrl
            val key = dedupKey(url, isTwitter)
            val width = thumb.getLong("width")?.toInt()
            val height = thumb.getLong("height")?.toInt()
            val ext = if (isTwitter) {
                url.substringAfter('?', "").split('&')
                    .firstOrNull { it.startsWith("format=") }
                    ?.substringAfter("format=")?.lowercase()
                    ?.takeIf { it.isNotEmpty() }
                    ?: extensionFromUrl(url)?.lowercase()
            } else {
                extensionFromUrl(url)?.lowercase()
            }
            // 只有 name=orig 或直链才算原图；普通 thumbnails 一律不是原图。
            val isOriginal = isTwitter && isTwitterOriginalUrl(url)
            val candidate = Candidate(url, width, height, ext, isOriginal, position)
            val existing = bestByKey[key]
            if (existing == null || candidate.area > existing.area) {
                bestByKey[key] = candidate
            }
        }
        return bestByKey.values
            .sortedBy { it.firstSeen }
            .mapIndexed { index, c ->
                ImageItem(
                    index = index,
                    url = c.url,
                    width = c.width,
                    height = c.height,
                    ext = c.ext,
                    isOriginal = c.isOriginal,
                    siteId = siteId,
                )
            }
    }

    private fun dedupKey(url: String, isTwitter: Boolean): String {
        if (isTwitter) {
            val path = url.substringBefore('?').substringBefore('#')
            val mediaId = path.substringAfter("/media/", "")
            if (mediaId.isNotEmpty()) return "twimg:$mediaId"
        }
        return url.substringBefore('?').substringBefore('#')
    }

    // ------------------------------------------------------------------
    // 下载请求模型（壳工程 OkHttp 执行用）
    // ------------------------------------------------------------------

    /**
     * 一张图的下载委托：壳工程按此模型用 OkHttp 下载。
     * TODO(集成点)：壳工程实现下载执行——OkHttp GET（复用 cookies.txt 的
     * Cookie 请求头与代理设置）、断点续传（Range）、限速、通知栏进度；
     * 文件名按 [fileName]，去重键 [dedupKey]（站点 + 帖子 ID + 序号，
     * 见 M0_GALLERYDL.md §5.3）。本模块不发网络请求。
     */
    data class ImageDownloadRequest(
        val image: ImageItem,
        val url: String,
        /** 建议文件名，如 "001.jpg"（序号 + 扩展名，非法字符已清理）。 */
        val fileName: String,
        val siteId: String?,
        val postId: String?,
        val dedupKey: String,
    )

    /**
     * 选中图片 → 下载请求列表（只含 selected=true 的项）。
     * 文件名：3 位序号 + 扩展名（未知扩展名默认 jpg）。
     */
    fun buildDownloadRequests(
        images: List<ImageItem>,
        postId: String?,
        siteId: String?,
    ): List<ImageDownloadRequest> = images.filter { it.selected }.map { image ->
        val ext = image.ext?.lowercase()?.takeIf { it.isNotEmpty() } ?: "jpg"
        val fileName = "${(image.index + 1).toString().padStart(3, '0')}.$ext"
        ImageDownloadRequest(
            image = image,
            url = image.url,
            fileName = fileName,
            siteId = siteId,
            postId = postId,
            dedupKey = listOfNotNull(siteId, postId, (image.index + 1).toString()).joinToString("/"),
        )
    }
}
