package com.tidedl.core.image

import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind
import com.tidedl.core.router.RouteResult

/**
 * M1 图集支持策略（M0_GALLERYDL.md §0 / §5.1：方案 B 的诚实边界）。
 *
 * 未覆盖的图站（DeviantArt、ArtStation、MangaDex、Reddit 图集等）
 * 不在这里“假装支持”：路由到“不支持”分支，给出可读提示
 * “该站点图集将于 M2 支持”，并提供复制链接（[UnsupportedGalleryNotice.copyableUrl]）。
 * 不得静默失败、不得用缩略图冒充原图。
 *
 * alpha.15（M2-lite）：Pixiv 单作品 / Danbooru 单帖已由原生图集
 * （[GallerySitePolicy]）支持，[check] 只放行单作品/单帖；作者页、
 * 标签、收藏、pool 等批量链接仍延期并提示粘贴单作品链接。
 *
 * 调用点：UI 在 LinkRouter.route() 之后、probe 之前调 [check]；
 * [MixedPostSplitter.single] 里也有同一道防线（图集类单任务）。
 * 直链图片不受本站点策略限制（直链即原图，走原生下载）。
 */
data class UnsupportedGalleryNotice(
    val siteId: String?,
    val siteDisplayName: String,
    /** 提示文案：延期站点为“该站点图集将于 M2 支持”，批量链接为批量延期说明。 */
    val message: String,
    /** 归一化后的原链接，供“复制链接”按钮使用。 */
    val copyableUrl: String,
    /** 按钮文案，默认“复制链接”。 */
    val actionLabel: String = "复制链接",
)

sealed interface M1GalleryCheck {
    /** M1 支持：图片走原生提取器。 */
    data class Supported(val engine: EngineId) : M1GalleryCheck

    /** M1 不支持：展示 notice，不建下载任务。 */
    data class Deferred(val notice: UnsupportedGalleryNotice) : M1GalleryCheck

    /** 不是图集类路由，本策略不管（视频/音频/未知站走各自原有分支）。 */
    data object NotGallery : M1GalleryCheck
}

object M1GallerySupport {

    /** 固定提示文案（M0_GALLERYDL.md §5.4 验收项：Pixiv 链接明确提示 M2 支持）。 */
    const val DEFERRED_MESSAGE: String = "该站点图集将于 M2 支持"

    /**
     * 整站延期的图站（按 Site.id）。Pixiv/Danbooru 已不在此列：
     * 单作品/单帖放行、批量延期，须按链接判定（见 [check]），
     * 不能再只看 siteId——app 勿用 [isDeferredSite] 拦 Pixiv/Danbooru。
     */
    val DEFERRED_SITE_IDS: Set<String> = setOf("deviantart", "artstation", "reddit")

    /** 未收录进 SiteCatalog 的图站域名（同样 M2 支持）。 */
    val DEFERRED_HOSTS: Set<String> = setOf(
        "gelbooru.com",
        "mangadex.org",
    )

    private val SITE_DISPLAY_NAMES: Map<String, String> = mapOf(
        "pixiv" to "Pixiv",
        "danbooru" to "Danbooru",
        "deviantart" to "DeviantArt",
        "artstation" to "ArtStation",
        "reddit" to "Reddit",
    )

    fun isDeferredSite(siteId: String?): Boolean =
        siteId != null && siteId.lowercase() in DEFERRED_SITE_IDS

    /** host 精确或子域名匹配（如 www.mangadex.org 也命中）。 */
    fun isDeferredHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase().removePrefix("www.")
        return DEFERRED_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /** 按站点 ID 生成提示（displayName 查不到时回退为 siteId 本身）。 */
    fun deferredNoticeForSite(
        siteId: String,
        url: String,
        message: String = DEFERRED_MESSAGE,
    ): UnsupportedGalleryNotice =
        UnsupportedGalleryNotice(
            siteId = siteId,
            siteDisplayName = SITE_DISPLAY_NAMES[siteId.lowercase()] ?: siteId,
            message = message,
            copyableUrl = url,
        )

    /** 按域名生成提示（站点未收录进 SiteCatalog 时用，如 MangaDex）。 */
    fun deferredNoticeForHost(host: String, url: String): UnsupportedGalleryNotice =
        UnsupportedGalleryNotice(
            siteId = null,
            siteDisplayName = host.lowercase().removePrefix("www."),
            message = DEFERRED_MESSAGE,
            copyableUrl = url,
        )

    /**
     * 对一次路由结果做图集策略判定。
     * 顺序：直链图片 → 支持（不看站点）；Pixiv/Danbooru 单作品/单帖 →
     * 原生图集支持，批量/不支持形态 → 延期提示（按链接判定，
     * 见 [GallerySitePolicy.classify]）；延期域名 → 提示（未收录的图站
     * 域名即使路由为 UNSUPPORTED，也要给 M2 提示而不是 yt-dlp 兜底）；
     * 非图集类 → 不管；整站延期站点 → 提示；其余图集/混合帖 →
     * 原生图片提取器（尽力提取，不完整时标注）。
     */
    fun check(route: RouteResult): M1GalleryCheck {
        // 直链图片优先：i.redd.it 等直链不受站点延期策略限制。
        if (NativeImageExtractor.isDirectImageUrl(route.normalizedUrl)) {
            return M1GalleryCheck.Supported(EngineId.NATIVE_IMAGE)
        }

        // Pixiv/Danbooru：只放行单作品/单帖，批量与不支持形态延期。
        when (val link = GallerySitePolicy.classify(route.normalizedUrl)) {
            is GalleryLink.SingleWork ->
                return M1GalleryCheck.Supported(EngineId.NATIVE_IMAGE)
            is GalleryLink.DeferredBatch -> return M1GalleryCheck.Deferred(
                deferredNoticeForSite(link.site.siteId, route.normalizedUrl, link.message),
            )
            is GalleryLink.Unsupported -> return M1GalleryCheck.Deferred(
                deferredNoticeForSite(link.site.siteId, route.normalizedUrl, link.message),
            )
            GalleryLink.NotGallerySite -> Unit
        }

        val host = LinkRouter.parseUrl(route.normalizedUrl)?.host
        // 未收录的图站域名：整个域名都是图站，任何链接都走延期分支。
        if (isDeferredHost(host)) {
            return M1GalleryCheck.Deferred(
                deferredNoticeForHost(host!!, route.normalizedUrl),
            )
        }

        val isGalleryLike = route.kind == MediaKind.GALLERY || route.kind == MediaKind.MIXED_POST
        val isPlaylist = route.kind == MediaKind.PLAYLIST
        if (!isGalleryLike && !isPlaylist) return M1GalleryCheck.NotGallery

        val siteId = route.site?.id
        if (isDeferredSite(siteId)) {
            return M1GalleryCheck.Deferred(
                deferredNoticeForSite(siteId!!, route.normalizedUrl),
            )
        }
        if (!isGalleryLike) return M1GalleryCheck.NotGallery
        return M1GalleryCheck.Supported(EngineId.NATIVE_IMAGE)
    }
}
