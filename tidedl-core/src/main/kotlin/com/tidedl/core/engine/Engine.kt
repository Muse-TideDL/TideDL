package com.tidedl.core.engine

import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.MediaKind

/**
 * 引擎抽象（计划书第 3 章“双内核方案”，M1 起为三引擎：yt-dlp 负责音视频，
 * 原生图片提取器负责 X/Instagram/直链图片，gallery-dl 延期到 M2 只留骨架）。
 *
 * 用户不需要知道 yt-dlp 和 gallery-dl 的区别：上层只跟 [Engine] 说话，
 * 路由层（LinkRouter）决定用哪个引擎，混合帖子由 [MixedPostSplitter]
 * 拆成多引擎子任务。
 *
 * 本文件只用 Kotlin 标准库：没有协程、没有 Android 类型。
 * 真实引擎实现里，异步进度用回调（[ProgressListener]）而不是 Flow，
 * 以便本模块保持纯 Kotlin；接入 Seal 壳时再包一层 Flow/StateFlow。
 */

/** 引擎标识。NATIVE_IMAGE = M1 原生图片提取器（见 NativeImageEngine）。 */
enum class EngineId { YTDLP, GALLERYDL, NATIVE_IMAGE }

/** 预览 / 下载失败的分类错误。UI 按 [code] 给“人话”提示与下一步按钮。 */
enum class ErrorCode {
    NETWORK,           // 网络问题：重试
    NEED_LOGIN,        // 需要登录：引导 WebView 登录导入 Cookie
    REGION_BLOCKED,    // 地区限制：如实提示，不承诺绕过
    NOT_FOUND,         // 链接失效 / 内容已删除
    UNSUPPORTED_URL,   // 引擎不支持该链接
    KERNEL_OUTDATED,   // 内核过期：提示更新内核后重试（计划书第 7 章）
    STORAGE_FULL,      // 存储空间不足
    CANCELLED,         // 用户取消（不算失败）
    UNKNOWN,
}

data class EngineError(
    val code: ErrorCode,
    val message: String,
    /** 是否值得自动/手动重试。NEED_LOGIN、NOT_FOUND 等不可重试。 */
    val recoverable: Boolean,
    /** 给 UI 的下一步建议，如“更新内核后重试”。 */
    val suggestedAction: String? = null,
)

/** probe 返回的单个媒体项：视频流、图片、音频各算一项。 */
data class MediaItem(
    val id: String,
    val kind: MediaKind,
    /** 该项的直链或引擎内部引用；下载时由引擎解析，不直接暴露给 UI。 */
    val sourceRef: String,
    val title: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val fileSizeBytes: Long? = null,
    val ext: String? = null,
    /** 该项建议走哪个引擎（混合帖子拆分就按这个字段分）。 */
    val preferredEngine: EngineId,
)

/** probe 返回的可选格式（画质 / 编码 / 大小），供预览页的格式选择器用。 */
data class FormatOption(
    val id: String,          // yt-dlp format id，如 "137+140"；gallery-dl 为空
    val label: String,       // 如 "1080p · H.264 · 约 320 MB"
    val ext: String,
    val width: Int? = null,
    val height: Int? = null,
    val fileSizeBytes: Long? = null,
    val isAudioOnly: Boolean = false,
)

/** probe 的完整结果：一个链接对应一次预览。 */
data class ProbeResult(
    val sourceUrl: String,
    val siteId: String?,
    val title: String?,
    val author: String?,
    val thumbnailUrl: String? = null,
    val durationSeconds: Long? = null,
    /** 媒体清单：单视频为 1 项；图集为 N 项；混合帖子为图片+视频多项。 */
    val mediaItems: List<MediaItem> = emptyList(),
    /** 可选格式列表；图集通常为空（原图优先，无画质可选）。 */
    val formats: List<FormatOption> = emptyList(),
    val isPlaylist: Boolean = false,
    /** 播放列表的条目数（isPlaylist 时有意义；条目本身按需分页 probe）。 */
    val playlistCount: Int? = null,
    /** 原图判定：true 表示已拿到原图字段，非缩略图（计划书第 7 章）。 */
    val isOriginalQuality: Boolean = false,
)

sealed interface ProbeOutcome {
    data class Success(val result: ProbeResult) : ProbeOutcome
    data class Failure(val error: EngineError) : ProbeOutcome
}

/** 下载进度回调的载荷；totalBytes 为 null 表示未知总大小。 */
data class DownloadProgress(
    val taskId: String,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val speedBytesPerSec: Long? = null,
    val etaSeconds: Long? = null,
    /** 引擎原样透传的状态文本（如 "Merging formats"），供日志用。 */
    val stateText: String? = null,
) {
    /** 0.0~1.0；未知总大小时为 null，UI 显示不定进度。 */
    val fraction: Float?
        get() = if (totalBytes != null && totalBytes > 0) {
            (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        } else {
            null
        }
}

typealias ProgressListener = (DownloadProgress) -> Unit

/** 用户在预览页确认后的下载选项。 */
data class DownloadOptions(
    val audioOnly: Boolean = false,
    /** 用户选中的 format id；null = 引擎默认（最佳可用画质 / 原图）。 */
    val selectedFormatId: String? = null,
    /**
     * yt-dlp `-S` 格式排序器，如 "res:1080,vcodec:h264"。
     * 只在 [selectedFormatId] 为 null 时生效（与 Seal 的 applyFormatSorter 一致：
     * 显式 -f 优先，排序器不叠加）。null/空白 = 不传 -S。
     * Q-13 闭合项：对应 Seal `DownloadPreferences.toFormatSorter()` 的产出，
     * 排序器字符串本身由调用方（偏好映射层）算出，本模块只负责透传。
     */
    val formatSorter: String? = null,
    /** 仅音频时的输出格式，默认 mp3；Seal 的 convertAudio 只认 mp3/m4a。 */
    val audioFormat: String = "mp3",
    val subtitleLangs: List<String> = emptyList(),
    val embedSubtitles: Boolean = false,
    /** 自动字幕：`--write-auto-subs`（仅 subtitleLangs 非空时生效）。 */
    val autoSubtitles: Boolean = false,
    /** 自动字幕是否包含机器翻译字幕；false 时加 `--extractor-args youtube:skip=translated_subs`。 */
    val autoTranslatedSubtitles: Boolean = false,
    /** 字幕转码格式，只认 ass/srt/vtt/lrc，其余值忽略（与 Seal 的 convertSubtitle 一致）。 */
    val convertSubtitleFormat: String? = null,
    val embedThumbnail: Boolean = false,
    /** 写缩略图文件：`--write-thumbnail --convert-thumbnails png`。 */
    val writeThumbnail: Boolean = false,
    val cookieProfileId: String? = null,
    /** 播放列表范围，如 "1-20"；null = 全部。 */
    val playlistRange: String? = null,
    /** 高级用户自定义参数（原样透传，UI 上折叠隐藏）。 */
    val customArgs: List<String> = emptyList(),
    val maxRetries: Int = 3,
    /**
     * aria2c 外部下载器：`--downloader libaria2c.so`。
     * 与 [concurrentFragments] 互斥，Seal 的规则是 aria2c 优先、
     * 否则才用并发分片（见 DownloadUtil.downloadVideo）。
     */
    val useAria2c: Boolean = false,
    /** 并发分片数：仅 useAria2c=false 且 >1 时传 `--concurrent-fragments`。 */
    val concurrentFragments: Int? = null,
    /**
     * 下载归档文件绝对路径：`--download-archive <path>`。
     * 与 Cookie 路径一样，本函数只读路径、不碰文件；
     * Seal 在执行前还会预查归档里是否已有该视频（已下载则拒绝），
     * 那一步仍留在 DownloadUtil，不属于本映射。
     */
    val downloadArchiveFilePath: String? = null,
    /** SponsorBlock 去除分类，如 "default"：`--sponsorblock-remove <分类>`。 */
    val sponsorBlockCategories: String? = null,
    /** 限速（KB/s）：仅 1..1_000_000 时传 `-r <N>K`（Seal 的取值范围校验）。 */
    val maxDownloadRateKbps: Int? = null,
    /** 代理地址：`--proxy <url>`，空白忽略。 */
    val proxyUrl: String? = null,
    /** 强制 IPv4：`-4`。 */
    val forceIpv4: Boolean = false,
    /** 限制文件名：`--restrict-filenames`。 */
    val restrictFilenames: Boolean = false,
    /**
     * 音频元数据嵌入：仅 audioOnly 时生效，
     * `--embed-metadata --embed-thumbnail --convert-thumbnails jpg`。
     * 视频不需要它：视频分支按 Seal 惯例恒加 `--add-metadata`。
     */
    val embedMetadata: Boolean = false,
    /** 调试：`-v`。 */
    val debug: Boolean = false,
)

/** 可取消的下载句柄；调用方持有它以便在取消/暂停时中断引擎。 */
interface DownloadHandle {
    val taskId: String
    fun cancel()
}

/** 内核版本信息（Engine.version / updateCheck 共用）。 */
data class EngineVersionInfo(
    val engine: EngineId,
    val currentVersion: String,
    val latestVersion: String?,
    val updateAvailable: Boolean,
)

/**
 * 引擎接口：两个真实引擎（[YtDlpEngine]、[GalleryDlEngine]）都实现它。
 *
 * 约定：
 * - [probe] 只做“预览解析”，不写文件；5 秒内出预览是体验目标，
 *   超时由调用方按 TaskStateMachine 置 FAILED(NETWORK)。
 * - [download] 是同步阻塞调用：由调用方的后台线程/前台服务驱动，
 *   通过 [ProgressListener] 回报进度；返回后即视为该任务的一次执行结束。
 * - [cancel] 尽力中断一次正在执行的下载；已完成的任务返回 false。
 */
interface Engine {
    val id: EngineId
    val displayName: String

    /** 该引擎是否声称支持这个链接（路由层已判过，这里是二次确认）。 */
    fun supports(url: String): Boolean

    /** 本地已安装的内核版本，如 "2026.12.01"；未安装返回 "not installed"。 */
    fun version(): String

    /** 检查内核是否有新版本（不下载）。网络失败时返回 updateAvailable=false。 */
    fun checkForUpdate(): EngineVersionInfo

    fun probe(url: String, options: DownloadOptions = DownloadOptions()): ProbeOutcome

    fun download(
        task: DownloadTask,
        outputDir: String,
        options: DownloadOptions = DownloadOptions(),
        listener: ProgressListener = {},
    ): DownloadHandle

    fun cancel(taskId: String): Boolean
}
