package com.tidedl.core.image

import com.tidedl.core.engine.DownloadHandle
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.Engine
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.EngineVersionInfo
import com.tidedl.core.engine.ProbeOutcome
import com.tidedl.core.engine.ProgressListener
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind

/**
 * 原生图片引擎骨架（方案 B 的图片执行端，M1）。
 *
 * 与 GalleryDlEngine 的区别：这是 M1 真正走图片的引擎（X/Instagram 混合帖
 * 的图片部分 + 直链图片），gallery-dl 则延期到 M2（见 GalleryDlEngine）。
 * 提取逻辑在 [NativeImageExtractor] 里（纯函数、可单测）；本类只负责
 * “引擎接口 + 路由判定”，真正的网络执行在壳工程。
 *
 * 已实现且可单测的部分：[supports]、[version]、[checkForUpdate]。
 * 未实现的部分明确抛 [NotImplementedError]，不返回假数据。
 */
class NativeImageEngine : Engine {

    override val id: EngineId = EngineId.NATIVE_IMAGE
    override val displayName: String = "native-image"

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
        // TODO(集成点): 壳工程实现——按 NativeImageExtractor.buildDownloadRequests
        // 生成请求列表，用 OkHttp 下载（复用 cookies.txt 的 Cookie 请求头与代理
        // 设置；断点续传用 Range；进度按“已完成张数/总张数”上报，不要伪造字节级进度）。
        TODO("接壳工程：OkHttp 按 ImageDownloadRequest 下载选中图片")
    }

    override fun cancel(taskId: String): Boolean {
        // TODO(集成点): 中断该 taskId 对应的 OkHttp 下载；无在途任务返回 false。
        return false
    }
}
