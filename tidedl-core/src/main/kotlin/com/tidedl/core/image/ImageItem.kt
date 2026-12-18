package com.tidedl.core.image

import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.MediaItem
import com.tidedl.core.router.MediaKind

/**
 * 一张可下载的图片（方案 B 原生图片提取器的基本单位）。
 *
 * 原图判定标准（M0_GALLERYDL.md §5.2.5，硬规则）：
 * - X/Twitter：URL 含 `name=orig`（由提取器改写得到）才算原图；
 * - 直链图片：直链本身即原图；
 * - 其余情况（yt-dlp thumbnails 里的普通缩略图）一律不是原图，
 *   UI 必须标“缩略图”，不得用缩略图冒充原图。
 */
data class ImageItem(
    /** 帖子内的序号（0 起），用于编号与命名模板的 {序号}。 */
    val index: Int,
    /** 下载地址：X 已改写为 name=orig 的原图地址；直链为原地址。 */
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
    /** 小写扩展名（jpg/png/webp…），未知为 null，命名时默认 jpg。 */
    val ext: String? = null,
    /** 是否原图（见文件头判定标准）。 */
    val isOriginal: Boolean,
    /** 预览页网格的勾选状态，默认选中。 */
    val selected: Boolean = true,
    /** 来源站点 ID（如 "x" / "instagram"，直链为 null）。 */
    val siteId: String? = null,
    /** 已知的文件大小（字节），未知为 null；预览页大小预估用。 */
    val fileSizeBytes: Long? = null,
    /**
     * 预览图地址（alpha.15 图集站点：Pixiv regular/small、
     * Danbooru large/preview）；未知为 null，UI 回退用 [url]。
     * 预览图不是原图，下载仍走 [url]；pximg 域预览同样需要
     * Referer（见 GallerySitePolicy.headersForImageUrl）。
     * 追加在参数表末尾，旧调用方位置参数不受影响。
     */
    val previewUrl: String? = null,
) {
    /** 每张图下标注的分辨率，如 "1200×900"；未知时标“未知分辨率”。 */
    val resolutionLabel: String
        get() = if (width != null && height != null) "${width}×${height}" else "未知分辨率"

    /** 原图 / 缩略图二选一，UI 直接用这个文案，不自己判断。 */
    val qualityLabel: String
        get() = if (isOriginal) "原图" else "缩略图"

    /** 转为引擎层的 MediaItem，供 MixedPostSplitter 拆分（图片 → 原生提取器）。 */
    fun toMediaItem(): MediaItem = MediaItem(
        id = "img-$index",
        kind = MediaKind.GALLERY,
        sourceRef = url,
        width = width,
        height = height,
        fileSizeBytes = fileSizeBytes,
        ext = ext,
        preferredEngine = EngineId.NATIVE_IMAGE,
    )
}
