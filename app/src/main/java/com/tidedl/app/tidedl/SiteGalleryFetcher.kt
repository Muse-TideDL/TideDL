package com.tidedl.app.tidedl

import android.util.Log
import com.tidedl.core.cookie.CookieEntry
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.image.GalleryErrorKind
import com.tidedl.core.image.GalleryFailure
import com.tidedl.core.image.GalleryLink
import com.tidedl.core.image.GalleryParseResult
import com.tidedl.core.image.GallerySite
import com.tidedl.core.image.GallerySitePolicy
import com.tidedl.core.image.PixivIllustResult
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * M2-lite 原生图集抓取（alpha.15）：Pixiv 单作品 / Danbooru 单帖的
 * 站点 ajax 请求层。不引入 gallery-dl；URL 构建、响应解析、错误
 * 分类全在 core [GallerySitePolicy]，这里只负责阻塞 GET 与请求头。
 *
 * Cookie 红线：
 * - 只从 vault 按站点档案取（Pixiv 键 `pixiv`；Danbooru 键
 *   `danbooru`，空档案回退旧域名档案 `danbooru.donmai.us`），
 *   再经 [TideDlImageExecutor.cookieHeaderFor] 按请求 URL 的
 *   host/路径/secure 逐条过滤后才进请求头；
 * - 明文只存在于内存请求头，不落盘、不进日志、不进失败记录
 *   （失败只回 core 的 [GalleryFailure]，detail 不含 Cookie）；
 * - 关闭自动重定向：手动拼的 Cookie 头绝不跟随跳转去别的 host，
 *   3xx 直接按 [GallerySitePolicy.classifyHttpStatus] 报网络失败
 *   （ajax 接口本就应直达 2xx 或明确错误码）。
 *
 * 必须在 IO 线程调用（阻塞 execute）。
 */
class SiteGalleryFetcher(
    private val cookieVault: CookieVault,
    client: OkHttpClient = OkHttpClient(),
) {
    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 抓取一件单作品/单帖；失败回 [GalleryParseResult.Failure]，不抛异常。 */
    fun fetch(link: GalleryLink.SingleWork): GalleryParseResult = when (link.site) {
        GallerySite.PIXIV -> fetchPixiv(link.postId)
        GallerySite.DANBOORU -> fetchDanbooru(link.postId)
    }

    private fun fetchPixiv(postId: String): GalleryParseResult {
        val illustUrl = GallerySitePolicy.pixivIllustApiUrl(postId)
            ?: return GalleryParseResult.Failure(
                GallerySitePolicy.networkFailure(GallerySite.PIXIV, "invalid postId")
            )
        val illustBody = when (val r = get(GallerySite.PIXIV, illustUrl)) {
            is GetResult.Body -> r.text
            is GetResult.Failed -> return GalleryParseResult.Failure(r.failure)
        }
        // illust 先行：登录墙/已删除/ugoira 在这里就判明，省掉 pages 请求。
        val meta = when (val r = GallerySitePolicy.parsePixivIllust(illustBody, postId)) {
            is PixivIllustResult.Failure -> return GalleryParseResult.Failure(r.failure)
            is PixivIllustResult.Success -> r.meta
        }
        val pagesUrl = GallerySitePolicy.pixivPagesApiUrl(postId)
            ?: return GalleryParseResult.Failure(
                GallerySitePolicy.networkFailure(GallerySite.PIXIV, "invalid postId")
            )
        return when (val r = get(GallerySite.PIXIV, pagesUrl)) {
            is GetResult.Body -> GallerySitePolicy.parsePixivPages(r.text, meta)
            is GetResult.Failed -> {
                // pages 传输失败且单页：用 illust 的 original 兜底，
                // 不因第二次请求抖动整件失败；兜底判登录墙时以登录
                // 提示为准（比网络重试更可行动），其余报原传输失败。
                if (meta.pageCount == 1) {
                    when (val fallback = GallerySitePolicy.pixivWorkFromIllustOnly(meta)) {
                        is GalleryParseResult.Success -> fallback
                        is GalleryParseResult.Failure ->
                            if (fallback.failure.kind == GalleryErrorKind.LOGIN_REQUIRED) {
                                fallback
                            } else {
                                GalleryParseResult.Failure(r.failure)
                            }
                    }
                } else {
                    GalleryParseResult.Failure(r.failure)
                }
            }
        }
    }

    private fun fetchDanbooru(postId: String): GalleryParseResult {
        val url = GallerySitePolicy.danbooruPostApiUrl(postId)
            ?: return GalleryParseResult.Failure(
                GallerySitePolicy.networkFailure(GallerySite.DANBOORU, "invalid postId")
            )
        return when (val r = get(GallerySite.DANBOORU, url)) {
            is GetResult.Body -> GallerySitePolicy.parseDanbooruPost(r.text, postId)
            is GetResult.Failed -> GalleryParseResult.Failure(r.failure)
        }
    }

    private sealed interface GetResult {
        data class Body(val text: String) : GetResult
        data class Failed(val failure: GalleryFailure) : GetResult
    }

    /**
     * 阻塞 GET 一个 ajax 接口。非 2xx 走 core 状态码分类（不解析
     * 错误体：404/403 的分类已准确，登录墙多为 200 + error:true
     * 由解析层判定）；IO 异常走 networkFailure，detail 只留异常
     * 类名（异常 message 可能带 URL，不进失败记录更稳妥）。
     */
    private fun get(site: GallerySite, url: String): GetResult {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", TideDlImageExecutor.IMAGE_USER_AGENT)
            .header("Accept", "application/json")
        if (site == GallerySite.PIXIV) {
            // Pixiv ajax 与 pximg 图片同理：带站内 Referer 才不被拦。
            builder.header("Referer", GallerySitePolicy.PIXIV_REFERER)
        }
        TideDlImageExecutor.cookieHeaderFor(url, loadSiteCookies(site))?.let {
            builder.header("Cookie", it)
        }
        return try {
            client.newCall(builder.build()).execute().use { response ->
                GallerySitePolicy.classifyHttpStatus(site, response.code)?.let {
                    return GetResult.Failed(it)
                }
                val text = response.body?.string().orEmpty()
                GetResult.Body(text)
            }
        } catch (e: IOException) {
            Log.w(TAG, "图集接口请求失败：${site.siteId} ${e.javaClass.simpleName}")
            GetResult.Failed(
                GallerySitePolicy.networkFailure(site, e.javaClass.simpleName)
            )
        }
    }

    /**
     * 站点 Cookie 档案（无档案/解密失败为空列表，按未登录请求）。
     * Danbooru 旧档案可能存于域名键 `danbooru.donmai.us`（手动添加
     * 域名档案的时代），新键为空时回退旧键；两份都有时只用新键，
     * 不拼接（避免同名 Cookie 重复发送）。
     */
    private fun loadSiteCookies(site: GallerySite): List<CookieEntry> {
        val keys = when (site) {
            GallerySite.PIXIV -> listOf("pixiv")
            GallerySite.DANBOORU -> listOf("danbooru", "danbooru.donmai.us")
        }
        for (key in keys) {
            val cookies = runCatching { cookieVault.loadCookies(key) }
                .onFailure { Log.w(TAG, "读取图集 Cookie 档案失败，按未登录继续", it) }
                .getOrNull()
                .orEmpty()
            if (cookies.isNotEmpty()) return cookies
        }
        return emptyList()
    }

    private companion object {
        const val TAG = "SiteGalleryFetcher"
    }
}
