package com.tidedl.app.tidedl

import android.content.Context
import android.media.MediaScannerConnection
import android.util.Log
import com.tidedl.app.App
import com.tidedl.app.database.objects.DownloadedVideoInfo
import com.tidedl.app.util.DatabaseUtil
import com.tidedl.app.util.DownloadUtil
import com.tidedl.core.cookie.CookieEntry
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.ProgressListener
import com.tidedl.core.image.GallerySitePolicy
import com.tidedl.core.image.ImageDownloadResult
import com.tidedl.core.image.ImageHttpClient
import com.tidedl.core.image.ImageHttpRequest
import com.tidedl.core.image.ImageHttpResponse
import com.tidedl.core.image.NativeImageEngine
import com.tidedl.core.image.NativeImageExtractor
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.queue.DownloadTask
import java.util.concurrent.ConcurrentHashMap

/**
 * 图片任务执行器的壳侧接口：[TideDlSchedulerAdapter] 只依赖它，
 * 便于测试替身；真实实现是 [TideDlImageExecutor]。
 */
interface ImageTaskRunner {
    /** 执行图片子任务（同步阻塞，在调用方的 IO 线程跑）。 */
    fun run(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>,
        listener: ProgressListener,
    ): ImageDownloadResult

    /** 取消在途的图片下载（无在途返回 false）。 */
    fun cancel(taskId: String): Boolean

    /** 重启恢复时重建图片请求列表（重跑 yt-dlp dump + 提取）；重建失败返回 null。 */
    fun rebuildRequests(task: DownloadTask): List<ImageDownloadRequest>?

    /** 完成后入库：下载历史 + 媒体库扫描。 */
    fun completeToLibrary(task: DownloadTask, result: ImageDownloadResult)
}

/**
 * 图片下载执行器（M1，图片下载器；壳工程）。
 *
 * 串起三段：
 * - 执行：[NativeImageEngine.downloadImages] + OkHttp 传输，落盘目录按
 *   图集模板 `{站点}/{作者}/{帖子ID}/` 在 [App.videoDownloadDir] 下解析；
 * - 请求头：通用浏览器 User-Agent 恒带；Cookie **按每请求 URL 的
 *   host 逐个过滤**（alpha.14 修复：旧实现把所有 host 匹配到的
 *   Cookie 拼成一个头共享给整批请求，A 域的登录态会发给 B 域的
 *   图片）。实现上不把 Cookie 放进共享 headers，而是给本次运行的
 *   引擎套一层 [CookieFilteringImageHttpClient]，每个请求发出前
 *   按其 URL host/路径/secure 匹配才注入；重定向跨 host 剥离
 *   由 [OkHttpImageHttpClient] 手动跟随处理。
 * - 入库：完成后每张图写一条 [DownloadedVideoInfo]（按路径去重，
 *   与视频历史同一张表）+ MediaScanner 扫文件进系统相册；
 *   第八轮起无痕模式（privateMode）同样覆盖图片：不入库、文件照常保存。
 *
 * 明确不做的事：不引入 gallery-dl；不读 WebView 私有 Cookie 库；
 * 不代理（Preferences 的代理设置只用于 yt-dlp 路径，图片暂不支持代理，
 * 见 IMAGE_DL_REPORT）。
 */
class TideDlImageExecutor(
    private val context: Context,
    private val httpClient: ImageHttpClient,
    private val cookieVault: CookieVault,
    private val bridge: TideDlBridge,
) : ImageTaskRunner {

    /**
     * 在途运行的引擎（taskId → 本次运行专属引擎）。每 run 一个引擎：
     * Cookie 过滤客户端是按任务档案定制的，不能与别的任务共享；
     * cancel 据此找到对应引擎停掉。
     */
    private val activeEngines = ConcurrentHashMap<String, NativeImageEngine>()

    companion object {
        private const val TAG = "TideDlImageExecutor"

        /** 通用桌面浏览器 UA：部分 CDN 会拦 OkHttp 默认 UA。 */
        const val IMAGE_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        /**
         * 为单个请求 URL 计算应带的 Cookie 头（无匹配返回 null）。
         * 口径与浏览器一致：域名前导点 = 含子域，无点 = 精确 host；
         * secure Cookie 只发 https；路径须为请求路径前缀；过期不发。
         */
        fun cookieHeaderFor(url: String, cookies: List<CookieEntry>): String? {
            if (cookies.isEmpty()) return null
            val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val isHttps = uri.scheme.equals("https", ignoreCase = true)
            val path = uri.path?.takeIf { it.isNotEmpty() } ?: "/"
            val nowSeconds = System.currentTimeMillis() / 1000
            val matched = cookies.filter { entry ->
                if (entry.secure && !isHttps) return@filter false
                if (entry.expiresAtSeconds in 1..nowSeconds) return@filter false
                val cookiePath = entry.path.takeIf { it.isNotEmpty() } ?: "/"
                if (!path.startsWith(cookiePath)) return@filter false
                val domain = entry.domain.trim().lowercase()
                if (domain.startsWith(".")) {
                    host == domain.removePrefix(".") || host.endsWith(domain)
                } else {
                    host == domain
                }
            }
            if (matched.isEmpty()) return null
            return matched.joinToString("; ") { "${it.name}=${it.value}" }
        }
    }

    override fun run(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>,
        listener: ProgressListener,
    ): ImageDownloadResult {
        // Cookie 只进过滤客户端（按请求 host 注入），绝不进共享 headers。
        val cookies = loadTaskCookies(task)
        val engine = NativeImageEngine(
            CookieFilteringImageHttpClient(httpClient, cookies)
        )
        activeEngines[task.id] = engine
        try {
            return engine.downloadImages(
                task = task,
                requests = requests,
                outputRootDir = App.videoDownloadDir,
                headers = mapOf("User-Agent" to IMAGE_USER_AGENT),
                options = DownloadOptions(maxRetries = task.maxRetries),
                listener = listener,
            )
        } finally {
            activeEngines.remove(task.id, engine)
        }
    }

    override fun cancel(taskId: String): Boolean =
        activeEngines[taskId]?.cancel(taskId) ?: false

    /**
     * 该任务站点的 Cookie 档案（无档案/解密失败为空列表，按未登录下图）。
     * Danbooru 旧档案可能存于域名键，新键为空时回退（与
     * SiteGalleryFetcher 同口径）；图片 CDN host 不匹配站点 Cookie
     * 时过滤层自然不发，这里只是把候选集备齐。
     */
    private fun loadTaskCookies(task: DownloadTask): List<CookieEntry> {
        val siteKey = bridge.cookieSiteKey(task.normalizedUrl)
        val keys = if (siteKey == "danbooru") {
            listOf("danbooru", "danbooru.donmai.us")
        } else {
            listOf(siteKey)
        }
        for (key in keys) {
            val cookies = runCatching { cookieVault.loadCookies(key) }
                .onFailure { Log.w(TAG, "读取图片任务 Cookie 档案失败，按未登录继续", it) }
                .getOrNull()
                .orEmpty()
            if (cookies.isNotEmpty()) return cookies
        }
        return emptyList()
    }

    override fun rebuildRequests(task: DownloadTask): List<ImageDownloadRequest>? {
        // alpha.15 原生图集：重启恢复时重跑站点 ajax 重建（原图 URL
        // 可能过期/轮换，不复用旧直链），保留 mediaItemIds 勾选过滤。
        val route = bridge.route(task.normalizedUrl)
        if (bridge.isSiteGallery(route)) {
            return when (val result = bridge.fetchSiteGalleryPreview(route)) {
                is SiteGalleryPreview.Success -> {
                    val requests = GallerySitePolicy.buildDownloadRequests(
                        result.work,
                        selectedOnly = false,
                    )
                    if (task.mediaItemIds.isEmpty()) {
                        requests
                    } else {
                        requests.filter { "img-${it.image.index}" in task.mediaItemIds }
                    }
                }
                is SiteGalleryPreview.Failure -> {
                    Log.w(
                        TAG,
                        "图集任务重建失败：${task.id} ${result.failure.kind} " +
                            result.failure.message,
                    )
                    null
                }
                SiteGalleryPreview.NotSiteGallery -> null
            }
        }
        // 直链图片：不需要 yt-dlp，直接由链接本身重建。
        // 注：siteId 是跨模块的公开属性，编译器不做智能转换，先存局部变量。
        val siteId = task.siteId
        if (siteId == null) {
            val item = NativeImageExtractor.directImageItem(task.normalizedUrl)
                ?: return null
            return NativeImageExtractor.buildDownloadRequests(
                listOf(item),
                task.postId,
                null,
            )
        }
        val json = DownloadUtil.fetchVideoInfoJsonFromUrl(
            url = task.normalizedUrl,
            taskKey = "TideDlImageRebuild_${task.id}",
        ).getOrNull() ?: run {
            Log.w(TAG, "图片任务重建失败：取 dump 失败 ${task.id}")
            return null
        }
        val extraction = NativeImageExtractor.extractFromYtDlpJson(json, siteId)
        val failure = extraction.failure
        if (failure != null) {
            Log.w(TAG, "图片任务重建失败：提取失败 ${task.id} ${failure.message}")
            return null
        }
        val requests = NativeImageExtractor.buildDownloadRequests(
            extraction.images,
            task.postId,
            siteId,
        )
        return if (task.mediaItemIds.isEmpty()) {
            requests
        } else {
            requests.filter { "img-${it.image.index}" in task.mediaItemIds }
        }
    }

    override fun completeToLibrary(task: DownloadTask, result: ImageDownloadResult) {
        if (result.completed.isEmpty()) return
        val paths = result.completed.map { it.filePath }
        val infos = result.completed.map { completed ->
            val fileName = completed.filePath.substringAfterLast('/')
            DownloadedVideoInfo(
                id = 0,
                videoTitle = task.title?.let { "$it · $fileName" } ?: fileName,
                videoAuthor = task.author ?: task.siteId ?: "Unknown",
                videoUrl = task.normalizedUrl,
                thumbnailUrl = task.thumbnailUrl ?: "",
                videoPath = completed.filePath,
                extractor = task.siteId ?: "Unknown",
            )
        }
        // 第八轮无痕模式：开启后图片也不记历史（文件照常保存+媒体扫描）。
        val privateMode = runCatching {
            com.tencent.mmkv.MMKV.defaultMMKV().decodeBool("private_mode", false)
        }.getOrDefault(false)
        if (com.tidedl.core.update.IncognitoPolicy.shouldRecordHistory(privateMode)) {
            // insertInfo 按路径去重（insertInfoDistinctByPath），重复入库无害。
            DatabaseUtil.insertInfo(*infos.toTypedArray())
        }
        MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        Log.i(TAG, "图片任务入库：${task.id} ${paths.size} 张 → ${result.outputDir}")
    }

}

/**
 * 按请求 host 过滤 Cookie 的传输层包装（alpha.14；alpha.15 扩展
 * Referer 策略）。
 *
 * core 的 downloadImages 只接受一份共享 headers，无法表达
 * “每个请求带不同 Cookie”；故 Cookie 不走 headers，改在这里
 * 每个请求发出前按其 URL 计算：先剥掉调用方可能带入的 Cookie /
 * Referer 头（防共享头残留、把 Referer 泄给无关 CDN），再按
 * host 注入本请求应得的 Cookie，并按 core 策略仅为 pximg 域
 * 注入 Pixiv Referer（无 Referer 时 pximg 原图 403）。
 * pximg 只加 Referer、绝不带 Cookie（图片 CDN 不需要登录态）。
 */
class CookieFilteringImageHttpClient(
    private val delegate: ImageHttpClient,
    private val cookies: List<CookieEntry>,
) : ImageHttpClient {
    override fun get(request: ImageHttpRequest): ImageHttpResponse {
        val headers = request.headers.filterKeys {
            !it.equals("Cookie", ignoreCase = true) &&
                !it.equals("Referer", ignoreCase = true)
        }.toMutableMap()
        if (!GallerySitePolicy.needsPixivReferer(request.url)) {
            TideDlImageExecutor.cookieHeaderFor(request.url, cookies)?.let {
                headers["Cookie"] = it
            }
        }
        headers.putAll(GallerySitePolicy.headersForImageUrl(request.url))
        return delegate.get(request.copy(headers = headers))
    }
}
