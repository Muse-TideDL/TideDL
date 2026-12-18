package com.tidedl.core.image

import com.tidedl.core.router.MediaKind
import com.tidedl.core.router.RouteResult

/**
 * 图片入口策略（第五轮：图片下载显性化）。
 *
 * 背景：图片勾选 UI 以前只在 yt-dlp probe 成功进入格式页、且提取到图片时
 * 才出现；预设一键下载绕过格式页、纯图片帖 probe 失败直接报错，用户
 * 根本看不到图片功能。本策略把三处决策收敛为纯函数，供壳工程 UI /
 * ViewModel 共用并可单测：
 *
 * 1. [hintFor]：粘贴/进入配置页时，链接应如何提示（自动识别为主）。
 * 2. [presetPlan]：预设一键下载时图片怎么处理（不许静默丢图）。
 * 3. [probeFailureFallback]：probe 失败时是否回落到图片流程。
 *
 * 诚实边界不变：延期图集（整站延期站点、Pixiv/Danbooru 批量链接，
 * 见 [M1GallerySupport]）只提示、不假装支持；Pixiv 单作品 /
 * Danbooru 单帖（alpha.15 原生图集）按普通图集走提示/probe 流程；
 * 直链图片不受延期策略限制。
 */
object ImageEntryPolicy {

    /** 配置页/粘贴框的自动识别提示类别。 */
    enum class Hint {
        /** 直链图片：可直接下原图。 */
        DIRECT_IMAGE,

        /** 图集/纯图片帖：解析后勾选图片。 */
        GALLERY,

        /** 混合帖：视频与图片一起下，图片可在格式页勾选。 */
        MIXED_POST,

        /** 延期图集：如实提示（整站延期为 M2 支持，批量链接为批量延期说明）。 */
        DEFERRED,

        /** 与图片无关（普通视频/音频/未知站）：不显示图片提示。 */
        NONE,
    }

    data class HintResult(
        val hint: Hint,
        /** DEFERRED 时的提示（含站点名与可复制链接），其余为 null。 */
        val deferredNotice: UnsupportedGalleryNotice? = null,
    ) {
        val showsImageHint: Boolean get() = hint != Hint.NONE
    }

    /** 预设一键下载的图片处理计划。 */
    enum class PresetPlan {
        /** 已有与链接匹配的预览（含勾选状态），直接用。 */
        USE_PREVIEW,

        /** 直链图片：无需 probe，直接建图片任务。 */
        DIRECT_IMAGE_ONLY,

        /**
         * 图集/混合帖但还没有预览：先 probe 提取图片再入队，
         * 混合帖视频+图片一起下，纯图集只下图片。不许跳过图片静默下视频。
         */
        PROBE_THEN_DOWNLOAD,

        /** 延期图集：提示延期原因，不建任务。 */
        DEFERRED_NOTICE,

        /** 与图片无关：按原视频/音频预设走。 */
        VIDEO_ONLY,
    }

    /** probe（取格式）失败后的回落。 */
    enum class ProbeFallback {
        /** 提取到了图片：进图片勾选页（纯图片模式）。 */
        IMAGE_SELECTION,

        /** 延期图集：展示延期提示而不是通用报错。 */
        DEFERRED_NOTICE,

        /** 无图片可回落：展示原 probe 错误。 */
        SHOW_ERROR,
    }

    fun hintFor(route: RouteResult): HintResult {
        if (NativeImageExtractor.isDirectImageUrl(route.normalizedUrl)) {
            return HintResult(Hint.DIRECT_IMAGE)
        }
        val check = M1GallerySupport.check(route)
        if (check is M1GalleryCheck.Deferred) {
            // 混合帖延期（如 Reddit 帖子）只影响图片部分，视频仍可下；
            // 提示类别仍为 DEFERRED，文案由 UI 说明图片部分延期。
            return HintResult(Hint.DEFERRED, check.notice)
        }
        return HintResult(
            when (route.kind) {
                MediaKind.GALLERY -> Hint.GALLERY
                MediaKind.MIXED_POST -> Hint.MIXED_POST
                else -> Hint.NONE
            }
        )
    }

    /**
     * @param hasMatchingPreview 是否已有与该链接匹配的预览模型
     *   （用户刚在格式页勾选过图片）。
     * @param imageOnly 用户是否明确选了「图片」下载类型。
     */
    fun presetPlan(
        route: RouteResult,
        hasMatchingPreview: Boolean,
        imageOnly: Boolean = false,
    ): PresetPlan {
        if (NativeImageExtractor.isDirectImageUrl(route.normalizedUrl)) {
            return PresetPlan.DIRECT_IMAGE_ONLY
        }
        val check = M1GallerySupport.check(route)
        if (check is M1GalleryCheck.Deferred) {
            // 纯图集延期：不建任务；混合帖延期：视频照下、图片提示，
            // 壳工程据 route.kind 区分，这里统一报 DEFERRED_NOTICE。
            return PresetPlan.DEFERRED_NOTICE
        }
        val galleryLike = route.kind == MediaKind.GALLERY || route.kind == MediaKind.MIXED_POST
        if (hasMatchingPreview && (galleryLike || imageOnly)) return PresetPlan.USE_PREVIEW
        if (galleryLike || imageOnly) return PresetPlan.PROBE_THEN_DOWNLOAD
        return PresetPlan.VIDEO_ONLY
    }

    /**
     * @param extractedImageCount probe 失败后用图片提取兜底拿到的图片数
     *   （直链图片按 1 计）。
     */
    fun probeFailureFallback(route: RouteResult, extractedImageCount: Int): ProbeFallback {
        if (extractedImageCount > 0) return ProbeFallback.IMAGE_SELECTION
        if (M1GallerySupport.check(route) is M1GalleryCheck.Deferred) {
            return ProbeFallback.DEFERRED_NOTICE
        }
        return ProbeFallback.SHOW_ERROR
    }
}
