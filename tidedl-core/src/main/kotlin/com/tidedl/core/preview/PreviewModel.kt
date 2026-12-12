package com.tidedl.core.preview

import com.tidedl.core.engine.FormatOption
import com.tidedl.core.engine.ProbeResult
import com.tidedl.core.image.ImageItem
import com.tidedl.core.image.NativeImageExtractor

/**
 * 预览页模型（计划书 P0“解析预览”）。
 *
 * 一次粘贴链接后的预览状态：标题、封面、作者、站点、视频格式列表、
 * 图片网格（每张图带分辨率与原图/缩略图区分、可勾选）、全选/反选、
 * 数量与大小预估。
 *
 * 不可变数据类：勾选操作返回新副本，UI 持有最新副本即可；不依赖任何
 * UI 框架，本模块保持纯 Kotlin。
 */
data class PreviewModel(
    val sourceUrl: String,
    val siteId: String?,
    val title: String?,
    val author: String?,
    /** 封面 URL（仅展示用；视频封面与图片原图是两回事，不要混用）。 */
    val coverUrl: String?,
    /** 视频格式列表（yt-dlp formats）；纯图片帖为空。 */
    val videoFormats: List<FormatOption> = emptyList(),
    /** 图片网格：每张图自带分辨率与原图/缩略图标记、勾选状态。 */
    val images: List<ImageItem> = emptyList(),
    /** 用户选中的视频格式 id；null = 默认最佳。 */
    val selectedFormatId: String? = null,
    /**
     * 不完整提示（如 Instagram 轮播只拿到部分图）；
     * null 表示无不完整问题。UI 在图片网格上方展示，不得隐藏。
     */
    val incompleteNote: String? = null,
    /**
     * 大小预估（字节）：已选图片已知大小之和 + 已选视频格式大小；
     * 全部未知时为 null，UI 显示“大小未知”（预估占位，不伪造数字）。
     */
    val estimatedTotalBytes: Long? = null,
) {
    /** 已勾选的图片。 */
    val selectedImages: List<ImageItem> get() = images.filter { it.selected }

    val selectedImageCount: Int get() = selectedImages.size

    val totalImageCount: Int get() = images.size

    val allImagesSelected: Boolean get() = images.isNotEmpty() && images.all { it.selected }

    /** 是否混合帖（既有视频格式又有图片）。 */
    val isMixed: Boolean get() = videoFormats.isNotEmpty() && images.isNotEmpty()

    /** 大小预估文案：已知显示“约 X”，未知显示“大小未知”。 */
    val estimatedSizeLabel: String
        get() = estimatedTotalBytes?.let { "约 ${formatBytes(it)}" } ?: "大小未知"

    /** 勾选变化后重算大小预估（只加已知大小，未知不估算）。 */
    private fun withImages(newImages: List<ImageItem>): PreviewModel {
        val known = newImages.filter { it.selected }.sumOf { it.fileSizeBytes ?: 0L }
        return copy(images = newImages, estimatedTotalBytes = known.takeIf { it > 0L })
    }

    /** 全选图片。 */
    fun selectAllImages(): PreviewModel = withImages(images.map { it.copy(selected = true) })

    /** 全不选图片。 */
    fun deselectAllImages(): PreviewModel = withImages(images.map { it.copy(selected = false) })

    /** 反选图片：已选变未选、未选变已选。 */
    fun invertImages(): PreviewModel = withImages(images.map { it.copy(selected = !it.selected) })

    /** 切换某张图的勾选（按 [ImageItem.index] 匹配，不存在的序号原样返回）。 */
    fun toggleImage(index: Int): PreviewModel =
        if (images.none { it.index == index }) this
        else withImages(images.map { if (it.index == index) it.copy(selected = !it.selected) else it })

    /** 选中指定序号集合的图片，其余取消。 */
    fun selectImages(indices: Set<Int>): PreviewModel =
        withImages(images.map { it.copy(selected = it.index in indices) })

    /** 选中视频格式（不存在的 id 原样返回，调用方应先校验）。 */
    fun selectFormat(formatId: String?): PreviewModel = copy(selectedFormatId = formatId)

    companion object {
        /**
         * 从一次 probe 结果 + 图片提取结果拼预览模型。
         * - 封面取 probe.thumbnailUrl；视频格式取 probe.formats；
         * - 图片用提取器给出的 ImageItem（已含分辨率与原图标记）；
         * - 大小预估只加“已知”的数，未知项不参与、不估算。
         */
        fun fromProbe(
            probe: ProbeResult,
            images: List<ImageItem>,
            incompleteNote: String? = null,
        ): PreviewModel {
            val knownBytes = images.filter { it.selected }.sumOf { it.fileSizeBytes ?: 0L }
            return PreviewModel(
                sourceUrl = probe.sourceUrl,
                siteId = probe.siteId,
                title = probe.title,
                author = probe.author,
                coverUrl = probe.thumbnailUrl,
                videoFormats = probe.formats,
                images = images,
                incompleteNote = incompleteNote,
                estimatedTotalBytes = knownBytes.takeIf { it > 0L },
            )
        }

        /** 从图片提取结果拼预览模型（轮播不完整提示自动带上）。 */
        fun fromExtraction(
            probe: ProbeResult,
            extraction: NativeImageExtractor.ImageExtraction,
        ): PreviewModel = fromProbe(
            probe = probe,
            images = extraction.images,
            incompleteNote = extraction.warnings.firstOrNull { it.contains("仅能预览") },
        )

        /** 字节数 → 人类可读，如 500 B / 2.0 KB / 3.5 MB / 1.2 GB。 */
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return "%.1f KB".format(kb)
            val mb = kb / 1024.0
            if (mb < 1024) return "%.1f MB".format(mb)
            val gb = mb / 1024.0
            return "%.1f GB".format(gb)
        }
    }
}
