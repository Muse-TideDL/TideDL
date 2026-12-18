package com.tidedl.core.image

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.ErrorCode
import com.tidedl.core.naming.FilenameBudget
import com.tidedl.core.queue.DownloadIdentityExtractor

/**
 * M2-lite 图集策略测试（alpha.15）：Pixiv 单作品 + Danbooru 单帖。
 *
 * 注意：本文件所有 JSON fixture 均为**按已知接口形态构造的样本**
 * （Pixiv /ajax/illust[/pages]、Danbooru /posts/{id}.json 的字段形状），
 * 不是真实网络抓取——fixture 通过不等于真机站点验证通过，
 * 接口形态假设与不确定点见 GallerySitePolicy 文件头。
 */
object GallerySitePolicyTest {

    // ------------------------------------------------------------------
    // 构造 fixture：Pixiv
    // ------------------------------------------------------------------

    /** 多页插画（3 页）illust 响应。 */
    private val PIXIV_ILLUST_MULTI = """
        {"error":false,"message":"","body":{
          "illustId":"12345678","illustTitle":"夏日的海","userId":"98765",
          "userName":"米山舞","pageCount":3,"illustType":0,
          "width":2000,"height":1400,"xRestrict":0,
          "urls":{
            "mini":"https://i.pximg.net/c/48x48/img-master/img/2026/01/01/00/00/00/12345678_p0_square1200.jpg",
            "thumb":"https://i.pximg.net/c/250x250_80_a2/img-master/img/2026/01/01/00/00/00/12345678_p0_master1200.jpg",
            "small":"https://i.pximg.net/c/540x540_70/img-master/img/2026/01/01/00/00/00/12345678_p0_master1200.jpg",
            "regular":"https://i.pximg.net/img-master/img/2026/01/01/00/00/00/12345678_p0_master1200.jpg",
            "original":"https://i.pximg.net/img-original/img/2026/01/01/00/00/00/12345678_p0.png"
          }}}
    """.trimIndent()

    private val PIXIV_PAGES_MULTI = """
        {"error":false,"message":"","body":[
          {"urls":{"thumb_mini":"https://i.pximg.net/c/128x128/img-master/img/x/12345678_p0_square1200.jpg",
                   "small":"https://i.pximg.net/c/540x540_70/img-master/img/x/12345678_p0_master1200.jpg",
                   "regular":"https://i.pximg.net/img-master/img/x/12345678_p0_master1200.jpg",
                   "original":"https://i.pximg.net/img-original/img/x/12345678_p0.png"},
           "width":2000,"height":1400},
          {"urls":{"thumb_mini":"https://i.pximg.net/c/128x128/img-master/img/x/12345678_p1_square1200.jpg",
                   "small":"https://i.pximg.net/c/540x540_70/img-master/img/x/12345678_p1_master1200.jpg",
                   "regular":"https://i.pximg.net/img-master/img/x/12345678_p1_master1200.jpg",
                   "original":"https://i.pximg.net/img-original/img/x/12345678_p1.jpg"},
           "width":1800,"height":2400},
          {"urls":{"thumb_mini":"https://i.pximg.net/c/128x128/img-master/img/x/12345678_p2_square1200.jpg",
                   "small":"https://i.pximg.net/c/540x540_70/img-master/img/x/12345678_p2_master1200.jpg",
                   "regular":"https://i.pximg.net/img-master/img/x/12345678_p2_master1200.jpg",
                   "original":"https://i.pximg.net/img-original/img/x/12345678_p2.jpg"},
           "width":1600,"height":1600}
        ]}
    """.trimIndent()

    /** 单页漫画（illustType=1、pageCount=1）。 */
    private val PIXIV_ILLUST_SINGLE = """
        {"error":false,"message":"","body":{
          "illustId":"22222222","illustTitle":"","userId":"111",
          "userName":"作者甲","pageCount":1,"illustType":1,
          "width":1200,"height":900,"xRestrict":1,
          "urls":{"regular":"https://i.pximg.net/img-master/img/y/22222222_p0_master1200.jpg",
                  "original":"https://i.pximg.net/img-original/img/y/22222222_p0.jpg"}}}
    """.trimIndent()

    private val PIXIV_PAGES_SINGLE = """
        {"error":false,"message":"","body":[
          {"urls":{"regular":"https://i.pximg.net/img-master/img/y/22222222_p0_master1200.jpg",
                   "original":"https://i.pximg.net/img-original/img/y/22222222_p0.jpg"},
           "width":1200,"height":900}]}
    """.trimIndent()

    private val PIXIV_ILLUST_UGOIRA = """
        {"error":false,"message":"","body":{
          "illustId":"33333333","illustTitle":"动图作品","userId":"222",
          "userName":"作者乙","pageCount":1,"illustType":2,
          "width":800,"height":600,"xRestrict":0,
          "urls":{"original":"https://i.pximg.net/img-original/img/z/33333333_ugoira0.jpg"}}}
    """.trimIndent()

    // ------------------------------------------------------------------
    // 构造 fixture：Danbooru
    // ------------------------------------------------------------------

    private val DANBOORU_POST = """
        {"id":7654321,"created_at":"2026-01-01T00:00:00.000+09:00",
         "uploader_id":4242,"score":100,"source":"https://www.pixiv.net/artworks/12345678",
         "md5":"0123456789abcdef0123456789abcdef","rating":"g",
         "image_width":3000,"image_height":2000,
         "tag_string":"landscape original","tag_string_general":"landscape original",
         "tag_string_character":"","tag_string_copyright":"",
         "tag_string_artist":"some_artist second_artist","tag_string_meta":"",
         "file_ext":"png","file_size":4567890,
         "preview_file_url":"https://cdn.donmai.us/preview/01/23/0123456789abcdef.jpg",
         "large_file_url":"https://cdn.donmai.us/sample/01/23/sample-0123456789abcdef.jpg",
         "file_url":"https://cdn.donmai.us/original/01/23/0123456789abcdef.png",
         "is_deleted":false,"is_banned":false,"is_pending":false,
         "has_children":false,"parent_id":null,"pixiv_id":12345678}
    """.trimIndent()

    fun runAll(): TestReport {
        val h = TestHarness("GallerySitePolicyTest")
        urlTests(h)
        apiUrlAndIdentityTests(h)
        pixivParseTests(h)
        pixivErrorTests(h)
        danbooruParseTests(h)
        httpStatusTests(h)
        refererTests(h)
        filenameTests(h)
        return h.report()
    }

    // ------------------------------------------------------------------
    private fun urlTests(h: TestHarness) {
        fun single(url: String) = GallerySitePolicy.classify(url) as? GalleryLink.SingleWork

        // Pixiv 单作品变体
        h.eq("pixiv artworks 单作品", "12345678", single("https://www.pixiv.net/artworks/12345678")?.postId)
        h.eq("pixiv 无 www 单作品", "12345678", single("https://pixiv.net/artworks/12345678")?.postId)
        h.eq("pixiv 语言前缀单作品", "12345678", single("https://www.pixiv.net/en/artworks/12345678")?.postId)
        h.eq("pixiv 带 query 单作品", "12345678", single("https://www.pixiv.net/artworks/12345678?from=share")?.postId)
        h.eq(
            "pixiv 旧式 member_illust 单作品",
            "12345678",
            single("https://www.pixiv.net/member_illust.php?mode=medium&illust_id=12345678")?.postId,
        )
        h.eq(
            "pixiv 规范链接",
            "https://www.pixiv.net/artworks/12345678",
            single("https://www.pixiv.net/member_illust.php?illust_id=12345678")?.canonicalUrl,
        )
        h.eq("pixiv 站点识别", GallerySite.PIXIV, single("https://www.pixiv.net/artworks/1")?.site)

        // Pixiv 批量延期
        for (url in listOf(
            "https://www.pixiv.net/users/12345",
            "https://www.pixiv.net/users/12345/illustrations",
            "https://www.pixiv.net/users/12345/bookmarks/artworks",
            "https://www.pixiv.net/tags/%E5%A4%8F/artworks",
            "https://www.pixiv.net/bookmark.php?id=12345",
            "https://www.pixiv.net/ranking.php?mode=daily",
            "https://www.pixiv.net/search.php?s_mode=s_tag&word=test",
            "https://www.pixiv.net/discovery",
            "https://www.pixiv.net/",
        )) {
            h.check("pixiv 批量延期 [$url]", GallerySitePolicy.classify(url) is GalleryLink.DeferredBatch)
        }
        h.check(
            "pixiv 小说不支持",
            GallerySitePolicy.classify("https://www.pixiv.net/novel/show.php?id=12345") is GalleryLink.Unsupported,
        )
        h.check(
            "pixiv artworks 非数字 ID 不支持",
            GallerySitePolicy.classify("https://www.pixiv.net/artworks/abc") is GalleryLink.Unsupported,
        )
        h.check(
            "pixiv 旧式缺 illust_id 不支持",
            GallerySitePolicy.classify("https://www.pixiv.net/member_illust.php?mode=medium") is GalleryLink.Unsupported,
        )

        // Danbooru 单帖变体
        h.eq("danbooru posts 单帖", "7654321", single("https://danbooru.donmai.us/posts/7654321")?.postId)
        h.eq(
            "danbooru 带 query 单帖",
            "7654321",
            single("https://danbooru.donmai.us/posts/7654321?q=landscape")?.postId,
        )
        h.eq(
            "danbooru 粘贴 .json 链接也认单帖",
            "7654321",
            single("https://danbooru.donmai.us/posts/7654321.json")?.postId,
        )
        h.eq(
            "danbooru 规范链接",
            "https://danbooru.donmai.us/posts/7654321",
            single("https://danbooru.donmai.us/posts/7654321?q=x")?.canonicalUrl,
        )
        for (url in listOf(
            "https://danbooru.donmai.us/posts?tags=landscape",
            "https://danbooru.donmai.us/posts",
            "https://danbooru.donmai.us/pools/12345",
            "https://danbooru.donmai.us/tags",
            "https://danbooru.donmai.us/artists/123",
            "https://danbooru.donmai.us/users/123",
            "https://danbooru.donmai.us/favorites",
        )) {
            h.check("danbooru 批量延期 [$url]", GallerySitePolicy.classify(url) is GalleryLink.DeferredBatch)
        }
        h.check(
            "danbooru posts 非数字 ID 不支持",
            GallerySitePolicy.classify("https://danbooru.donmai.us/posts/abc") is GalleryLink.Unsupported,
        )

        // 非图站
        h.check(
            "x 链接非图站",
            GallerySitePolicy.classify("https://x.com/user/status/123") is GalleryLink.NotGallerySite,
        )
        h.check(
            "仿冒 pixiv 域非图站",
            GallerySitePolicy.classify("https://pixiv.net.evil.com/artworks/123") is GalleryLink.NotGallerySite,
        )
        h.check(
            "非法输入非图站",
            GallerySitePolicy.classify("not a url") is GalleryLink.NotGallerySite,
        )
    }

    // ------------------------------------------------------------------
    private fun apiUrlAndIdentityTests(h: TestHarness) {
        h.eq(
            "pixiv illust API",
            "https://www.pixiv.net/ajax/illust/12345678",
            GallerySitePolicy.pixivIllustApiUrl("12345678"),
        )
        h.eq(
            "pixiv pages API",
            "https://www.pixiv.net/ajax/illust/12345678/pages",
            GallerySitePolicy.pixivPagesApiUrl("12345678"),
        )
        h.eq(
            "danbooru post API",
            "https://danbooru.donmai.us/posts/7654321.json",
            GallerySitePolicy.danbooruPostApiUrl("7654321"),
        )
        h.eq("非法 ID 不构建 API", null, GallerySitePolicy.pixivIllustApiUrl("12a34"))
        h.eq("空 ID 不构建 API", null, GallerySitePolicy.danbooruPostApiUrl(""))

        // 重复检查身份：变体链接同一身份，批量无身份。
        val id1 = GallerySitePolicy.identityForUrl("https://www.pixiv.net/artworks/12345678")
        val id2 = GallerySitePolicy.identityForUrl(
            "https://www.pixiv.net/member_illust.php?mode=medium&illust_id=12345678",
        )
        val id3 = GallerySitePolicy.identityForUrl("https://www.pixiv.net/en/artworks/12345678?from=share")
        h.eq("pixiv 身份 siteId", "pixiv", id1?.siteId)
        h.eq("pixiv 旧式链接与规范链接同一身份", id1, id2)
        h.eq("pixiv 语言前缀与规范链接同一身份", id1, id3)
        h.eq("pixiv 去重键", "pixiv/12345678", id1?.dedupKey)
        h.eq(
            "danbooru 身份",
            GalleryPostIdentity("danbooru", "7654321"),
            GallerySitePolicy.identityForUrl("https://danbooru.donmai.us/posts/7654321?q=x"),
        )
        h.eq("pixiv 作者页无帖子身份", null, GallerySitePolicy.identityForUrl("https://www.pixiv.net/users/12345"))
        h.eq("danbooru pool 无帖子身份", null, GallerySitePolicy.identityForUrl("https://danbooru.donmai.us/pools/1"))

        // DownloadGuards 身份提取入口
        h.eq(
            "DownloadIdentityExtractor pixiv 旧式",
            "pixiv" to "12345678",
            DownloadIdentityExtractor.sitePostIdForUrl(
                "https://www.pixiv.net/member_illust.php?illust_id=12345678",
            ),
        )
        h.eq(
            "DownloadIdentityExtractor danbooru 单帖",
            "danbooru" to "7654321",
            DownloadIdentityExtractor.sitePostIdForUrl("https://danbooru.donmai.us/posts/7654321"),
        )
        h.eq(
            "DownloadIdentityExtractor pixiv 批量为 null",
            null,
            DownloadIdentityExtractor.sitePostIdForUrl("https://www.pixiv.net/users/12345"),
        )
        h.eq(
            "DownloadIdentityExtractor x 帖子走路由",
            "x" to "1234567890",
            DownloadIdentityExtractor.sitePostIdForUrl("https://x.com/user/status/1234567890"),
        )
    }

    // ------------------------------------------------------------------
    private fun pixivParseTests(h: TestHarness) {
        // 多页：两阶段 + 便捷组合
        val illust = GallerySitePolicy.parsePixivIllust(PIXIV_ILLUST_MULTI, "12345678")
        h.check("pixiv illust 解析成功", illust is PixivIllustResult.Success)
        val meta = (illust as PixivIllustResult.Success).meta
        h.eq("pixiv 标题", "夏日的海", meta.title)
        h.eq("pixiv 作者", "米山舞", meta.author)
        h.eq("pixiv 作者 ID", "98765", meta.authorId)
        h.eq("pixiv 页数", 3, meta.pageCount)
        h.eq("pixiv illustType 插画", 0, meta.illustType)

        val workResult = GallerySitePolicy.parsePixivWork(PIXIV_ILLUST_MULTI, PIXIV_PAGES_MULTI, "12345678")
        h.check("pixiv 多页解析成功", workResult is GalleryParseResult.Success)
        val work = (workResult as GalleryParseResult.Success).work
        h.eq("pixiv 作品标题", "夏日的海", work.title)
        h.eq("pixiv 作品作者", "米山舞", work.author)
        h.eq("pixiv 图片数", 3, work.images.size)
        h.eq("pixiv 总页数", 3, work.totalCount)
        h.check("pixiv 多页无警告", work.warnings.isEmpty())
        h.eq(
            "pixiv p0 原图 URL",
            "https://i.pximg.net/img-original/img/x/12345678_p0.png",
            work.images[0].url,
        )
        h.eq(
            "pixiv p0 预览 URL 为 regular",
            "https://i.pximg.net/img-master/img/x/12345678_p0_master1200.jpg",
            work.images[0].previewUrl,
        )
        h.check("pixiv 图片均为原图", work.images.all { it.isOriginal })
        h.eq("pixiv p0 扩展名 png", "png", work.images[0].ext)
        h.eq("pixiv p1 扩展名 jpg", "jpg", work.images[1].ext)
        h.eq("pixiv p1 宽", 1800, work.images[1].width)
        h.eq("pixiv p1 高", 2400, work.images[1].height)
        h.eq("pixiv 图片 siteId", "pixiv", work.images[0].siteId)
        h.eq("pixiv 序号 0 起", listOf(0, 1, 2), work.images.map { it.index })

        // 单页漫画 + 空标题兜底 + xRestrict 记录不拦截
        val single = GallerySitePolicy.parsePixivWork(PIXIV_ILLUST_SINGLE, PIXIV_PAGES_SINGLE, "22222222")
        h.check("pixiv 单页解析成功", single is GalleryParseResult.Success)
        val singleWork = (single as GalleryParseResult.Success).work
        h.eq("pixiv 空标题兜底", "无标题作品", singleWork.title)
        h.eq("pixiv 单页图片数", 1, singleWork.images.size)
        val singleMeta = (GallerySitePolicy.parsePixivIllust(PIXIV_ILLUST_SINGLE)
            as PixivIllustResult.Success).meta
        h.eq("pixiv xRestrict 记录", 1, singleMeta.xRestrict)
        h.eq("pixiv 漫画 illustType", 1, singleMeta.illustType)

        // illust-only 兜底：单页成功、多页失败
        val illustOnly = GallerySitePolicy.pixivWorkFromIllustOnly(singleMeta)
        h.check("pixiv 单页 illust-only 兜底成功", illustOnly is GalleryParseResult.Success)
        h.eq(
            "pixiv illust-only 原图",
            "https://i.pximg.net/img-original/img/y/22222222_p0.jpg",
            (illustOnly as GalleryParseResult.Success).work.images[0].url,
        )
        h.check(
            "pixiv 多页 illust-only 不猜分页",
            GallerySitePolicy.pixivWorkFromIllustOnly(meta) is GalleryParseResult.Failure,
        )

        // pages 张数与 pageCount 不符：成功但警告不完整
        val shortPages = GallerySitePolicy.parsePixivPages(PIXIV_PAGES_SINGLE, meta)
        h.check("pixiv pages 张数不符仍成功", shortPages is GalleryParseResult.Success)
        val shortWork = (shortPages as GalleryParseResult.Success).work
        h.check("pixiv pages 不完整标记", shortWork.isIncomplete)
        h.check("pixiv pages 不完整警告", shortWork.warnings.any { it.contains("3 页") })
    }

    // ------------------------------------------------------------------
    private fun pixivErrorTests(h: TestHarness) {
        fun failureOf(result: PixivIllustResult): GalleryFailure? =
            (result as? PixivIllustResult.Failure)?.failure
        fun failureOf(result: GalleryParseResult): GalleryFailure? =
            (result as? GalleryParseResult.Failure)?.failure

        // ugoira
        val ugoira = failureOf(GallerySitePolicy.parsePixivIllust(PIXIV_ILLUST_UGOIRA, "33333333"))
        h.eq("ugoira 分类", GalleryErrorKind.UGOIRA_UNSUPPORTED, ugoira?.kind)
        h.eq("ugoira 错误码", ErrorCode.UNSUPPORTED_URL, ugoira?.code)
        h.check("ugoira 文案人话", ugoira?.message?.contains("动图") == true)

        // 登录墙：error:true + 登录形态 message（日文构造样本）
        val login = failureOf(
            GallerySitePolicy.parsePixivIllust(
                """{"error":true,"message":"ログインが必要です","body":[]}""", "12345678",
            ),
        )
        h.eq("pixiv 登录墙分类", GalleryErrorKind.LOGIN_REQUIRED, login?.kind)
        h.eq("pixiv 登录墙错误码", ErrorCode.NEED_LOGIN, login?.code)
        h.check("pixiv 登录墙可重试", login?.recoverable == true)

        // 已删除/不存在（日文构造样本）
        val deleted = failureOf(
            GallerySitePolicy.parsePixivIllust(
                """{"error":true,"message":"該当作品は削除されたか、存在しない作品IDです。","body":[]}""",
                "12345678",
            ),
        )
        h.eq("pixiv 已删分类", GalleryErrorKind.NOT_FOUND_OR_DELETED, deleted?.kind)
        h.eq("pixiv 已删错误码", ErrorCode.NOT_FOUND, deleted?.code)

        // 未知 error message：接口异常 + 保留原文
        val unknown = failureOf(
            GallerySitePolicy.parsePixivIllust(
                """{"error":true,"message":"something unexpected happened","body":[]}""", "12345678",
            ),
        )
        h.eq("pixiv 未知错误判接口异常", GalleryErrorKind.API_CHANGED, unknown?.kind)
        h.eq("pixiv 未知错误保留原文", "something unexpected happened", unknown?.detail)

        // 接口变更形态：非 JSON / 缺字段 / ID 不符 / 未知 illustType
        h.eq(
            "pixiv 非 JSON 判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(GallerySitePolicy.parsePixivIllust("<html>error</html>"))?.kind,
        )
        h.eq(
            "pixiv 缺 pageCount 判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(
                GallerySitePolicy.parsePixivIllust(
                    """{"error":false,"message":"","body":{"illustId":"1","illustTitle":"t","userName":"a","illustType":0}}""",
                ),
            )?.kind,
        )
        h.eq(
            "pixiv ID 不符判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(GallerySitePolicy.parsePixivIllust(PIXIV_ILLUST_MULTI, "99999999"))?.kind,
        )
        h.eq(
            "pixiv 未知 illustType 判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(
                GallerySitePolicy.parsePixivIllust(
                    PIXIV_ILLUST_SINGLE.replace("\"illustType\":1", "\"illustType\":9"),
                ),
            )?.kind,
        )

        // pages 缺 original 但有 regular：登录墙，不拿缩略图冒充原图
        val meta = (GallerySitePolicy.parsePixivIllust(PIXIV_ILLUST_SINGLE)
            as PixivIllustResult.Success).meta
        val noOriginal = failureOf(
            GallerySitePolicy.parsePixivPages(
                """{"error":false,"message":"","body":[
                     {"urls":{"regular":"https://i.pximg.net/img-master/img/y/x_master1200.jpg"},
                      "width":1200,"height":900}]}""",
                meta,
            ),
        )
        h.eq("pixiv pages 缺原图判登录墙", GalleryErrorKind.LOGIN_REQUIRED, noOriginal?.kind)
        h.eq(
            "pixiv pages 空数组判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(GallerySitePolicy.parsePixivPages("""{"error":false,"message":"","body":[]}""", meta))?.kind,
        )
    }

    // ------------------------------------------------------------------
    private fun danbooruParseTests(h: TestHarness) {
        fun failureOf(result: GalleryParseResult): GalleryFailure? =
            (result as? GalleryParseResult.Failure)?.failure

        val result = GallerySitePolicy.parseDanbooruPost(DANBOORU_POST, "7654321")
        h.check("danbooru 解析成功", result is GalleryParseResult.Success)
        val work = (result as GalleryParseResult.Success).work
        h.eq("danbooru 标题含帖子 ID", "Danbooru 帖子 7654321", work.title)
        h.eq("danbooru 作者标签转可读名", "some artist、second artist", work.author)
        h.eq("danbooru 图片数", 1, work.images.size)
        h.eq(
            "danbooru 原图 URL 为 file_url",
            "https://cdn.donmai.us/original/01/23/0123456789abcdef.png",
            work.images[0].url,
        )
        h.eq(
            "danbooru 预览 URL 为 large_file_url",
            "https://cdn.donmai.us/sample/01/23/sample-0123456789abcdef.jpg",
            work.images[0].previewUrl,
        )
        h.check("danbooru 图片为原图", work.images[0].isOriginal)
        h.eq("danbooru 扩展名", "png", work.images[0].ext)
        h.eq("danbooru 宽", 3000, work.images[0].width)
        h.eq("danbooru 高", 2000, work.images[0].height)
        h.eq("danbooru 文件大小", 4567890L, work.images[0].fileSizeBytes)
        h.eq("danbooru siteId", "danbooru", work.siteId)

        // file_url 空/缺失：登录墙
        h.eq(
            "danbooru file_url 空判登录墙",
            GalleryErrorKind.LOGIN_REQUIRED,
            failureOf(
                GallerySitePolicy.parseDanbooruPost(
                    DANBOORU_POST.replace(
                        "\"file_url\":\"https://cdn.donmai.us/original/01/23/0123456789abcdef.png\"",
                        "\"file_url\":null",
                    ),
                ),
            )?.kind,
        )
        // 已删除 / 被封禁
        h.eq(
            "danbooru is_deleted 判已删",
            GalleryErrorKind.NOT_FOUND_OR_DELETED,
            failureOf(
                GallerySitePolicy.parseDanbooruPost(
                    DANBOORU_POST.replace("\"is_deleted\":false", "\"is_deleted\":true"),
                ),
            )?.kind,
        )
        h.eq(
            "danbooru is_banned 判无权限",
            GalleryErrorKind.LOGIN_REQUIRED,
            failureOf(
                GallerySitePolicy.parseDanbooruPost(
                    DANBOORU_POST.replace("\"is_banned\":false", "\"is_banned\":true"),
                ),
            )?.kind,
        )
        // 视频 / zip 动图：不支持媒体
        val video = failureOf(
            GallerySitePolicy.parseDanbooruPost(
                DANBOORU_POST.replace("\"file_ext\":\"png\"", "\"file_ext\":\"mp4\""),
            ),
        )
        h.eq("danbooru 视频判不支持媒体", GalleryErrorKind.UNSUPPORTED_MEDIA, video?.kind)
        h.check("danbooru 视频文案", video?.message?.contains("视频") == true)
        h.eq(
            "danbooru zip 动图判不支持媒体",
            GalleryErrorKind.UNSUPPORTED_MEDIA,
            failureOf(
                GallerySitePolicy.parseDanbooruPost(
                    DANBOORU_POST.replace("\"file_ext\":\"png\"", "\"file_ext\":\"zip\""),
                ),
            )?.kind,
        )
        // success:false 错误形态 / ID 不符 / 非 JSON
        h.eq(
            "danbooru success:false 不存在分类",
            GalleryErrorKind.NOT_FOUND_OR_DELETED,
            failureOf(
                GallerySitePolicy.parseDanbooruPost(
                    """{"success":false,"error":"ActiveRecord::RecordNotFound","message":"That record was not found."}""",
                ),
            )?.kind,
        )
        h.eq(
            "danbooru ID 不符判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(GallerySitePolicy.parseDanbooruPost(DANBOORU_POST, "1111111"))?.kind,
        )
        h.eq(
            "danbooru 非 JSON 判接口异常",
            GalleryErrorKind.API_CHANGED,
            failureOf(GallerySitePolicy.parseDanbooruPost("not json"))?.kind,
        )
        // 待审核/子帖警告 + 作者标签为空兜底
        val pending = GallerySitePolicy.parseDanbooruPost(
            DANBOORU_POST
                .replace("\"is_pending\":false", "\"is_pending\":true")
                .replace("\"has_children\":false", "\"has_children\":true")
                .replace("\"tag_string_artist\":\"some_artist second_artist\"", "\"tag_string_artist\":\"\""),
        )
        h.check("danbooru 待审核仍解析成功", pending is GalleryParseResult.Success)
        val pendingWork = (pending as GalleryParseResult.Success).work
        h.eq("danbooru 无作者标签兜底", "未知作者", pendingWork.author)
        h.eq("danbooru 待审核+子帖两条警告", 2, pendingWork.warnings.size)
    }

    // ------------------------------------------------------------------
    private fun httpStatusTests(h: TestHarness) {
        h.eq("HTTP 200 不判失败", null, GallerySitePolicy.classifyHttpStatus(GallerySite.PIXIV, 200))
        h.eq(
            "HTTP 403 判登录墙",
            GalleryErrorKind.LOGIN_REQUIRED,
            GallerySitePolicy.classifyHttpStatus(GallerySite.PIXIV, 403)?.kind,
        )
        h.eq(
            "HTTP 401 判登录墙",
            GalleryErrorKind.LOGIN_REQUIRED,
            GallerySitePolicy.classifyHttpStatus(GallerySite.DANBOORU, 401)?.kind,
        )
        h.eq(
            "HTTP 404 判不存在",
            GalleryErrorKind.NOT_FOUND_OR_DELETED,
            GallerySitePolicy.classifyHttpStatus(GallerySite.DANBOORU, 404)?.kind,
        )
        val rateLimited = GallerySitePolicy.classifyHttpStatus(GallerySite.PIXIV, 429)
        h.eq("HTTP 429 判网络类", GalleryErrorKind.NETWORK, rateLimited?.kind)
        h.check("HTTP 429 文案含稍后再试", rateLimited?.message?.contains("稍后再试") == true)
        h.eq(
            "HTTP 503 判网络失败",
            GalleryErrorKind.NETWORK,
            GallerySitePolicy.classifyHttpStatus(GallerySite.PIXIV, 503)?.kind,
        )
        h.eq(
            "HTTP 400 判接口异常",
            GalleryErrorKind.API_CHANGED,
            GallerySitePolicy.classifyHttpStatus(GallerySite.DANBOORU, 400)?.kind,
        )
        h.eq(
            "无状态码连接失败判网络",
            GalleryErrorKind.NETWORK,
            GallerySitePolicy.networkFailure(GallerySite.PIXIV).kind,
        )
    }

    // ------------------------------------------------------------------
    private fun refererTests(h: TestHarness) {
        h.check(
            "i.pximg.net 需要 Referer",
            GallerySitePolicy.needsPixivReferer(
                "https://i.pximg.net/img-original/img/x/12345678_p0.png",
            ),
        )
        h.check(
            "pximg 子域需要 Referer",
            GallerySitePolicy.needsPixivReferer("https://s.pximg.net/common/images/x.png"),
        )
        h.eq(
            "Referer 值",
            "https://www.pixiv.net/",
            GallerySitePolicy.refererFor("https://i.pximg.net/img-master/img/x/y.jpg"),
        )
        h.eq(
            "pximg 请求头含 Referer",
            mapOf("Referer" to "https://www.pixiv.net/"),
            GallerySitePolicy.headersForImageUrl("https://i.pximg.net/img-original/img/x/y.png"),
        )
        h.check(
            "danbooru CDN 不加 Referer",
            !GallerySitePolicy.needsPixivReferer("https://cdn.donmai.us/original/01/23/x.png"),
        )
        h.eq(
            "非 pximg 请求头为空",
            emptyMap<String, String>(),
            GallerySitePolicy.headersForImageUrl("https://cdn.donmai.us/original/01/23/x.png"),
        )
        h.check(
            "仿冒域 i.pximg.net.evil.com 不命中",
            !GallerySitePolicy.needsPixivReferer("https://i.pximg.net.evil.com/x.png"),
        )
        h.check(
            "仿冒域 evilpximg.net 不命中",
            !GallerySitePolicy.needsPixivReferer("https://evilpximg.net/x.png"),
        )
        h.check(
            "userinfo 仿冒不命中",
            !GallerySitePolicy.needsPixivReferer("https://i.pximg.net@evil.com/x.png"),
        )
        h.check(
            "非法 URL 不加 Referer",
            !GallerySitePolicy.needsPixivReferer("not a url"),
        )
    }

    // ------------------------------------------------------------------
    private fun filenameTests(h: TestHarness) {
        h.eq(
            "文件名标题-作者-序号",
            "夏日的海 - 米山舞 - 001.png",
            GallerySitePolicy.buildFileName("夏日的海", "米山舞", 1, "png"),
        )
        h.eq(
            "文件名序号补零",
            "夏日的海 - 米山舞 - 012.jpg",
            GallerySitePolicy.buildFileName("夏日的海", "米山舞", 12, "jpg"),
        )
        h.eq(
            "文件名非法字符清理",
            "a_b_c - 作者 - 001.jpg",
            GallerySitePolicy.buildFileName("a/b:c", "作者", 1, "jpg"),
        )
        h.eq(
            "文件名空标题作者兜底",
            "无标题作品 - 未知作者 - 001.jpg",
            GallerySitePolicy.buildFileName("", null, 1, null),
        )
        // 长中文标题+作者：整段字节预算内、序号与扩展名完整。
        val longName = GallerySitePolicy.buildFileName(
            title = "夏".repeat(100),
            author = "作".repeat(50),
            index = 3,
            ext = "png",
        )
        h.check(
            "长中文文件名在字节预算内",
            FilenameBudget.utf8Bytes(longName) <= FilenameBudget.MAX_SEGMENT_BYTES,
        )
        h.check("长中文文件名保留序号扩展名", longName.endsWith(" - 003.png"))
        h.check("长中文文件名截断带省略号", longName.contains("…"))
        // 长 ASCII 标题同样受预算约束。
        val longAscii = GallerySitePolicy.buildFileName("a".repeat(300), "author", 1, "jpg")
        h.check(
            "长 ASCII 文件名在字节预算内",
            FilenameBudget.utf8Bytes(longAscii) <= FilenameBudget.MAX_SEGMENT_BYTES,
        )

        // 作品 → 下载请求：文件名/去重键/勾选过滤
        val work = (GallerySitePolicy.parsePixivWork(PIXIV_ILLUST_MULTI, PIXIV_PAGES_MULTI)
            as GalleryParseResult.Success).work
        val requests = GallerySitePolicy.buildDownloadRequests(work)
        h.eq("下载请求数", 3, requests.size)
        h.eq("下载请求文件名", "夏日的海 - 米山舞 - 001.png", requests[0].fileName)
        h.eq("下载请求去重键", "pixiv/12345678/1", requests[0].dedupKey)
        h.eq("下载请求 siteId", "pixiv", requests[0].siteId)
        h.eq("下载请求 postId", "12345678", requests[0].postId)
        val partial = work.copy(
            images = work.images.mapIndexed { i, img ->
                if (i == 0) img.copy(selected = false) else img
            },
        )
        h.eq(
            "未勾选图片不生成下载请求",
            2,
            GallerySitePolicy.buildDownloadRequests(partial).size,
        )
        h.eq(
            "selectedOnly=false 含未勾选",
            3,
            GallerySitePolicy.buildDownloadRequests(partial, selectedOnly = false).size,
        )

        // ImageItem.previewUrl 追加字段兼容：旧构造方式默认 null。
        val legacy = ImageItem(index = 0, url = "https://example.com/a.jpg", isOriginal = true)
        h.eq("ImageItem previewUrl 默认 null", null, legacy.previewUrl)
    }
}
