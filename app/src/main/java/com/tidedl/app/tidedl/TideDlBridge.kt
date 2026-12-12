package com.tidedl.app.tidedl

import android.content.Context
import android.util.Log
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.FileUtil.getArchiveFile
import com.tidedl.app.util.CONVERT_ASS
import com.tidedl.app.util.CONVERT_LRC
import com.tidedl.app.util.CONVERT_M4A
import com.tidedl.app.util.CONVERT_SRT
import com.tidedl.app.util.CONVERT_VTT
import com.tidedl.app.util.VideoInfo
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.MixedPostSplitter
import com.tidedl.core.engine.ProbeResult
import com.tidedl.core.engine.SplitPlan
import com.tidedl.core.engine.YtDlpEngine
import com.tidedl.core.integration.ArgsDiffChecker
import com.tidedl.core.integration.NamingBridge
import com.tidedl.core.integration.SealOptionsMapper
import com.tidedl.core.integration.SealPreferencesInput
import com.tidedl.core.integration.SealPreviewMapper
import com.tidedl.core.preview.PreviewModel
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind
import com.tidedl.core.image.ImageEntryPolicy
import com.tidedl.core.image.M1GalleryCheck
import com.tidedl.core.image.M1GallerySupport
import com.tidedl.core.image.UnsupportedGalleryNotice
import com.tidedl.core.router.RouteResult

private const val TAG = "TideDlBridge"

/**
 * Stage-0 外壳桥接层：Seal 壳与 tidedl-core 之间的薄适配器。
 *
 * 职责（M1_INTEGRATION.md §2，阶段 0）：
 * - 入口路由：每个进下载弹窗的链接先过 LinkRouter（分类/归一化/兜底提示）。
 * - 预览映射：DownloadUtil probe 出的 VideoInfo（+ 原文 JSON）→
 *   tidedl-core ProbeResult / PreviewModel / 混合帖子 SplitPlan。
 * - 参数对照：入队时用 YtDlpEngine.buildCommandArgs 生成参数并做
 *   ArgsDiffChecker 校验、记日志；只对照、不执行。
 * - 命名建议：按 NamingTemplate 渲染“将保存为”路径，供预览页展示。
 * - Cookie：vault 临时文件 writer（cacheDir 随机名，用后删除）。
 *
 * 明确不做的事（阶段 0 禁令）：不调 QueueScheduler / TaskStore、
 * 不直接执行 buildCommandArgs 的产出、不碰 DownloadUtil 的执行路径。
 */
class TideDlBridge(
    private val context: Context,
    val cookieVault: CookieVault,
    private val ytDlpEngine: YtDlpEngine = YtDlpEngine(),
) {

    /** 入口路由：分类 + 归一化 + 兜底提示。失败不抛异常，返回 UNSUPPORTED。 */
    fun route(url: String): RouteResult = LinkRouter.route(url)

    /**
     * 由路由结果与 probe 产物拼预览。
     * @param rawDumpJson 同一次 --dump-single-json 的原文（可空；无则只做视频预览）。
     * @return Triple(ProbeResult, PreviewModel, SplitPlan?)；混合帖才有 SplitPlan。
     */
    fun buildPreview(
        route: RouteResult,
        videoInfo: VideoInfo,
        rawDumpJson: String?,
    ): Triple<ProbeResult, PreviewModel, SplitPlan?> {
        val input = SealPreviewMapper.SealProbeInput(
            sourceUrl = route.normalizedUrl,
            siteId = route.site?.id,
            title = videoInfo.title.ifBlank { null },
            author = videoInfo.uploader ?: videoInfo.channel,
            thumbnailUrl = videoInfo.thumbnail,
            durationSeconds = videoInfo.duration?.toLong(),
            formats = (videoInfo.formats ?: emptyList()).map { format ->
                SealPreviewMapper.SealFormatInput(
                    formatId = format.formatId,
                    formatNote = format.formatNote,
                    ext = format.ext,
                    vcodec = format.vcodec,
                    acodec = format.acodec,
                    width = format.width,
                    height = format.height,
                    fileSize = format.fileSize,
                    fileSizeApprox = format.fileSizeApprox,
                )
            },
            rawDumpJson = rawDumpJson,
            expectedImageCount = null,
        )
        val probe = SealPreviewMapper.toProbeResult(input)
        val preview = SealPreviewMapper.toPreviewModel(input)
        // 混合帖拆成视频 + 图片两个子任务；纯图集走 single() 生成一个
        // NATIVE_IMAGE 任务（M2 延期站点返回空计划 + 提示，不建任务）。
        // 第五轮：只要预览里有图片就给拆分计划（用户选「图片」类型解析
        // 普通帖子时也一样），不再只认路由判定的混合帖/图集。
        val splitPlan = when {
            route.kind == MediaKind.MIXED_POST || route.kind == MediaKind.GALLERY ||
                preview.images.isNotEmpty() -> {
                val imageOnlyPlan = route.kind == MediaKind.GALLERY ||
                    (route.kind != MediaKind.MIXED_POST && preview.videoFormats.isEmpty())
                val parent = DownloadTask.newQueued(
                    sourceUrl = route.normalizedUrl,
                    normalizedUrl = route.normalizedUrl,
                    engine = if (imageOnlyPlan) EngineId.NATIVE_IMAGE else EngineId.YTDLP,
                    type = if (imageOnlyPlan) MediaKind.GALLERY else route.kind,
                    siteId = route.site?.id,
                    title = videoInfo.title.ifBlank { null },
                    author = videoInfo.uploader ?: videoInfo.channel,
                    thumbnailUrl = videoInfo.thumbnail,
                    postId = videoInfo.id.ifBlank { null },
                )
                if (route.kind == MediaKind.MIXED_POST && !imageOnlyPlan) {
                    MixedPostSplitter.split(probe, parent).also { plan ->
                        Log.d(TAG, "混合帖拆分：group=${plan.groupId} 子任务=${plan.subtasks.size} " +
                            "警告=${plan.warnings}")
                    }
                } else {
                    MixedPostSplitter.single(probe, parent)
                }
            }
            else -> null
        }
        return Triple(probe, preview, splitPlan)
    }

    /** 图片入口自动识别提示（配置页/粘贴框共用，见 ImageEntryPolicy）。 */
    fun imageHint(route: RouteResult): ImageEntryPolicy.HintResult =
        ImageEntryPolicy.hintFor(route)

    /** 延期站点（Pixiv 等）提示；非延期返回 null。 */
    fun deferredNotice(route: RouteResult): UnsupportedGalleryNotice? =
        (M1GallerySupport.check(route) as? M1GalleryCheck.Deferred)?.notice

    /**
     * 纯图片预览（直链图片 / probe 失败后图片兜底）：不依赖 yt-dlp 格式，
     * 用合成 VideoInfo 走同一条 buildPreview，图片勾选与入队路径不变。
     */
    fun buildImageOnlyPreview(
        route: RouteResult,
        rawDumpJson: String?,
        title: String? = null,
    ): Triple<ProbeResult, PreviewModel, SplitPlan?> {
        val info = VideoInfo(
            id = route.postId ?: "",
            title = title ?: route.site?.displayName ?: "",
            formats = emptyList(),
            webpageUrl = route.normalizedUrl,
            originalUrl = route.normalizedUrl,
        )
        return buildPreview(route, info, rawDumpJson)
    }

    /** 由预览模型的已勾选图片生成下载请求（只含 selected=true 的项）。 */
    fun buildImageRequests(
        previewModel: PreviewModel,
        postId: String?,
        siteId: String?,
    ): List<com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest> =
        com.tidedl.core.image.NativeImageExtractor.buildDownloadRequests(
            previewModel.selectedImages,
            postId,
            siteId,
        )

    /** DownloadPreferences → DownloadOptions（P0 字段，Q-11）。 */
    fun mapPreferences(
        preferences: DownloadUtil.DownloadPreferences,
    ): DownloadOptions {
        val sorter = with(DownloadUtil) { preferences.toFormatSorter() }
        return SealOptionsMapper.toDownloadOptions(
            SealPreferencesInput(
                audioOnly = preferences.extractAudio,
                selectedFormatId = preferences.formatIdString,
                formatSorter = sorter,
                audioFormat = if (preferences.audioConvertFormat == CONVERT_M4A) "m4a" else "mp3",
                subtitleLangs = preferences.subtitleLanguage
                    .split(",").map { it.trim() }.filter { it.isNotEmpty() },
                embedSubtitles = preferences.embedSubtitle,
                autoSubtitles = preferences.autoSubtitle,
                autoTranslatedSubtitles = preferences.autoTranslatedSubtitles,
                convertSubtitleFormat = when (preferences.convertSubtitle) {
                    CONVERT_ASS -> "ass"
                    CONVERT_SRT -> "srt"
                    CONVERT_VTT -> "vtt"
                    CONVERT_LRC -> "lrc"
                    else -> null
                },
                embedThumbnail = preferences.embedThumbnail,
                writeThumbnail = preferences.createThumbnail,
                cookieProfileId = null, // 档案 id 在下载执行时按站点查 vault，不由偏好携带
                useAria2c = preferences.aria2c,
                concurrentFragments = preferences.concurrentFragments.takeIf { it > 0 },
                downloadArchiveFilePath = if (preferences.useDownloadArchive) {
                    context.getArchiveFile().absolutePath
                } else {
                    null
                },
                sponsorBlockCategories = if (preferences.sponsorBlock) {
                    preferences.sponsorBlockCategory.takeIf { it.isNotBlank() }
                } else {
                    null
                },
                maxDownloadRateKbps = if (preferences.rateLimit) {
                    preferences.maxDownloadRate.toIntOrNull()
                } else {
                    null
                },
                proxyUrl = if (preferences.proxy) preferences.proxyUrl else null,
                forceIpv4 = preferences.forceIpv4,
                restrictFilenames = preferences.restrictFilenames,
                embedMetadata = preferences.embedMetadata,
                debug = preferences.debug,
            )
        )
    }

    /**
     * 入队时对照校验：为该任务生成 yt-dlp 参数并做不变量检查，记日志。
     * 只对照、不执行；返回校验问题（空 = 通过）。
     */
    fun checkEnqueueArgs(
        sourceUrl: String,
        kind: MediaKind,
        preferences: DownloadUtil.DownloadPreferences,
        outputDir: String,
        outputTemplate: String,
    ): List<ArgsDiffChecker.ArgIssue> {
        val engine = when (kind) {
            MediaKind.GALLERY, MediaKind.MIXED_POST -> EngineId.NATIVE_IMAGE
            else -> EngineId.YTDLP
        }
        val task = DownloadTask.newQueued(
            sourceUrl = sourceUrl,
            normalizedUrl = sourceUrl,
            engine = engine,
            type = kind,
        )
        val options = mapPreferences(preferences)
        val args = ytDlpEngine.buildCommandArgs(
            task = task,
            outputDir = outputDir,
            outputTemplate = outputTemplate,
            options = options,
        )
        Log.d(TAG, "TideDL 参数对照（仅对照，不执行）：${args.joinToString(" ")}")
        val issues = ArgsDiffChecker.checkGenerated(args)
        issues.forEach { Log.w(TAG, "参数校验 ${it.severity} ${it.arg}：${it.message}") }
        return issues
    }

    /** 按命名模板渲染“将保存为”路径（仅展示用，实际下载仍用 yt-dlp -o 模板）。 */
    fun suggestedOutputPath(videoInfo: VideoInfo, audioOnly: Boolean): String {
        val quality = videoInfo.formats
            ?.filter { it.containsVideo() }
            ?.mapNotNull { it.height?.toInt() }
            ?.maxOrNull()?.let { "${it}p" }
        val ext = if (audioOnly) {
            "mp3"
        } else {
            videoInfo.ext.ifBlank {
                videoInfo.requestedDownloads?.firstOrNull()?.ext ?: "mp4"
            }
        }
        return if (audioOnly) {
            NamingBridge.suggestedAudioPath(
                title = videoInfo.title,
                author = videoInfo.uploader ?: videoInfo.channel,
                date = videoInfo.uploadDate,
                ext = ext,
            )
        } else {
            NamingBridge.suggestedVideoPath(
                title = videoInfo.title,
                author = videoInfo.uploader ?: videoInfo.channel,
                date = videoInfo.uploadDate,
                quality = quality,
                ext = ext,
            )
        }
    }

    /** Cookie vault 的站点隔离键：站点 id，未知站用归一化域名。 */
    fun cookieSiteKey(url: String): String {
        val route = LinkRouter.route(url)
        return route.site?.id ?: run {
            // 归一化域名：去 www.、小写；解析失败时用归一化链接本身。
            val host = runCatching {
                android.net.Uri.parse(route.normalizedUrl).host
            }.getOrNull()?.lowercase()?.removePrefix("www.")
            host?.takeIf { it.isNotBlank() } ?: route.normalizedUrl
        }
    }
}
