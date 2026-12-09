package com.tidedl.core.image

import com.tidedl.core.engine.DownloadHandle
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.Engine
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.EngineVersionInfo
import com.tidedl.core.engine.ProbeOutcome
import com.tidedl.core.engine.ProgressListener
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind
import java.util.concurrent.ConcurrentHashMap

/**
 * 原生图片引擎骨架（方案 B 的图片执行端，M1）。
 *
 * 与 GalleryDlEngine 的区别：这是 M1 真正走图片的引擎（X/Instagram 混合帖
 * 的图片部分 + 直链图片），gallery-dl 则延期到 M2（见 GalleryDlEngine）。
 * 提取逻辑在 [NativeImageExtractor] 里（纯函数、可单测）；下载执行在
 * [ImageDownloader] 里（经 [ImageHttpClient] 注入，壳工程给 OkHttp 实现）。
 *
 * 已实现且可单测的部分：[supports]、[version]、[checkForUpdate]、
 * [downloadImages]（图片子任务执行）、[cancel]。
 * 未实现的部分明确抛异常，不返回假数据：[probe] 仍由壳工程经
 * yt-dlp `--dump-json` + [NativeImageExtractor] 做（见 TODO）。
 */
class NativeImageEngine(
    private val httpClient: ImageHttpClient? = null,
) : Engine {

    override val id: EngineId = EngineId.NATIVE_IMAGE
    override val displayName: String = "native-image"

    private val activeDownloads = ConcurrentHashMap<String, ImageDownloadHandle>()

    private class ImageDownloadHandle(override val taskId: String) : DownloadHandle {
        @Volatile var cancelled: Boolean = false
        override fun cancel() {
            cancelled = true
        }
    }

    override fun supports(url: String): Boolean {
        val result = LinkRouter.route(url)
        // 直链图片：不看站点，直接支持。
        if (NativeImageExtractor.isDirectImageUrl(result.normalizedUrl)) return true
        // M2 延期站点：不支持（UI 应先走 M1GallerySupport.check 给提示）。
        val host = LinkRouter.parseUrl(result.normalizedUrl)?.host
        if (M1GallerySupport.isDeferredSite(result.site?.id) ||
            M1GallerySupport.isDeferredHost(host)
        ) {
            return false
        }
        return when (result.kind) {
            MediaKind.GALLERY, MediaKind.MIXED_POST -> true
            MediaKind.VIDEO, MediaKind.AUDIO, MediaKind.PLAYLIST, MediaKind.UNSUPPORTED -> false
        }
    }

    /**
     * 原生提取器没有独立内核版本：它是 App 代码的一部分，随 App 发版更新，
     * 不走 yt-dlp / gallery-dl 的内核更新通道。
     */
    override fun version(): String = "builtin"

    override fun checkForUpdate(): EngineVersionInfo = EngineVersionInfo(
        engine = EngineId.NATIVE_IMAGE,
        currentVersion = "builtin",
        latestVersion = null,
        updateAvailable = false,
    )

    override fun probe(url: String, options: DownloadOptions): ProbeOutcome {
        // TODO(集成点): 壳工程实现——
        // 1) 直链图片：调 NativeImageExtractor.directImageItem(url) 直接成 ProbeResult；
        // 2) X/Instagram 帖子：先由 YtDlpEngine 取 `--dump-json` 文本，再调
        //    NativeImageExtractor.extractFromYtDlpJson(json, siteId)；
        //    提取结果的 failure 非空时映射为 ProbeOutcome.Failure。
        TODO("接壳工程：yt-dlp --dump-json → NativeImageExtractor 提取图片清单")
    }

    override fun download(
        task: DownloadTask,
        outputDir: String,
        options: DownloadOptions,
        listener: ProgressListener,
    ): DownloadHandle {
        // 图片任务的下载请求列表（URL + 文件名 + 去重键）不在 DownloadTask 里：
        // 它来自预览期的提取结果，由壳工程经 downloadImages 传入。
        // 直接调本方法属于误用，明确报错，不静默下载错误的东西。
        throw IllegalStateException(
            "原生图片引擎需经 downloadImages(task, requests, outputDir, …) 传入图片请求列表",
        )
    }

    /**
     * 图片子任务执行（同步阻塞，由调用方的后台线程驱动）。
     *
     * @param task 图片子任务（MixedPostSplitter 拆出的 NATIVE_IMAGE 任务）；
     *   [DownloadTask.mediaItemIds] 非空时只下载其中列出的项（`img-<index>`）。
     * @param requests 预览期由 [NativeImageExtractor.buildDownloadRequests]
     *   生成的请求列表（已按 PreviewModel 勾选过滤）。
     * @param outputRootDir 下载根目录；实际落盘目录按图集模板
     *   `{站点}/{作者}/{帖子ID}/` 在根下解析。
     * @param headers 透传给每次请求的头（如 Cookie、User-Agent）。
     * @param alreadyDownloadedDedupKeys 调用方已知的去重键集合（已入库的图）。
     * @return 执行结果（含完成/跳过/失败/取消）；取消后 .part 保留可续传。
     */
    fun downloadImages(
        task: DownloadTask,
        requests: List<ImageDownloadRequest>,
        outputRootDir: String,
        headers: Map<String, String> = emptyMap(),
        alreadyDownloadedDedupKeys: Set<String> = emptySet(),
        options: DownloadOptions = DownloadOptions(),
        listener: ProgressListener = {},
    ): ImageDownloadResult {
        val client = httpClient
            ?: throw IllegalStateException("原生图片引擎未配置 HTTP 客户端（壳工程注入 OkHttp 实现）")
        val handle = ImageDownloadHandle(task.id)
        activeDownloads[task.id] = handle
        try {
            val filtered = if (task.mediaItemIds.isEmpty()) {
                requests
            } else {
                requests.filter { "img-${it.image.index}" in task.mediaItemIds }
            }
            val downloader = ImageDownloader(client, maxRetries = options.maxRetries)
            return downloader.download(
                taskId = task.id,
                requests = filtered,
                outputRootDir = java.io.File(outputRootDir),
                siteId = task.siteId,
                author = task.author,
                postId = task.postId,
                alreadyDownloadedDedupKeys = alreadyDownloadedDedupKeys,
                headers = headers,
                isCancelled = { handle.cancelled },
                listener = listener,
            )
        } finally {
            activeDownloads.remove(task.id)
        }
    }

    override fun cancel(taskId: String): Boolean {
        val handle = activeDownloads[taskId] ?: return false
        handle.cancel()
        return true
    }
}
