package com.tidedl.app.tidedl

import android.content.Context
import android.media.MediaScannerConnection
import android.util.Log
import com.tidedl.app.App
import com.tidedl.app.database.objects.DownloadedVideoInfo
import com.tidedl.app.util.DatabaseUtil
import com.tidedl.app.util.DownloadUtil
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.ProgressListener
import com.tidedl.core.image.ImageDownloadResult
import com.tidedl.core.image.NativeImageEngine
import com.tidedl.core.image.NativeImageExtractor
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.queue.DownloadTask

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
 * - 请求头：通用浏览器 User-Agent；Cookie 只在 vault 里有该站档案
 *   **且** Cookie 域名与图片 URL 的 host 匹配时才带（不把登录态
 *   泄露给无关 CDN；直链/CDN 图片通常不需要 Cookie）。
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
    private val engine: NativeImageEngine,
    private val cookieVault: CookieVault,
    private val bridge: TideDlBridge,
) : ImageTaskRunner {

    companion object {
        private const val TAG = "TideDlImageExecutor"

        /** 通用桌面浏览器 UA：部分 CDN 会拦 OkHttp 默认 UA。 */
        const val IMAGE_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }

    override fun run(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>,
        listener: ProgressListener,
    ): ImageDownloadResult {
        val headers = buildHeaders(task, requests)
        return engine.downloadImages(
            task = task,
            requests = requests,
            outputRootDir = App.videoDownloadDir,
            headers = headers,
            options = DownloadOptions(maxRetries = task.maxRetries),
            listener = listener,
        )
    }

    override fun cancel(taskId: String): Boolean = engine.cancel(taskId)

    override fun rebuildRequests(task: DownloadTask): List<ImageDownloadRequest>? {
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

    /** 请求头：UA 恒带；Cookie 只在域名匹配时带。 */
    fun buildHeaders(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>,
    ): Map<String, String> {
        val headers = mutableMapOf("User-Agent" to IMAGE_USER_AGENT)
        val siteKey = bridge.cookieSiteKey(task.normalizedUrl)
        val cookies = runCatching { cookieVault.loadCookies(siteKey) }.getOrNull()
            .orEmpty()
        if (cookies.isEmpty()) return headers
        val hosts = requests.mapNotNull { request ->
            runCatching { android.net.Uri.parse(request.url).host }.getOrNull()
        }.toSet()
        val matched = cookies.filter { entry ->
            val domain = entry.domain.trim().removePrefix(".").lowercase()
            hosts.any { host ->
                val h = host.lowercase()
                h == domain || h.endsWith(".$domain")
            }
        }
        if (matched.isNotEmpty()) {
            headers["Cookie"] = matched.joinToString("; ") { "${it.name}=${it.value}" }
        }
        return headers
    }
}
