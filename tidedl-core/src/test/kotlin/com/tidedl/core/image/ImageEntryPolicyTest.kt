package com.tidedl.core.image

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.router.LinkRouter

/** 图片入口策略测试：自动识别提示、预设不丢图、probe 失败回落、延期站点诚实提示。 */
object ImageEntryPolicyTest {

    fun runAll(): TestReport {
        val h = TestHarness("ImageEntryPolicyTest")
        fun route(url: String) = LinkRouter.route(url)

        // --- 自动识别提示 ---
        h.eq(
            "直链图片提示",
            ImageEntryPolicy.Hint.DIRECT_IMAGE,
            ImageEntryPolicy.hintFor(route("https://cdn.example.com/pic/photo.jpg")).hint,
        )
        h.eq(
            "X 帖子提示混合帖",
            ImageEntryPolicy.Hint.MIXED_POST,
            ImageEntryPolicy.hintFor(route("https://x.com/user/status/123")).hint,
        )
        h.eq(
            "Instagram 帖子提示混合帖",
            ImageEntryPolicy.Hint.MIXED_POST,
            ImageEntryPolicy.hintFor(route("https://www.instagram.com/p/ABC123/")).hint,
        )
        h.eq(
            "YouTube 不显示图片提示",
            ImageEntryPolicy.Hint.NONE,
            ImageEntryPolicy.hintFor(route("https://www.youtube.com/watch?v=abc")).hint,
        )
        val pixivHint = ImageEntryPolicy.hintFor(route("https://www.pixiv.net/artworks/12345"))
        h.eq("Pixiv 单作品提示图集", ImageEntryPolicy.Hint.GALLERY, pixivHint.hint)
        h.check("Pixiv 单作品无延期提示", pixivHint.deferredNotice == null)
        val pixivBatchHint = ImageEntryPolicy.hintFor(route("https://www.pixiv.net/users/12345"))
        h.eq("Pixiv 作者页提示延期", ImageEntryPolicy.Hint.DEFERRED, pixivBatchHint.hint)
        h.check("Pixiv 延期提示带站点名", pixivBatchHint.deferredNotice?.siteDisplayName == "Pixiv")
        h.check(
            "Pixiv 批量延期文案如实",
            pixivBatchHint.deferredNotice?.message?.contains("单个作品") == true,
        )
        h.eq(
            "Danbooru 单帖提示图集",
            ImageEntryPolicy.Hint.GALLERY,
            ImageEntryPolicy.hintFor(route("https://danbooru.donmai.us/posts/1234567")).hint,
        )
        h.eq(
            "Danbooru 标签批量提示延期",
            ImageEntryPolicy.Hint.DEFERRED,
            ImageEntryPolicy.hintFor(route("https://danbooru.donmai.us/posts?tags=landscape")).hint,
        )

        // --- 预设一键下载：不静默丢图 ---
        h.eq(
            "混合帖无预览时预设先 probe",
            ImageEntryPolicy.PresetPlan.PROBE_THEN_DOWNLOAD,
            ImageEntryPolicy.presetPlan(route("https://x.com/user/status/123"), hasMatchingPreview = false),
        )
        h.eq(
            "混合帖有预览时预设用勾选",
            ImageEntryPolicy.PresetPlan.USE_PREVIEW,
            ImageEntryPolicy.presetPlan(route("https://x.com/user/status/123"), hasMatchingPreview = true),
        )
        h.eq(
            "直链图片预设直接下图",
            ImageEntryPolicy.PresetPlan.DIRECT_IMAGE_ONLY,
            ImageEntryPolicy.presetPlan(route("https://i.redd.it/abc.png"), hasMatchingPreview = false),
        )
        h.eq(
            "Pixiv 单作品预设先 probe 抽图",
            ImageEntryPolicy.PresetPlan.PROBE_THEN_DOWNLOAD,
            ImageEntryPolicy.presetPlan(route("https://www.pixiv.net/artworks/12345"), hasMatchingPreview = false),
        )
        h.eq(
            "Pixiv 作者页预设只提示不建任务",
            ImageEntryPolicy.PresetPlan.DEFERRED_NOTICE,
            ImageEntryPolicy.presetPlan(route("https://www.pixiv.net/users/12345"), hasMatchingPreview = false),
        )
        h.eq(
            "Danbooru 单帖预设先 probe 抽图",
            ImageEntryPolicy.PresetPlan.PROBE_THEN_DOWNLOAD,
            ImageEntryPolicy.presetPlan(route("https://danbooru.donmai.us/posts/1234567"), hasMatchingPreview = false),
        )
        h.eq(
            "普通视频预设不变",
            ImageEntryPolicy.PresetPlan.VIDEO_ONLY,
            ImageEntryPolicy.presetPlan(route("https://www.youtube.com/watch?v=abc"), hasMatchingPreview = false),
        )
        h.eq(
            "用户选图片类型时未知站也先 probe 找图",
            ImageEntryPolicy.PresetPlan.PROBE_THEN_DOWNLOAD,
            ImageEntryPolicy.presetPlan(
                route("https://example.com/post/1"),
                hasMatchingPreview = false,
                imageOnly = true,
            ),
        )

        // --- probe 失败回落 ---
        h.eq(
            "probe 失败但提取到图片进勾选页",
            ImageEntryPolicy.ProbeFallback.IMAGE_SELECTION,
            ImageEntryPolicy.probeFailureFallback(route("https://x.com/user/status/123"), 4),
        )
        h.eq(
            "probe 失败且无图片显示原错误",
            ImageEntryPolicy.ProbeFallback.SHOW_ERROR,
            ImageEntryPolicy.probeFailureFallback(route("https://x.com/user/status/123"), 0),
        )
        h.eq(
            "Pixiv 单作品 probe 失败显示真实错误",
            ImageEntryPolicy.ProbeFallback.SHOW_ERROR,
            ImageEntryPolicy.probeFailureFallback(route("https://www.pixiv.net/artworks/12345"), 0),
        )
        h.eq(
            "Pixiv 作者页 probe 失败显示延期提示",
            ImageEntryPolicy.ProbeFallback.DEFERRED_NOTICE,
            ImageEntryPolicy.probeFailureFallback(route("https://www.pixiv.net/users/12345"), 0),
        )
        h.eq(
            "直链图片 probe 失败按 1 张回落",
            ImageEntryPolicy.ProbeFallback.IMAGE_SELECTION,
            ImageEntryPolicy.probeFailureFallback(route("https://cdn.example.com/a.webp"), 1),
        )
        return h.report()
    }
}
