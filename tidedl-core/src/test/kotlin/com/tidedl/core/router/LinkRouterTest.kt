package com.tidedl.core.router

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * LinkRouter 单元测试思路（纯 Kotlin，无框架）：
 * - 每个用例是一条真实形态的链接 + 期望分类/引擎/帖子 ID，
 *   覆盖计划书点名的全部主流站 + 直链 + 短链 + 非法输入。
 * - 新增站点/路径规则时，先在这里加用例（红），再改 LinkRouter（绿）。
 * - 置信度只做抽查：路径命中应为 HIGH，仅域名命中为 MEDIUM。
 * 运行：./run_tests.sh（或直接跑 TestMain）。
 */
object LinkRouterTest {

    private data class Case(
        val url: String,
        val kind: MediaKind,
        val engine: EngineKind,
        val postId: String? = null,
        val needsResolve: Boolean = false,
    )

    private val CASES = listOf(
        // YouTube
        Case("https://www.youtube.com/watch?v=dQw4w9WgXcQ", MediaKind.VIDEO, EngineKind.YTDLP, "dQw4w9WgXcQ"),
        Case("https://youtu.be/dQw4w9WgXcQ", MediaKind.VIDEO, EngineKind.YTDLP, "dQw4w9WgXcQ"),
        Case("https://www.youtube.com/shorts/abc123XYZ", MediaKind.VIDEO, EngineKind.YTDLP, "abc123XYZ"),
        Case("https://www.youtube.com/live/liveId99", MediaKind.VIDEO, EngineKind.YTDLP, "liveId99"),
        Case("https://www.youtube.com/watch?v=abc&list=PL123456", MediaKind.PLAYLIST, EngineKind.YTDLP, "PL123456"),
        Case("https://www.youtube.com/playlist?list=PL123456", MediaKind.PLAYLIST, EngineKind.YTDLP, "PL123456"),
        Case("https://www.youtube.com/@SomeChannel", MediaKind.PLAYLIST, EngineKind.YTDLP, "@SomeChannel"),
        Case("https://music.youtube.com/watch?v=track01", MediaKind.AUDIO, EngineKind.YTDLP, "track01"),
        // Bilibili
        Case("https://www.bilibili.com/video/BV1xx411c7mD", MediaKind.VIDEO, EngineKind.YTDLP, "BV1xx411c7mD"),
        Case("https://www.bilibili.com/bangumi/play/ep12345", MediaKind.VIDEO, EngineKind.YTDLP, null),
        Case("https://live.bilibili.com/123456", MediaKind.VIDEO, EngineKind.YTDLP, "123456"),
        Case("https://www.bilibili.com/audio/au123456", MediaKind.AUDIO, EngineKind.YTDLP, "au123456"),
        Case("https://www.bilibili.com/read/cv123456", MediaKind.UNSUPPORTED, EngineKind.NONE, null),
        // TikTok / X / Instagram
        Case("https://www.tiktok.com/@user/video/7123456789", MediaKind.VIDEO, EngineKind.YTDLP, "7123456789"),
        Case("https://www.tiktok.com/@someuser", MediaKind.PLAYLIST, EngineKind.YTDLP, "@someuser"),
        Case("https://vm.tiktok.com/AbCdEfG/", MediaKind.UNSUPPORTED, EngineKind.NONE, null, needsResolve = true),
        Case("https://x.com/someuser/status/1234567890123456789", MediaKind.MIXED_POST, EngineKind.BOTH, "1234567890123456789"),
        Case("https://twitter.com/someuser/status/123456789", MediaKind.MIXED_POST, EngineKind.BOTH, "123456789"),
        Case("https://x.com/someuser", MediaKind.PLAYLIST, EngineKind.BOTH, "someuser"),
        Case("https://www.instagram.com/p/AbCdEfGhIjK/", MediaKind.MIXED_POST, EngineKind.BOTH, "AbCdEfGhIjK"),
        Case("https://www.instagram.com/reel/AbCdEfGhIjK/", MediaKind.VIDEO, EngineKind.YTDLP, "AbCdEfGhIjK"),
        Case("https://www.instagram.com/someuser/", MediaKind.GALLERY, EngineKind.GALLERYDL, "someuser"),
        // Pixiv / Reddit / Vimeo
        Case("https://www.pixiv.net/artworks/12345678", MediaKind.GALLERY, EngineKind.GALLERYDL, "12345678"),
        Case("https://www.pixiv.net/users/12345", MediaKind.PLAYLIST, EngineKind.GALLERYDL, null),
        Case("https://www.pixiv.net/en/artworks/12345678", MediaKind.GALLERY, EngineKind.GALLERYDL, "12345678"),
        Case("https://www.pixiv.net/member_illust.php?mode=medium&illust_id=12345678", MediaKind.GALLERY, EngineKind.GALLERYDL, "12345678"),
        Case("https://www.pixiv.net/tags/%E5%A4%8F", MediaKind.PLAYLIST, EngineKind.GALLERYDL, null),
        // Danbooru 单帖放行、批量集合延期（alpha.15）
        Case("https://danbooru.donmai.us/posts/1234567", MediaKind.GALLERY, EngineKind.GALLERYDL, "1234567"),
        Case("https://danbooru.donmai.us/posts/1234567?q=landscape", MediaKind.GALLERY, EngineKind.GALLERYDL, "1234567"),
        Case("https://danbooru.donmai.us/posts?tags=landscape", MediaKind.PLAYLIST, EngineKind.GALLERYDL, null),
        Case("https://danbooru.donmai.us/pools/12345", MediaKind.PLAYLIST, EngineKind.GALLERYDL, null),
        Case("https://www.pixiv.net/novel/show.php?id=12345", MediaKind.UNSUPPORTED, EngineKind.NONE, null),
        Case("https://www.reddit.com/r/pics/comments/abc123/title_here/", MediaKind.MIXED_POST, EngineKind.BOTH, "abc123"),
        Case("https://www.reddit.com/r/pics/", MediaKind.PLAYLIST, EngineKind.BOTH, "pics"),
        Case("https://i.redd.it/abcdef123456.jpg", MediaKind.GALLERY, EngineKind.GALLERYDL, null),
        Case("https://v.redd.it/abcdef123456", MediaKind.VIDEO, EngineKind.YTDLP, "abcdef123456"),
        Case("https://vimeo.com/123456789", MediaKind.VIDEO, EngineKind.YTDLP, "123456789"),
        Case("https://vimeo.com/channels/staffpicks", MediaKind.PLAYLIST, EngineKind.YTDLP, "staffpicks"),
        // 其他主流站
        Case("https://soundcloud.com/artist/track-name", MediaKind.AUDIO, EngineKind.YTDLP, null),
        Case("https://www.twitch.tv/somechannel", MediaKind.VIDEO, EngineKind.YTDLP, null),
        Case("https://www.dailymotion.com/video/x123abc", MediaKind.VIDEO, EngineKind.YTDLP, null),
        Case("https://www.facebook.com/watch/?v=123456789", MediaKind.VIDEO, EngineKind.YTDLP, "123456789"),
        Case("https://www.facebook.com/someuser/posts/123456789/", MediaKind.MIXED_POST, EngineKind.BOTH, "123456789"),
        Case("https://weibo.com/1234567890/AbCdEfGh", MediaKind.MIXED_POST, EngineKind.BOTH, "AbCdEfGh"),
        Case("https://www.xiaohongshu.com/explore/64a1b2c3", MediaKind.MIXED_POST, EngineKind.BOTH, "64a1b2c3"),
        Case("https://www.douyin.com/video/7123456789012345678", MediaKind.VIDEO, EngineKind.YTDLP, "7123456789012345678"),
        Case("https://www.deviantart.com/artist/art/title-1234567890", MediaKind.GALLERY, EngineKind.GALLERYDL, "title-1234567890"),
        Case("https://www.pinterest.com/pin/123456789012345678/", MediaKind.GALLERY, EngineKind.GALLERYDL, "123456789012345678"),
        // 直链媒体（不看域名，按后缀）
        Case("https://cdn.example.com/videos/clip.mp4", MediaKind.VIDEO, EngineKind.YTDLP, null),
        Case("https://cdn.example.com/audio/song.flac", MediaKind.AUDIO, EngineKind.YTDLP, null),
        Case("https://cdn.example.com/img/photo.webp", MediaKind.GALLERY, EngineKind.GALLERYDL, null),
        Case("https://stream.example.com/live/index.m3u8", MediaKind.VIDEO, EngineKind.YTDLP, null),
        // 未知站 / 短链 / 非法输入
        Case("https://example.com/some/page", MediaKind.UNSUPPORTED, EngineKind.NONE, null),
        Case("https://t.co/AbCdEfGh", MediaKind.UNSUPPORTED, EngineKind.NONE, null, needsResolve = true),
        Case("https://bit.ly/3abcDEF", MediaKind.UNSUPPORTED, EngineKind.NONE, null, needsResolve = true),
        Case("", MediaKind.UNSUPPORTED, EngineKind.NONE, null),
        Case("not a url", MediaKind.UNSUPPORTED, EngineKind.NONE, null),
        Case("ftp://example.com/file.mp4", MediaKind.UNSUPPORTED, EngineKind.NONE, null),
        // 缺省 scheme 应自动补 https
        Case("www.youtube.com/watch?v=abc123", MediaKind.VIDEO, EngineKind.YTDLP, "abc123"),
    )

    fun runAll(): TestReport {
        val h = TestHarness("LinkRouterTest")
        for (case in CASES) {
            val result = LinkRouter.route(case.url)
            h.eq("分类 [${case.url}]", case.kind, result.kind)
            h.eq("引擎 [${case.url}]", case.engine, result.engine)
            h.eq("帖子ID [${case.url}]", case.postId, result.postId)
            h.eq("需解析短链 [${case.url}]", case.needsResolve, result.needsResolve)
        }
        // 置信度抽查：路径命中 HIGH，仅域名命中 MEDIUM。
        h.eq(
            "路径命中应为 HIGH",
            Confidence.HIGH,
            LinkRouter.route("https://www.youtube.com/shorts/abc").confidence,
        )
        h.eq(
            "仅域名命中应为 MEDIUM",
            Confidence.MEDIUM,
            LinkRouter.route("https://www.twitch.tv/somechannel").confidence,
        )
        // 归一化：追踪参数去掉，业务参数保留。
        h.eq(
            "归一化去追踪参数",
            "https://www.youtube.com/watch?v=abc123",
            LinkRouter.route("https://www.youtube.com/watch?v=abc123&utm_source=share&si=xyz").normalizedUrl,
        )
        // 未知站应给兜底建议，而不是直接判死刑。
        val unknown = LinkRouter.route("https://example.com/some/page")
        h.check("未知站应有 fallbackNote", unknown.fallbackNote != null)
        h.eq("未知站站点为 null", null, unknown.site)
        // 已知站应带回站点信息。
        h.eq(
            "YouTube 站点 ID",
            "youtube",
            LinkRouter.route("https://youtu.be/abc").site?.id,
        )
        // Stage-0 Cookie 页：siteKey → 登录 URL。
        h.eq("findById('x') 应为 X", "X", SiteCatalog.findById("x")?.displayName)
        h.eq("findById 未知 id 应为 null", null, SiteCatalog.findById("no-such-site"))
        h.eq("登录 URL：站点 id x", "https://x.com", SiteCatalog.loginUrlForSiteKey("x"))
        h.eq(
            "登录 URL：站点 id youtube",
            "https://youtube.com",
            SiteCatalog.loginUrlForSiteKey("youtube"),
        )
        h.eq(
            "登录 URL：pixiv 定向 www（ajax host 须匹配 Cookie domain）",
            "https://www.pixiv.net",
            SiteCatalog.loginUrlForSiteKey("pixiv"),
        )
        h.eq(
            "登录 URL：归一化域名直接拼 https",
            "https://example.com",
            SiteCatalog.loginUrlForSiteKey("example.com"),
        )
        return h.report()
    }
}
