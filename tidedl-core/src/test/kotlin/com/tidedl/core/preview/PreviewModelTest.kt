package com.tidedl.core.preview

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.FormatOption
import com.tidedl.core.engine.ProbeResult
import com.tidedl.core.image.ImageItem
import com.tidedl.core.image.NativeImageExtractor

/**
 * 预览模型测试：标题/封面/作者/站点、视频格式列表、图片网格勾选、
 * 全选/反选、数量与大小预估占位、原图/缩略图区分、轮播不完整提示。
 */
object PreviewModelTest {

    private fun images(): List<ImageItem> = listOf(
        ImageItem(index = 0, url = "https://pbs.twimg.com/media/A?format=jpg&name=orig", width = 1200, height = 900, ext = "jpg", isOriginal = true, siteId = "x", fileSizeBytes = 512_000L),
        ImageItem(index = 1, url = "https://pbs.twimg.com/media/B?format=jpg&name=orig", width = 800, height = 600, ext = "jpg", isOriginal = true, siteId = "x", fileSizeBytes = 256_000L),
        ImageItem(index = 2, url = "https://scontent.cdninstagram.com/v/t51/C.jpg", width = 1080, height = 1080, ext = "jpg", isOriginal = false, siteId = "instagram"),
    )

    private fun probe(): ProbeResult = ProbeResult(
        sourceUrl = "https://x.com/user/status/1",
        siteId = "x",
        title = "一条帖子",
        author = "user",
        thumbnailUrl = "https://pbs.twimg.com/media/A?format=jpg&name=small",
        mediaItems = emptyList(),
        formats = listOf(
            FormatOption(id = "137+140", label = "1080p · H.264 · 约 320 MB", ext = "mp4", width = 1920, height = 1080, fileSizeBytes = 320_000_000L),
            FormatOption(id = "18", label = "360p · 约 40 MB", ext = "mp4", width = 640, height = 360, fileSizeBytes = 40_000_000L),
        ),
    )

    fun runAll(): TestReport {
        val h = TestHarness("PreviewModelTest")

        // --- fromProbe：基本字段 ---
        val model = PreviewModel.fromProbe(probe(), images())
        h.eq("预览标题", "一条帖子", model.title)
        h.eq("预览作者", "user", model.author)
        h.eq("预览站点", "x", model.siteId)
        h.eq("预览封面取 probe 缩略图", "https://pbs.twimg.com/media/A?format=jpg&name=small", model.coverUrl)
        h.eq("视频格式列表 2 项", 2, model.videoFormats.size)
        h.eq("图片网格 3 张", 3, model.totalImageCount)
        h.check("混合帖判定（有视频格式又有图片）", model.isMixed)

        // --- 图片下标注分辨率，原图/缩略图明确区分 ---
        h.eq("原图分辨率标注", "1200×900", model.images[0].resolutionLabel)
        h.eq("原图标注", "原图", model.images[0].qualityLabel)
        h.eq("缩略图分辨率标注", "1080×1080", model.images[2].resolutionLabel)
        h.eq("缩略图标注", "缩略图", model.images[2].qualityLabel)

        // --- 勾选：默认全选 / 反选 / 全选 / 单张切换 ---
        h.eq("默认全部选中", 3, model.selectedImageCount)
        h.check("默认 allImagesSelected=true", model.allImagesSelected)
        val none = model.deselectAllImages()
        h.eq("全不选后 0 张选中", 0, none.selectedImageCount)
        h.check("全不选后 allImagesSelected=false", !none.allImagesSelected)
        val inverted = model.toggleImage(1).invertImages()
        h.eq("反选后只剩原未选的 1 张", 1, inverted.selectedImageCount)
        h.check("反选后第 2 张选中", inverted.images[1].selected)
        h.eq("勾选变化后大小预估重算", 256_000L, inverted.estimatedTotalBytes)
        h.check("全不选后大小预估为空", none.estimatedTotalBytes == null)
        val all = none.selectAllImages()
        h.eq("全选后 3 张选中", 3, all.selectedImageCount)
        val toggled = all.toggleImage(1)
        h.eq("切换第 2 张后剩 2 张选中", 2, toggled.selectedImageCount)
        h.check("被切换的第 2 张未选中", !toggled.images[1].selected)
        h.check("其他张仍选中", toggled.images[0].selected && toggled.images[2].selected)
        val toggledBack = toggled.toggleImage(1)
        h.eq("再切换一次恢复选中", 3, toggledBack.selectedImageCount)
        val picked = model.selectImages(setOf(0, 2))
        h.eq("按集合选中 2 张", 2, picked.selectedImageCount)
        h.check("不存在的序号切换不改变模型", model.toggleImage(99) == model)

        // --- 数量与大小预估占位 ---
        h.eq("已知大小之和 768000 字节", 768_000L, model.estimatedTotalBytes)
        h.eq("大小预估文案", "约 750.0 KB", model.estimatedSizeLabel)
        val unknownSize = PreviewModel.fromProbe(probe(), images().map { it.copy(fileSizeBytes = null) })
        h.check("大小全未知时预估为 null", unknownSize.estimatedTotalBytes == null)
        h.eq("大小全未知时文案为“大小未知”", "大小未知", unknownSize.estimatedSizeLabel)

        // --- formatBytes ---
        h.eq("500 B", "500 B", PreviewModel.formatBytes(500L))
        h.eq("2.0 KB", "2.0 KB", PreviewModel.formatBytes(2048L))
        h.eq("3.0 MB", "3.0 MB", PreviewModel.formatBytes(3L * 1024 * 1024))
        h.eq("1.5 GB", "1.5 GB", PreviewModel.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))

        // --- 视频格式选择 ---
        val withFormat = model.selectFormat("137+140")
        h.eq("选中 1080p 格式", "137+140", withFormat.selectedFormatId)
        h.eq("默认不选格式（引擎默认最佳）", null, model.selectedFormatId)

        // --- 轮播不完整提示：fromExtraction 自动带上 ---
        val extraction = NativeImageExtractor.extractFromYtDlpJson(
            """{"id":"C1","playlist_count":8,"thumbnails":[
              {"url":"https://scontent.cdninstagram.com/v/t51/A.jpg","width":1080,"height":1080},
              {"url":"https://scontent.cdninstagram.com/v/t51/B.jpg","width":1080,"height":1080}
            ]}""",
            "instagram",
        )
        val igProbe = probe().copy(sourceUrl = "https://www.instagram.com/p/C1/", siteId = "instagram", formats = emptyList())
        val igModel = PreviewModel.fromExtraction(igProbe, extraction)
        h.check("轮播不完整时 incompleteNote 非空", igModel.incompleteNote != null)
        h.check("轮播不完整提示写明 8 张中的 2 张", igModel.incompleteNote?.contains("8 张中的 2 张") == true)
        h.check("纯图片帖 isMixed=false", !igModel.isMixed)
        h.eq("轮播提取到 2 张", 2, igModel.totalImageCount)
        return h.report()
    }
}
