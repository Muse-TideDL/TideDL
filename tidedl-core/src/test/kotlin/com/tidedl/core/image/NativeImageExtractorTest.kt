package com.tidedl.core.image

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.MediaItem
import com.tidedl.core.engine.MixedPostSplitter
import com.tidedl.core.engine.ProbeResult
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.TaskStateMachine
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind

/**
 * 原生图片提取器 + M1 图集策略测试。
 * 注意：这里只测“已实现的部分”（URL 判定、JSON 提取、路由策略、拆分），
 * OkHttp 下载执行是壳工程 TODO，不在本模块假装测通。
 * 测试用的 yt-dlp --dump-json 均为手写样例（字段形状与真实输出一致），
 * 不是真实网络抓取——不要把“样例 JSON 通过”等同于“真机站点验证通过”。
 */
object NativeImageExtractorTest {

    /** X 纯图帖（4 图）：AAA 出现两次（small + large），去重后应为 4 张。 */
    private val X_FOUR_IMAGE_JSON = """
        {
          "id": "1234567890",
          "title": "test tweet",
          "uploader": "someuser",
          "thumbnails": [
            {"url": "https://pbs.twimg.com/media/AAA111?format=jpg&name=small", "width": 680, "height": 510},
            {"url": "https://pbs.twimg.com/media/AAA111?format=jpg&name=large", "width": 1200, "height": 900},
            {"url": "https://pbs.twimg.com/media/BBB222?format=png&name=medium", "width": 800, "height": 600},
            {"url": "https://pbs.twimg.com/media/CCC333?format=jpg&name=small", "width": 640, "height": 480},
            {"url": "https://pbs.twimg.com/media/DDD444?format=webp&name=small", "width": 1024, "height": 768}
          ]
        }
    """.trimIndent()

    /** X 混合帖的 JSON：2 图 + 1 视频（formats 非空）。 */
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

    /** Instagram 轮播：只拿到 3 张，playlist_count 说实际有 8 张。 */
    private val INSTAGRAM_CAROUSEL_JSON = """
        {
          "id": "Cxyz123",
          "title": "carousel",
          "uploader": "someuser",
          "playlist_count": 8,
          "thumbnails": [
            {"url": "https://scontent.cdninstagram.com/v/t51.111/aaa.jpg?stp=dst-jpg", "width": 1080, "height": 1080},
            {"url": "https://scontent.cdninstagram.com/v/t51.222/bbb.jpg?stp=dst-jpg", "width": 1080, "height": 1350},
            {"url": "https://scontent.cdninstagram.com/v/t51.333/ccc.jpg?stp=dst-jpg", "width": 1080, "height": 1080}
          ]
        }
    """.trimIndent()

    fun runAll(): TestReport {
        val h = TestHarness("NativeImageExtractorTest")

        // --- X 4 图纯图帖：4 张 name=orig ---
        val x4 = NativeImageExtractor.extractFromYtDlpJson(X_FOUR_IMAGE_JSON, "x")
        h.check("X 4 图提取成功无失败", x4.isSuccess && x4.failure == null)
        h.eq("X 4 图去重后为 4 张", 4, x4.images.size)
        h.eq("X 4 图 extractedCount=4", 4, x4.extractedCount)
        h.check("X 4 图全部是原图", x4.images.all { it.isOriginal })
        h.check("X 4 图 URL 全部含 name=orig", x4.images.all { it.url.contains("name=orig") })
        h.eq("扩展名跟随 format 参数（png）", "png", x4.images[1].ext)
        h.eq("扩展名跟随 format 参数（webp）", "webp", x4.images[3].ext)
        h.check("序号按首次出现顺序 0..3", x4.images.map { it.index } == listOf(0, 1, 2, 3))
        h.eq("同图多尺寸去重后保留最大分辨率", "1200×900", x4.images[0].resolutionLabel)
        h.check("原图下标注“原图”", x4.images.all { it.qualityLabel == "原图" })

        // --- X 原图改写细节 ---
        h.eq(
            "name=small 改写为 name=orig",
            "https://pbs.twimg.com/media/AAA111?format=jpg&name=orig",
            NativeImageExtractor.rewriteTwitterOriginal("https://pbs.twimg.com/media/AAA111?format=jpg&name=small"),
        )
        h.eq(
            "name=orig 原样返回",
            "https://pbs.twimg.com/media/AAA111?format=jpg&name=orig",
            NativeImageExtractor.rewriteTwitterOriginal("https://pbs.twimg.com/media/AAA111?format=jpg&name=orig"),
        )
        h.eq(
            "无 name 参数时补 name=orig",
            "https://pbs.twimg.com/media/AAA111?format=jpg&name=orig",
            NativeImageExtractor.rewriteTwitterOriginal("https://pbs.twimg.com/media/AAA111?format=jpg"),
        )
        h.eq(
            "非 pbs.twimg.com 地址不改写",
            "https://example.com/media/AAA111?format=jpg&name=small",
            NativeImageExtractor.rewriteTwitterOriginal("https://example.com/media/AAA111?format=jpg&name=small"),
        )

        // --- X 混合帖：2 图 + 1 视频拆分（图片→原生提取器，视频→yt-dlp）---
        val xMixed = NativeImageExtractor.extractFromYtDlpJson(X_MIXED_JSON, "x")
        h.eq("X 混合帖提取出 2 张图", 2, xMixed.images.size)
        h.check("X 混合帖含视频", xMixed.hasVideo)
        val parent = DownloadTask.newQueued(
            sourceUrl = "https://x.com/user/status/1234567891",
            normalizedUrl = "https://x.com/user/status/1234567891",
            engine = EngineId.YTDLP,
            type = MediaKind.MIXED_POST,
            siteId = "x",
            title = "一条混合帖子",
        )
        val mediaItems = xMixed.images.map { it.toMediaItem() } +
            MediaItem("vid1", MediaKind.VIDEO, "ref-vid1", ext = "mp4", preferredEngine = EngineId.YTDLP)
        val probe = ProbeResult(
            sourceUrl = parent.sourceUrl, siteId = "x",
            title = "一条混合帖子", author = "user", mediaItems = mediaItems,
        )
        var idSeq = 0
        val plan = MixedPostSplitter.split(probe, parent) { "child-${++idSeq}" }
        h.eq("混合帖子拆成 2 个子任务", 2, plan.subtasks.size)
        h.eq("确实拆分", true, plan.split)
        h.check("子任务共享 groupId", plan.subtasks.all { it.groupId == plan.groupId })
        h.check("子任务指回父任务", plan.subtasks.all { it.parentTaskId == parent.id })
        val imageSubtask = plan.subtasks.first { it.type == MediaKind.GALLERY }
        val videoSubtask = plan.subtasks.first { it.type == MediaKind.VIDEO }
        h.eq("图片子任务走原生图片提取器", EngineId.NATIVE_IMAGE, imageSubtask.engine)
        h.eq("视频子任务走 yt-dlp", EngineId.YTDLP, videoSubtask.engine)
        h.eq("图片子任务含 2 项", 2, imageSubtask.mediaItemCount)
        h.eq("视频子任务含 1 项", 1, videoSubtask.mediaItemCount)
        // 单项可单独重试：图片子任务下载中失败后可重试，视频子任务不受影响。
        val downloadingImage = TaskStateMachine.transition(imageSubtask, TaskStatus.DOWNLOADING).getOrThrow()
        val failedImage = TaskStateMachine.fail(downloadingImage, "NETWORK", "网络失败").getOrThrow()
        h.eq("图片子任务失败后状态 FAILED", TaskStatus.FAILED, failedImage.status)
        val retried = TaskStateMachine.retry(failedImage).getOrThrow()
        h.eq("图片子任务可单独重试回 QUEUED", TaskStatus.QUEUED, retried.status)
        h.eq("视频子任务仍为 QUEUED", TaskStatus.QUEUED, videoSubtask.status)

        // --- Instagram 轮播不完整标注 ---
        val ig = NativeImageExtractor.extractFromYtDlpJson(INSTAGRAM_CAROUSEL_JSON, "instagram")
        h.eq("Instagram 轮播提取到 3 张", 3, ig.extractedCount)
        h.eq("Instagram 轮播 totalCount=8", 8, ig.totalCount)
        h.check("Instagram 轮播标注不完整", ig.isIncomplete)
        h.check("不完整警告写明 8 张中的 3 张", ig.warnings.any { it.contains("8 张中的 3 张") })
        h.check("Instagram thumbnails 不标原图", ig.images.all { !it.isOriginal })
        h.check("Instagram thumbnails 标“缩略图”", ig.images.all { it.qualityLabel == "缩略图" })
        val igOverride = NativeImageExtractor.extractFromYtDlpJson(
            INSTAGRAM_CAROUSEL_JSON, "instagram", expectedTotalCount = 5,
        )
        h.eq("调用方传入的 expectedTotalCount 优先于 playlist_count", 5, igOverride.totalCount)
        h.check("expectedTotalCount=5 时仍不完整", igOverride.isIncomplete)

        // --- 缩略图不得标为原图 ---
        val thumbOnly = NativeImageExtractor.extractFromYtDlpJson(
            """{"id":"1","thumbnails":[{"url":"https://example.com/thumb.jpg","width":320,"height":240}]}""",
            "x",
        )
        h.eq("非 X CDN 的缩略图只提取 1 张", 1, thumbOnly.images.size)
        h.check("普通缩略图 isOriginal=false", !thumbOnly.images[0].isOriginal)
        h.eq("普通缩略图下标注分辨率", "320×240", thumbOnly.images[0].resolutionLabel)
        h.eq("普通缩略图 qualityLabel=缩略图", "缩略图", thumbOnly.images[0].qualityLabel)

        // --- 无视频且无 thumbnails：可读错误 ---
        val noMediaX = NativeImageExtractor.extractFromYtDlpJson("""{"id":"1","title":"纯文字推文"}""", "x")
        h.check("纯文字推文提取失败", !noMediaX.isSuccess)
        h.eq("纯文字推文报错文案", "该推文不包含可下载的图片或视频", noMediaX.failure?.message)
        val noMediaIg = NativeImageExtractor.extractFromYtDlpJson("""{"id":"1","title":"empty"}""", "instagram")
        h.eq("Instagram 空帖报错文案", "该帖子不包含可下载的图片或视频", noMediaIg.failure?.message)
        // 有视频无图片不是失败。
        val videoOnly = NativeImageExtractor.extractFromYtDlpJson(
            """{"id":"1","formats":[{"format_id":"18","ext":"mp4"}],"thumbnails":[]}""", "x",
        )
        h.check("纯视频帖提取成功（0 张图）", videoOnly.isSuccess && videoOnly.images.isEmpty())
        h.check("纯视频帖 hasVideo=true", videoOnly.hasVideo)
        h.check("纯视频帖警告说明仅有视频", videoOnly.warnings.any { it.contains("仅有视频") })
        // JSON 损坏 → 可读失败，不抛异常。
        val broken = NativeImageExtractor.extractFromYtDlpJson("{not json", "x")
        h.check("损坏的 JSON 返回失败而不是抛异常", !broken.isSuccess && broken.failure != null)

        // --- 直链图片判定 ---
        h.check("直链 jpg 判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.jpg"))
        h.check("直链 jpeg 判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.jpeg"))
        h.check("直链 png 判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.png"))
        h.check("直链 webp 判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.webp"))
        h.check("直链 gif 判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.gif"))
        h.check("直链 avif 判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.avif"))
        h.check("直链带 query 仍判定为图片", NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/photo.jpg?x=1&y=2"))
        h.check("直链 mp4 不是图片", !NativeImageExtractor.isDirectImageUrl("https://cdn.example.com/a/clip.mp4"))
        h.check("直链 html 不是图片", !NativeImageExtractor.isDirectImageUrl("https://example.com/page.html"))
        h.check("无后缀 + Content-Type image/png 判定为图片", NativeImageExtractor.isDirectImageUrl("https://example.com/img", "image/png"))
        h.check("无后缀 + Content-Type text/html 不是图片", !NativeImageExtractor.isDirectImageUrl("https://example.com/img", "text/html"))
        val direct = NativeImageExtractor.directImageItem("https://cdn.example.com/a/photo.png")
        h.check("直链图片 isOriginal=true（直链即原图）", direct?.isOriginal == true)
        h.eq("直链图片扩展名 png", "png", direct?.ext)
        h.check("非图片直链返回 null", NativeImageExtractor.directImageItem("https://example.com/clip.mp4") == null)

        // --- 下载请求模型（壳工程 OkHttp 执行用）---
        val requests = NativeImageExtractor.buildDownloadRequests(x4.images, "1234567890", "x")
        h.eq("4 张图生成 4 个下载请求", 4, requests.size)
        h.eq("文件名 001.jpg", "001.jpg", requests[0].fileName)
        h.eq("文件名 002.png", "002.png", requests[1].fileName)
        h.eq("去重键含站点/帖子/序号", "x/1234567890/1", requests[0].dedupKey)
        val unselected = x4.images.mapIndexed { i, img -> if (i == 0) img.copy(selected = false) else img }
        h.eq("未勾选的图片不生成下载请求", 3, NativeImageExtractor.buildDownloadRequests(unselected, "1234567890", "x").size)

        // --- 图集策略分支（alpha.15）：Pixiv 单作品/Danbooru 单帖放行，
        //     批量链接与整站延期站点仍延期 ---
        fun checkDeferred(url: String): M1GalleryCheck = M1GallerySupport.check(LinkRouter.route(url))
        val pixivSingle = checkDeferred("https://www.pixiv.net/artworks/12345678")
        h.check("Pixiv 单作品放行原生图集", pixivSingle is M1GalleryCheck.Supported)
        h.eq(
            "Pixiv 单作品引擎为 NATIVE_IMAGE",
            EngineId.NATIVE_IMAGE, (pixivSingle as M1GalleryCheck.Supported).engine,
        )
        val pixivBatch = checkDeferred("https://www.pixiv.net/users/12345")
        h.check("Pixiv 作者页（批量）走延期分支", pixivBatch is M1GalleryCheck.Deferred)
        val pixivNotice = (pixivBatch as M1GalleryCheck.Deferred).notice
        h.eq("Pixiv 批量提示文案", GallerySitePolicy.BATCH_DEFERRED_MESSAGE, pixivNotice.message)
        h.eq("Pixiv 复制链接为归一化链接", "https://www.pixiv.net/users/12345", pixivNotice.copyableUrl)
        h.eq("Pixiv 按钮文案为复制链接", "复制链接", pixivNotice.actionLabel)
        h.eq("Pixiv 站点名", "Pixiv", pixivNotice.siteDisplayName)
        h.check(
            "Danbooru 单帖放行原生图集",
            checkDeferred("https://danbooru.donmai.us/posts/1234567") is M1GalleryCheck.Supported,
        )
        h.check(
            "Danbooru pool（批量）走延期分支",
            checkDeferred("https://danbooru.donmai.us/pools/12345") is M1GalleryCheck.Deferred,
        )
        h.check(
            "DeviantArt 走延期分支",
            checkDeferred("https://www.deviantart.com/artist/art/title-1234567890") is M1GalleryCheck.Deferred,
        )
        h.check(
            "ArtStation 走延期分支",
            checkDeferred("https://www.artstation.com/artwork/abc123") is M1GalleryCheck.Deferred,
        )
        h.check(
            "MangaDex 走延期分支",
            checkDeferred("https://mangadex.org/chapter/abc-def") is M1GalleryCheck.Deferred,
        )
        h.check(
            "Reddit 图集走延期分支",
            checkDeferred("https://www.reddit.com/r/pics/comments/abc123/title/") is M1GalleryCheck.Deferred,
        )
        // 直链不受延期策略限制；X/Instagram 混合帖走原生提取器。
        val reddItDirect = checkDeferred("https://i.redd.it/abcdef123456.jpg")
        h.check("i.redd.it 直链图片仍支持（直链优先）", reddItDirect is M1GalleryCheck.Supported)
        h.eq(
            "i.redd.it 直链走原生图片提取器",
            EngineId.NATIVE_IMAGE, (reddItDirect as M1GalleryCheck.Supported).engine,
        )
        val xPost = checkDeferred("https://x.com/user/status/1234567890")
        h.check("X 混合帖走原生图片提取器", xPost is M1GalleryCheck.Supported)
        h.eq(
            "X 混合帖引擎为 NATIVE_IMAGE",
            EngineId.NATIVE_IMAGE, (xPost as M1GalleryCheck.Supported).engine,
        )
        h.check(
            "YouTube 视频不归本策略管",
            M1GallerySupport.check(LinkRouter.route("https://www.youtube.com/watch?v=abc")) is M1GalleryCheck.NotGallery,
        )
        // 拆分层防线：Pixiv 单作品正常建任务，作者页批量不建任务只给提示。
        val pixivParent = DownloadTask.newQueued(
            sourceUrl = "https://www.pixiv.net/artworks/12345678",
            normalizedUrl = "https://www.pixiv.net/artworks/12345678",
            engine = EngineId.NATIVE_IMAGE,
            type = MediaKind.GALLERY,
            siteId = "pixiv",
            title = "Pixiv 插画",
        )
        val pixivPlan = MixedPostSplitter.single(
            ProbeResult(
                sourceUrl = pixivParent.sourceUrl, siteId = "pixiv",
                title = "Pixiv 插画", author = null,
                mediaItems = listOf(
                    MediaItem(
                        id = "img-0", kind = MediaKind.GALLERY,
                        sourceRef = "https://i.pximg.net/img-original/img/x_p0.jpg",
                        ext = "jpg", preferredEngine = EngineId.NATIVE_IMAGE,
                    ),
                ),
            ),
            pixivParent,
        )
        h.eq("Pixiv 单作品建 1 个下载任务", 1, pixivPlan.subtasks.size)
        h.eq("Pixiv 单作品任务引擎为原生图片", EngineId.NATIVE_IMAGE, pixivPlan.subtasks[0].engine)
        val pixivBatchParent = DownloadTask.newQueued(
            sourceUrl = "https://www.pixiv.net/users/12345",
            normalizedUrl = "https://www.pixiv.net/users/12345",
            engine = EngineId.NATIVE_IMAGE,
            type = MediaKind.GALLERY,
            siteId = "pixiv",
            title = "Pixiv 作者页",
        )
        val pixivBatchPlan = MixedPostSplitter.single(
            ProbeResult(sourceUrl = pixivBatchParent.sourceUrl, siteId = "pixiv", title = "Pixiv 作者页", author = null),
            pixivBatchParent,
        )
        h.eq("Pixiv 作者页批量不建下载任务", 0, pixivBatchPlan.subtasks.size)
        h.check("Pixiv 批量提示说明单作品", pixivBatchPlan.warnings.any { it.contains("单个作品") })

        // --- NativeImageEngine.supports ---
        val nativeEngine = NativeImageEngine()
        h.check("原生引擎支持 X 帖子", nativeEngine.supports("https://x.com/user/status/1234567890"))
        h.check("原生引擎支持 Instagram 帖子", nativeEngine.supports("https://www.instagram.com/p/ABC123/"))
        h.check("原生引擎支持直链图片", nativeEngine.supports("https://cdn.example.com/a/photo.jpg"))
        h.check("原生引擎支持 Pixiv 单作品", nativeEngine.supports("https://www.pixiv.net/artworks/12345678"))
        h.check("原生引擎不支持 Pixiv 作者页批量", !nativeEngine.supports("https://www.pixiv.net/users/12345"))
        h.check("原生引擎支持 Danbooru 单帖", nativeEngine.supports("https://danbooru.donmai.us/posts/1234567"))
        h.check("原生引擎不支持 Danbooru 标签批量", !nativeEngine.supports("https://danbooru.donmai.us/posts?tags=landscape"))
        h.check("原生引擎不支持 YouTube 视频", !nativeEngine.supports("https://www.youtube.com/watch?v=abc"))
        h.eq("原生引擎无独立内核版本", "builtin", nativeEngine.version())
        h.check("原生引擎不走内核更新通道", !nativeEngine.checkForUpdate().updateAvailable)

        // --- GalleryDlEngine：M1 只留骨架，不声称支持 ---
        val galleryDl = com.tidedl.core.engine.GalleryDlEngine(installedVersion = "1.28.0")
        h.check("M1 gallery-dl 不声称支持 Pixiv", !galleryDl.supports("https://www.pixiv.net/artworks/123"))
        h.check("M1 gallery-dl 不声称支持混合帖子", !galleryDl.supports("https://x.com/u/status/1"))
        return h.report()
    }
}
