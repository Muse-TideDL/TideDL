package com.tidedl.app.util

import android.media.MediaCodecList
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.CheckResult
import com.tidedl.app.App
import com.tidedl.app.App.Companion.audioDownloadDir
import com.tidedl.app.App.Companion.context
import com.tidedl.app.App.Companion.videoDownloadDir
import com.tidedl.app.Downloader
import com.tidedl.app.Downloader.onProcessEnded
import com.tidedl.app.Downloader.onProcessStarted
import com.tidedl.app.Downloader.onTaskEnded
import com.tidedl.app.Downloader.onTaskError
import com.tidedl.app.Downloader.onTaskStarted
import com.tidedl.app.Downloader.toNotificationId
import com.tidedl.app.R
import com.tidedl.app.database.objects.CommandTemplate
import com.tidedl.app.database.objects.DownloadedVideoInfo
import com.tidedl.app.tidedl.TideDlCookieFiles
import com.tidedl.app.util.FileUtil.getArchiveFile
import com.tidedl.app.util.FileUtil.getConfigFile
import com.tidedl.app.util.FileUtil.getExternalTempDir
import com.tidedl.app.util.FileUtil.getFileName
import com.tidedl.app.util.FileUtil.getSdcardTempDir
import com.tidedl.app.util.FileUtil.moveFilesToSdcard
import com.tidedl.app.util.PreferenceUtil.getBoolean
import com.tidedl.app.util.PreferenceUtil.getInt
import com.tidedl.app.util.PreferenceUtil.getString
import com.tidedl.app.util.PreferenceUtil.updateBoolean
import com.tidedl.core.naming.FilenameBudget
import com.tidedl.core.naming.RenamePolicy
import com.tidedl.core.probe.ProbeCache
import com.tidedl.core.router.LinkRouter
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

object DownloadUtil {

    /**
     * TideDL Cookie 临时文件租借（由 App 在 Koin 启动后注入；预览/测试
     * 环境未注入时为 null，Cookie 相关调用一律降级为“无 Cookie”，不崩溃）。
     */
    var tideDlCookieFiles: TideDlCookieFiles? = null

    private val jsonFormat = Json { ignoreUnknownKeys = true }

    private const val TAG = "DownloadUtil"

    /** 第六轮耗时日志统一 tag（logcat 过滤 TideDlPerf 看点击各段耗时）。 */
    const val PERF_TAG = "TideDlPerf"

    /**
     * probe 原始 JSON 短时缓存（第六轮）：同一链接在一次点击流程里
     * 原先串行跑多次 --dump-single-json（取格式、抽图片、入队后
     * fetchInfo），每次都是 yt-dlp 冷启动 + 网络。缓存 5 分钟后，
     * 后续步骤与短时重复点击直接命中。只存成功结果；超大 JSON
     * （>4MB）不存，免得挤占内存。键含偏好哈希：改了格式/Cookie/
     * 代理等偏好即视为不同 probe，不会拿旧偏好的结果冒充。
     */
    private val probeCache = ProbeCache<String, String>()

    /** 超过此大小的 probe JSON 不进缓存（防大播放列表挤占内存）。 */
    private const val MAX_CACHED_PROBE_JSON_CHARS = 4 * 1024 * 1024

    private fun probeCacheKey(
        mode: String,
        url: String,
        playlistIndex: Int?,
        preferences: DownloadPreferences,
    ): String = "$mode|$url|${playlistIndex ?: ""}|${preferences.hashCode()}"

    /**
     * 为一次下载/probe 租借该站点的临时 cookies.txt。
     * 站点键与 vault 一致（站点 id，未知站用归一化域名）。无可用档案、
     * 未注入或解密失败时返回 null，调用方按“未登录”继续（不静默生成
     * 空文件，不回落到明文 cookies.txt）。
     */
    private fun leaseCookieFile(url: String): String? {
        val files = tideDlCookieFiles ?: run {
            Log.w(TAG, "TideDL Cookie 未注入，跳过 --cookies")
            return null
        }
        val siteKey = runCatching {
            val route = LinkRouter.route(url)
            route.site?.id
                ?: android.net.Uri.parse(route.normalizedUrl).host
                    ?.lowercase()?.removePrefix("www.")
                    ?.takeIf { it.isNotBlank() }
                ?: route.normalizedUrl
        }.getOrElse {
            Log.w(TAG, "解析 Cookie 站点失败：$url", it)
            return null
        }
        return runCatching { files.lease(siteKey) }
            .onFailure { Log.w(TAG, "租借 Cookie 临时文件失败（站点=$siteKey），本次下载不用 Cookie", it) }
            .getOrNull()
            .also {
                if (it == null) Log.i(TAG, "站点 $siteKey 无可用 Cookie 档案，本次下载不用 Cookie（需先在内置 WebView 登录导入）")
            }
    }

    private fun releaseCookieFile(path: String) {
        tideDlCookieFiles?.release(path)
    }


    /**
     * 标题字节预算 140B（第四轮修复）：旧值 200B 只截标题本身，
     * 拼上 ` [id]`、yt-dlp 格式后缀 `.fhls-audio-128000-Audio.mp4` 与
     * 分片后缀 `.part-Frag10.part` 后达 267 字节，超过 255 字节文件名
     * 上限（Errno 36）。140B 后事故用例总长 207 字节。自定义模板在
     * 下载执行前另过 [FilenameBudget.guardOutputTemplate] 兜底，
     * 旧版已存入偏好的 .200B 模板也会被压到预算内。
     */
    const val BASENAME = "%(title).140B"

    const val EXTENSION = ".%(ext)s"

    private const val ID = "[%(id)s]"

    private const val CLIP_TIMESTAMP = "%(section_start)d-%(section_end)d"

    const val OUTPUT_TEMPLATE_DEFAULT = BASENAME + EXTENSION

    const val OUTPUT_TEMPLATE_ID = "$BASENAME $ID$EXTENSION"

    private const val OUTPUT_TEMPLATE_CLIPS = "$BASENAME [$CLIP_TIMESTAMP]$EXTENSION"

    private const val OUTPUT_TEMPLATE_CHAPTERS =
        "chapter:$BASENAME/%(section_number)d - %(section_title).140B$EXTENSION"

    private const val OUTPUT_TEMPLATE_SPLIT = "$BASENAME/$OUTPUT_TEMPLATE_DEFAULT"

    private const val PLAYLIST_TITLE_SUBDIRECTORY_PREFIX = "%(playlist).150B/"

    private const val CROP_ARTWORK_COMMAND =
        """--ppa "ffmpeg: -c:v mjpeg -vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"""""

    /**
     * 播放列表/单视频 probe（--flat-playlist --dump-single-json）。
     * 返回 (解析结果, 原始 JSON)：原始 JSON 供 TideDL 预览抽图复用，
     * 不再为抽图二次 probe（第六轮）。结果走 probe 缓存，5 分钟内
     * 同链接同偏好重复点击直接命中。
     */
    @CheckResult
    fun getPlaylistOrVideoInfoWithJson(
        playlistURL: String,
        downloadPreferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<Pair<YoutubeDLInfo, String>> {
        val cacheKey = probeCacheKey("flat", playlistURL, null, downloadPreferences)
        probeCache.get(cacheKey)?.let { cached ->
            Log.i(PERF_TAG, "probe cache hit (flat) url=$playlistURL")
            return runCatching { parsePlaylistOrVideoInfo(cached) to cached }
        }
        val startedAt = SystemClock.elapsedRealtime()
        val cookieLease =
            if (downloadPreferences.cookies) leaseCookieFile(playlistURL) else null
        return try {
            YoutubeDL.runCatching {
                ToastUtil.makeToastSuspend(context.getString(R.string.fetching_playlist_info))
                val request = YoutubeDLRequest(playlistURL)
                with(request) {
                    addOption("--flat-playlist")
                    addOption("--dump-single-json")
                    addOption("-o", BASENAME)
                    addOption("-R", "1")
                    addOption("--socket-timeout", "5")
                    downloadPreferences.run {
                        if (extractAudio) {
                            addOption("-x")
                        }
                        applyFormatSorter(this, toFormatSorter())
                        if (proxy) {
                            enableProxy(proxyUrl)
                        }
                        if (forceIpv4) {
                            addOption("-4")
                        }
                        if (cookies) {
                            enableCookies(cookieLease, userAgentString)
                        }
                        if (restrictFilenames) {
                            addOption("--restrict-filenames")
                        }
                    }
                }
                val rawJson = execute(request, playlistURL).out
                if (rawJson.length <= MAX_CACHED_PROBE_JSON_CHARS) {
                    probeCache.put(cacheKey, rawJson)
                }
                parsePlaylistOrVideoInfo(rawJson) to rawJson
            }
        } finally {
            cookieLease?.let { releaseCookieFile(it) }
            Log.i(
                PERF_TAG,
                "probe (flat) url=$playlistURL took " +
                    "${SystemClock.elapsedRealtime() - startedAt}ms",
            )
        }
    }

    private fun parsePlaylistOrVideoInfo(rawJson: String): YoutubeDLInfo {
        val playlistInfo = jsonFormat.decodeFromString<PlaylistResult>(rawJson)
        return if (playlistInfo.type != "playlist") {
            jsonFormat.decodeFromString<VideoInfo>(rawJson)
        } else {
            playlistInfo
        }
    }

    @CheckResult
    fun getPlaylistOrVideoInfo(
        playlistURL: String,
        downloadPreferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<YoutubeDLInfo> =
        getPlaylistOrVideoInfoWithJson(playlistURL, downloadPreferences).map { it.first }

    /**
     * 组装一次 probe 请求（--dump-single-json / --dump-json）。
     * fetchVideoInfoFromUrl 与 fetchVideoInfoJsonFromUrl 共用，免得两处
     * 各写一份组装逻辑（阶段 1 待办：与下载请求的组装进一步合并）。
     */
    private fun DownloadPreferences.buildProbeRequest(
        url: String,
        playlistIndex: Int? = null,
        cookieLease: String? = null,
    ): YoutubeDLRequest =
        YoutubeDLRequest(url).apply {
            addOption("-o", BASENAME)
            if (restrictFilenames) {
                addOption("--restrict-filenames")
            }
            if (extractAudio) {
                addOption("-x")
            }
            applyFormatSorter(this@buildProbeRequest, toFormatSorter())
            if (cookies) {
                enableCookies(cookieLease, userAgentString)
            }
            if (proxy) {
                enableProxy(proxyUrl)
            }
            if (forceIpv4) {
                addOption("-4")
            }
            /*            if (debug) {
                addOption("-v")
            }*/
            if (autoSubtitle) {
                addOption("--write-auto-subs")
                if (!autoTranslatedSubtitles) {
                    addOption("--extractor-args", "youtube:skip=translated_subs")
                }
            }
            if (playlistIndex != null) {
                addOption("--playlist-items", playlistIndex)
                addOption("--dump-json")
            } else {
                addOption("--dump-single-json")
            }
            addOption("-R", "1")
            addOption("--no-playlist")
            addOption("--socket-timeout", "5")
        }

    /** 一次 probe 的同源产物：解析后的 VideoInfo + 原始 JSON（抽图用）。 */
    data class ProbeOutcome(val info: VideoInfo, val rawJson: String)

    /**
     * 单次 probe 同时拿 VideoInfo 与原始 JSON（第六轮核心优化）：
     * 旧流程取格式与抽图片各跑一次相同的 --dump-single-json，
     * 现在只跑一次、两边复用。原始 JSON 进短时缓存，入队后任务
     * fetchInfo、短时重复点击（改格式/重试）直接命中，不再起
     * yt-dlp 进程。失败不缓存，下次点击重新 probe。
     */
    @CheckResult
    fun probeVideoInfo(
        url: String,
        playlistIndex: Int? = null,
        taskKey: String? = null,
        preferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<ProbeOutcome> =
        fetchVideoInfoJsonFromUrl(url, playlistIndex, taskKey, preferences).map { rawJson ->
            ProbeOutcome(jsonFormat.decodeFromString<VideoInfo>(rawJson), rawJson)
        }

    @CheckResult
    fun fetchVideoInfoFromUrl(
        url: String,
        playlistIndex: Int? = null,
        taskKey: String? = null,
        preferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<VideoInfo> =
        probeVideoInfo(url, playlistIndex, taskKey, preferences).map { it.info }

    /**
     * probe 原始 JSON（--dump-single-json 原文，图片提取读 thumbnails
     * 必须用原文，VideoInfo 只有单个 thumbnail 字段）。走短时缓存：
     * 同链接同偏好 5 分钟内只真正跑一次 yt-dlp。
     */
    @CheckResult
    fun fetchVideoInfoJsonFromUrl(
        url: String,
        playlistIndex: Int? = null,
        taskKey: String? = null,
        preferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ): Result<String> {
        val cacheKey = probeCacheKey("full", url, playlistIndex, preferences)
        probeCache.get(cacheKey)?.let { cached ->
            Log.i(PERF_TAG, "probe cache hit url=$url")
            return Result.success(cached)
        }
        val startedAt = SystemClock.elapsedRealtime()
        val cookieLease = if (preferences.cookies) leaseCookieFile(url) else null
        return try {
            with(preferences) {
                runCatching {
                    YoutubeDL.getInstance()
                        .execute(buildProbeRequest(url, playlistIndex, cookieLease), taskKey, null)
                        .out
                }.onSuccess { rawJson ->
                    if (rawJson.length <= MAX_CACHED_PROBE_JSON_CHARS) {
                        probeCache.put(cacheKey, rawJson)
                    }
                }
            }
        } finally {
            cookieLease?.let { releaseCookieFile(it) }
            Log.i(
                PERF_TAG,
                "probe url=$url took ${SystemClock.elapsedRealtime() - startedAt}ms",
            )
        }
    }

    @Serializable
    data class DownloadPreferences(
        val extractAudio: Boolean,
        val createThumbnail: Boolean,
        val downloadPlaylist: Boolean,
        val subdirectoryExtractor: Boolean,
        val subdirectoryPlaylistTitle: Boolean,
        val commandDirectory: String,
        val downloadSubtitle: Boolean,
        val embedSubtitle: Boolean,
        val keepSubtitle: Boolean,
        val subtitleLanguage: String,
        val autoSubtitle: Boolean,
        val autoTranslatedSubtitles: Boolean,
        val convertSubtitle: Int,
        val concurrentFragments: Int,
        val sponsorBlock: Boolean,
        val sponsorBlockCategory: String,
        val cookies: Boolean,
        val aria2c: Boolean,
        val useCustomAudioPreset: Boolean,
        val audioFormat: Int,
        val audioQuality: Int,
        val convertAudio: Boolean,
        val formatSorting: Boolean,
        val sortingFields: String,
        val audioConvertFormat: Int,
        val videoFormat: Int,
        val formatIdString: String,
        val videoResolution: Int,
        val privateMode: Boolean,
        val rateLimit: Boolean,
        val maxDownloadRate: String,
        val privateDirectory: Boolean,
        val cropArtwork: Boolean,
        val sdcard: Boolean,
        val sdcardUri: String,
        val embedThumbnail: Boolean,
        val videoClips: List<VideoClip>,
        val splitByChapter: Boolean,
        val debug: Boolean,
        val proxy: Boolean,
        val proxyUrl: String,
        val newTitle: String,
        val userAgentString: String,
        val outputTemplate: String,
        val useDownloadArchive: Boolean,
        val embedMetadata: Boolean,
        val restrictFilenames: Boolean,
        val supportAv1HardwareDecoding: Boolean,
        val forceIpv4: Boolean,
        val mergeAudioStream: Boolean,
        val mergeToMkv: Boolean,
        // 第十轮每任务定时/精确裁剪（默认即时/快速裁剪；旧序列化数据
        // 缺字段时用默认值，兼容 MMKV 备份恢复）。
        val scheduledAtMillis: Long = 0L,
        val clipPrecise: Boolean = false,
    ) {
        companion object {
            val EMPTY =
                DownloadPreferences(
                    extractAudio = false,
                    createThumbnail = false,
                    downloadPlaylist = false,
                    subdirectoryExtractor = false,
                    subdirectoryPlaylistTitle = false,
                    commandDirectory = "",
                    downloadSubtitle = false,
                    embedSubtitle = false,
                    keepSubtitle = false,
                    subtitleLanguage = "",
                    autoSubtitle = false,
                    autoTranslatedSubtitles = false,
                    convertSubtitle = 0,
                    concurrentFragments = 0,
                    sponsorBlock = false,
                    sponsorBlockCategory = "",
                    cookies = false,
                    aria2c = false,
                    audioFormat = 0,
                    audioQuality = 0,
                    convertAudio = false,
                    formatSorting = false,
                    sortingFields = "",
                    audioConvertFormat = 0,
                    videoFormat = 0,
                    formatIdString = "",
                    videoResolution = 0,
                    privateMode = false,
                    rateLimit = false,
                    maxDownloadRate = "",
                    privateDirectory = false,
                    cropArtwork = false,
                    sdcard = false,
                    sdcardUri = "",
                    embedThumbnail = false,
                    videoClips = emptyList(),
                    splitByChapter = false,
                    debug = false,
                    proxy = false,
                    proxyUrl = "",
                    newTitle = "",
                    userAgentString = "",
                    outputTemplate = "",
                    useDownloadArchive = false,
                    embedMetadata = false,
                    restrictFilenames = false,
                    supportAv1HardwareDecoding = false,
                    forceIpv4 = false,
                    mergeAudioStream = false,
                    mergeToMkv = false,
                    useCustomAudioPreset = false,
                )

            fun createFromPreferences(): DownloadPreferences {
                val downloadSubtitle = SUBTITLE.getBoolean()
                val embedSubtitle = EMBED_SUBTITLE.getBoolean()
                return DownloadPreferences(
                    extractAudio = EXTRACT_AUDIO.getBoolean(),
                    createThumbnail = THUMBNAIL.getBoolean(),
                    downloadPlaylist = PLAYLIST.getBoolean(),
                    subdirectoryExtractor = SUBDIRECTORY_EXTRACTOR.getBoolean(),
                    subdirectoryPlaylistTitle = SUBDIRECTORY_PLAYLIST_TITLE.getBoolean(),
                    commandDirectory = COMMAND_DIRECTORY.getString(),
                    downloadSubtitle = downloadSubtitle,
                    embedSubtitle = embedSubtitle,
                    keepSubtitle = KEEP_SUBTITLE_FILES.getBoolean(),
                    subtitleLanguage = SUBTITLE_LANGUAGE.getString(),
                    autoSubtitle = AUTO_SUBTITLE.getBoolean(),
                    autoTranslatedSubtitles = AUTO_TRANSLATED_SUBTITLES.getBoolean(),
                    convertSubtitle = CONVERT_SUBTITLE.getInt(),
                    concurrentFragments = CONCURRENT.getInt(),
                    sponsorBlock = SPONSORBLOCK.getBoolean(),
                    sponsorBlockCategory = PreferenceUtil.getSponsorBlockCategories(),
                    cookies = COOKIES.getBoolean(),
                    aria2c = ARIA2C.getBoolean(),
                    useCustomAudioPreset = USE_CUSTOM_AUDIO_PRESET.getBoolean(),
                    audioFormat = AUDIO_FORMAT.getInt(),
                    audioQuality = AUDIO_QUALITY.getInt(),
                    convertAudio = AUDIO_CONVERT.getBoolean(),
                    formatSorting = FORMAT_SORTING.getBoolean(),
                    sortingFields = SORTING_FIELDS.getString(),
                    audioConvertFormat = PreferenceUtil.getAudioConvertFormat(),
                    videoFormat = PreferenceUtil.getVideoFormat(),
                    formatIdString = "",
                    videoResolution = PreferenceUtil.getVideoResolution(),
                    privateMode = PRIVATE_MODE.getBoolean(),
                    rateLimit = RATE_LIMIT.getBoolean(),
                    maxDownloadRate = PreferenceUtil.getMaxDownloadRate(),
                    privateDirectory = PRIVATE_DIRECTORY.getBoolean(),
                    cropArtwork = CROP_ARTWORK.getBoolean(),
                    sdcard = SDCARD_DOWNLOAD.getBoolean(),
                    sdcardUri = SDCARD_URI.getString(),
                    embedThumbnail = EMBED_THUMBNAIL.getBoolean(),
                    videoClips = emptyList(),
                    splitByChapter = false,
                    debug = DEBUG.getBoolean(),
                    proxy = PROXY.getBoolean(),
                    proxyUrl = PROXY_URL.getString(),
                    newTitle = "",
                    userAgentString =
                        USER_AGENT_STRING.run { if (USER_AGENT.getBoolean()) getString() else "" },
                    outputTemplate = OUTPUT_TEMPLATE.getString(),
                    useDownloadArchive = DOWNLOAD_ARCHIVE.getBoolean(),
                    embedMetadata = EMBED_METADATA.getBoolean(),
                    restrictFilenames = RESTRICT_FILENAMES.getBoolean(),
                    supportAv1HardwareDecoding = checkIfAv1HardwareAccelerated(),
                    forceIpv4 = FORCE_IPV4.getBoolean(),
                    mergeAudioStream = false,
                    mergeToMkv =
                        (downloadSubtitle && embedSubtitle) || MERGE_OUTPUT_MKV.getBoolean(),
                )
            }
        }
    }

    /**
     * 给请求加 --cookies（只接受 vault 租借的临时文件路径）与 UA 头。
     * cookieLease 为 null = 该站点无可用档案：不传 --cookies，不回落
     * 明文 cookies.txt（R2 禁令）；调用方已在 lease 时记了日志。
     */
    private fun YoutubeDLRequest.enableCookies(
        cookieLease: String?,
        userAgentString: String,
    ): YoutubeDLRequest =
        this.apply {
            if (cookieLease != null) {
                addOption("--cookies", cookieLease)
            }
            if (userAgentString.isNotEmpty()) {
                addOption("--add-header", "User-Agent:$userAgentString")
            }
        }

    private fun YoutubeDLRequest.enableProxy(proxyUrl: String): YoutubeDLRequest =
        this.addOption("--proxy", proxyUrl)

    private fun YoutubeDLRequest.useDownloadArchive(): YoutubeDLRequest =
        this.addOption("--download-archive", context.getArchiveFile().absolutePath)

    private fun YoutubeDLRequest.enableAria2c(): YoutubeDLRequest =
        this.addOption("--downloader", "libaria2c.so")

    private fun YoutubeDLRequest.addOptionsForVideoDownloads(
        downloadPreferences: DownloadPreferences
    ): YoutubeDLRequest =
        this.apply {
            downloadPreferences.run {
                addOption("--add-metadata")
                addOption("--no-embed-info-json")
                if (formatIdString.isNotEmpty()) {
                    addOption("-f", formatIdString)
                    if (mergeAudioStream) {
                        addOption("--audio-multistreams")
                    }
                } else {
                    applyFormatSorter(this, toFormatSorter())
                }
                if (downloadSubtitle) {
                    if (autoSubtitle) {
                        addOption("--write-auto-subs")
                        if (!autoTranslatedSubtitles) {
                            addOption("--extractor-args", "youtube:skip=translated_subs")
                        }
                    }
                    subtitleLanguage
                        .takeIf { it.isNotEmpty() }
                        ?.let { addOption("--sub-langs", it) }
                    if (embedSubtitle) {
                        addOption("--embed-subs")
                        if (keepSubtitle) {
                            addOption("--write-subs")
                        }
                    } else {
                        addOption("--write-subs")
                    }
                    when (convertSubtitle) {
                        CONVERT_ASS -> addOption("--convert-subs", "ass")
                        CONVERT_SRT -> addOption("--convert-subs", "srt")
                        CONVERT_VTT -> addOption("--convert-subs", "vtt")
                        CONVERT_LRC -> addOption("--convert-subs", "lrc")
                        else -> {}
                    }
                }
                if (mergeToMkv) {
                    addOption("--remux-video", "mkv")
                    addOption("--merge-output-format", "mkv")
                }
                if (embedThumbnail) {
                    addOption("--embed-thumbnail")
                }
                if (videoClips.isEmpty()) addOption("--embed-chapters")
            }
        }

    @CheckResult
    private fun DownloadPreferences.toAudioFormatSorter(): String =
        this.run {
            if (!useCustomAudioPreset) return@run ""
            val format =
                when (audioFormat) {
                    M4A -> "acodec:aac"
                    OPUS -> "acodec:opus"
                    else -> ""
                }
            val quality =
                when (audioQuality) {
                    HIGH -> "abr~192"
                    MEDIUM -> "abr~128"
                    LOW -> "abr~64"
                    else -> ""
                }
            return@run connectWithDelimiter(format, quality, delimiter = ",")
        }

    @CheckResult
    private fun DownloadPreferences.toVideoFormatSorter(): String =
        this.run {
            val format =
                when (videoFormat) {
                    FORMAT_COMPATIBILITY -> "proto,vcodec:h264,ext"
                    FORMAT_QUALITY ->
                        if (supportAv1HardwareDecoding) {
                            "vcodec:av01"
                        } else {
                            "vcodec:vp9.2"
                        }

                    else -> ""
                }
            val res =
                when (videoResolution) {
                    1 -> "res:2160"
                    2 -> "res:1440"
                    3 -> "res:1080"
                    4 -> "res:720"
                    5 -> "res:480"
                    6 -> "res:360"
                    7 -> "+res"
                    else -> ""
                }
            val sorter = if (videoFormat == FORMAT_COMPATIBILITY) {
                connectWithDelimiter(format, res, delimiter = ",")
            } else {
                connectWithDelimiter(res, format, delimiter = ",")
            }
            return@run sorter
        }

    private fun YoutubeDLRequest.applyFormatSorter(
        preferences: DownloadPreferences,
        sorter: String,
    ) =
        preferences.run {
            if (formatSorting && sortingFields.isNotEmpty()) addOption("-S", sortingFields)
            else if (sorter.isNotEmpty()) addOption("-S", sorter) else {}
        }

    @CheckResult
    fun DownloadPreferences.toFormatSorter(): String =
        connectWithDelimiter(
            this.toVideoFormatSorter(),
            this.toAudioFormatSorter(),
            delimiter = ",",
        )

    private fun YoutubeDLRequest.addOptionsForAudioDownloads(
        id: String,
        preferences: DownloadPreferences,
        playlistUrl: String,
    ): YoutubeDLRequest =
        this.apply {
            with(preferences) {
                addOption("-x")
                if (downloadSubtitle) {
                    addOption("--write-subs")

                    if (autoSubtitle) {
                        addOption("--write-auto-subs")
                        if (!autoTranslatedSubtitles) {
                            addOption("--extractor-args", "youtube:skip=translated_subs")
                        }
                    }
                    subtitleLanguage
                        .takeIf { it.isNotEmpty() }
                        ?.let { addOption("--sub-langs", it) }
                    when (convertSubtitle) {
                        CONVERT_ASS -> addOption("--convert-subs", "ass")
                        CONVERT_SRT -> addOption("--convert-subs", "srt")
                        CONVERT_VTT -> addOption("--convert-subs", "vtt")
                        CONVERT_LRC -> addOption("--convert-subs", "lrc")
                        else -> {}
                    }
                }
                if (formatIdString.isNotEmpty()) {
                    addOption("-f", formatIdString)
                    if (mergeAudioStream) {
                        addOption("--audio-multistreams")
                    }
                } else if (convertAudio) {
                    when (audioConvertFormat) {
                        CONVERT_MP3 -> {
                            addOption("--audio-format", "mp3")
                        }

                        CONVERT_M4A -> {
                            addOption("--audio-format", "m4a")
                        }
                    }
                } else {
                    applyFormatSorter(preferences, toAudioFormatSorter())
                }

                if (embedMetadata) {
                    addOption("--embed-metadata")
                    addOption("--embed-thumbnail")
                    addOption("--convert-thumbnails", "jpg")

                    if (cropArtwork) {
                        val configFile = context.getConfigFile(id)
                        FileUtil.writeContentToFile(CROP_ARTWORK_COMMAND, configFile)
                        addOption("--config", configFile.absolutePath)
                    }
                }
                addOption("--parse-metadata", "%(release_year,upload_date)s:%(meta_date)s")

                if (playlistUrl.isNotEmpty()) {
                    addOption("--parse-metadata", "%(album,playlist,title)s:%(meta_album)s")
                    addOption("--parse-metadata", "%(track_number,playlist_index)d:%(meta_track)s")
                } else {
                    addOption("--parse-metadata", "%(album,title)s:%(meta_album)s")
                }
            }
        }

    private fun insertInfoIntoDownloadHistory(
        videoInfo: VideoInfo,
        filePaths: List<String>,
    ): List<String> =
        filePaths.onEach {
            DatabaseUtil.insertInfo(videoInfo.toDownloadedVideoInfo(videoPath = it))
        }

    private fun VideoInfo.toDownloadedVideoInfo(
        id: Int = 0,
        videoPath: String,
    ): DownloadedVideoInfo =
        this.run {
            DownloadedVideoInfo(
                id = id,
                videoTitle = title,
                videoAuthor = uploader ?: channel ?: uploaderId.toString(),
                videoUrl = webpageUrl ?: originalUrl.toString(),
                thumbnailUrl = thumbnail.toHttpsUrl(),
                videoPath = videoPath,
                extractor = extractorKey,
            )
        }

    private fun insertSplitChapterIntoHistory(videoInfo: VideoInfo, filePaths: List<String>) =
        filePaths.onEach {
            DatabaseUtil.insertInfo(
                videoInfo.toDownloadedVideoInfo(videoPath = it).copy(videoTitle = it.getFileName())
            )
        }

    @CheckResult
    fun downloadVideo(
        videoInfo: VideoInfo? = null,
        playlistUrl: String = "",
        playlistItem: Int = 0,
        taskId: String,
        downloadPreferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Result<List<String>> {
        if (videoInfo == null)
            return Result.failure(Throwable(context.getString(R.string.fetch_info_error_msg)))

        val url =
            playlistUrl.ifEmpty {
                videoInfo.originalUrl
                    ?: videoInfo.webpageUrl
                    ?: return Result.failure(
                        Throwable(context.getString(R.string.fetch_info_error_msg))
                    )
            }
        // Stage-0 Cookie：执行前租借 vault 临时文件，执行完（无论成功失败）
        // 删除；无可用档案时不传 --cookies，不回落明文 cookies.txt。
        val cookieLease = if (downloadPreferences.cookies) leaseCookieFile(url) else null
        return try {
            with(downloadPreferences) {
                val request = YoutubeDLRequest(url)
                val pathBuilder = StringBuilder()
                val outputBuilder = StringBuilder()

                request
                    .apply {
                        addOption("--no-mtime")
                        // 第九轮暂停/继续：显式 --continue，暂停杀进程后
                        // .part 保留，继续时 yt-dlp 断点续传（默认虽开，
                        // 写死防上游/配置改动；分片与合并阶段边界见报告）。
                        addOption("--continue")
                        //                addOption("-v")
                        if (cookies) {
                            enableCookies(cookieLease, userAgentString)
                        }
                        if (restrictFilenames) {
                            addOption("--restrict-filenames")
                        }
                        if (proxy) {
                            enableProxy(proxyUrl)
                        }
                        if (forceIpv4) {
                            addOption("-4")
                        }
                        if (debug) {
                            addOption("-v")
                        }
                        if (useDownloadArchive) {
                            val archiveFile = context.getArchiveFile()
                            val archiveFileContent = archiveFile.readText()
                            if (archiveFileContent.contains("${videoInfo.extractor} ${videoInfo.id}")) {
                                return Result.failure(
                                    YoutubeDLException(
                                        context.getString(R.string.download_archive_error)
                                    )
                                )
                            } else {
                                useDownloadArchive()
                            }
                        }

                        if (rateLimit && maxDownloadRate.isNumberInRange(1, 1000000)) {
                            addOption("-r", "${maxDownloadRate}K")
                        }

                        if (playlistItem != 0 && downloadPlaylist) {
                            addOption("--playlist-items", playlistItem)
                            if (subdirectoryPlaylistTitle && !videoInfo.playlist.isNullOrEmpty()) {
                                outputBuilder.append(PLAYLIST_TITLE_SUBDIRECTORY_PREFIX)
                            }
                            //                    addOption("--compat-options",
                            // "no-youtube-unavailable-videos")
                        } else {
                            addOption("--no-playlist")
                        }

                        if (aria2c) {
                            enableAria2c()
                        } else if (concurrentFragments > 1) {
                            addOption("--concurrent-fragments", concurrentFragments)
                        }

                        if (extractAudio || (videoInfo.vcodec == "none")) {
                            if (privateDirectory) pathBuilder.append(App.privateDownloadDir)
                            else pathBuilder.append(audioDownloadDir)
                            addOptionsForAudioDownloads(
                                id = videoInfo.id,
                                preferences = downloadPreferences,
                                playlistUrl = playlistUrl,
                            )
                        } else {
                            if (privateDirectory) pathBuilder.append(App.privateDownloadDir)
                            else pathBuilder.append(videoDownloadDir)
                            addOptionsForVideoDownloads(downloadPreferences)
                        }
                        if (sponsorBlock) {
                            addOption("--sponsorblock-remove", sponsorBlockCategory)
                        }

                        if (createThumbnail) {
                            addOption("--write-thumbnail")
                            addOption("--convert-thumbnails", "png")
                        }
                        if (subdirectoryExtractor) {
                            pathBuilder.append("/${videoInfo.extractorKey}")
                        }

                        if (sdcard) {
                            addOption("-P", context.getSdcardTempDir(videoInfo.id).absolutePath)
                        } else {
                            addOption("-P", pathBuilder.toString())
                        }

                        videoClips.forEach {
                            addOption(
                                "--download-sections",
                                "*%d-%d".format(locale = Locale.US, it.start, it.end),
                            )
                        }
                        if (videoClips.isNotEmpty() && clipPrecise) {
                            // 精确裁剪：ffmpeg 在裁剪点重编码，起止精确到帧，
                            // 代价是慢且耗电；默认快速裁剪按关键帧切，
                            // 起点可能提前数秒（界面已明示）。
                            addOption("--force-keyframes-at-cuts")
                        }
                        if (newTitle.isNotEmpty()) {
                            // 改名执行层再清理一次（防旧偏好/直传带 / 等
                            // 路径分隔符把文件写进子目录）；口径见 RenamePolicy。
                            val stem = RenamePolicy.evaluate(newTitle).effective
                            if (stem.isNotEmpty()) {
                                addCommands(listOf("--replace-in-metadata", "title", ".+", stem))
                            }
                        }
                        if (Build.VERSION.SDK_INT > 23 && !sdcard)
                            addOption("-P", "temp:" + getExternalTempDir())

                        if (splitByChapter) {
                            addOption("-o", OUTPUT_TEMPLATE_CHAPTERS)
                            addOption("--split-chapters")
                        }

                        val output =
                            if (splitByChapter) {
                                OUTPUT_TEMPLATE_SPLIT
                            } else if (videoClips.isEmpty()) {
                                outputTemplate
                            } else {
                                OUTPUT_TEMPLATE_CLIPS
                            }

                        addOption("-o", FilenameBudget.guardOutputTemplate(outputBuilder.append(output).toString()))

                        for (s in request.buildCommand()) Log.d(TAG, s)
                    }
                    .runCatching {
                        YoutubeDL.getInstance()
                            .execute(request = this, processId = taskId, callback = progressCallback)
                    }
                    .onFailure { th ->
                        return if (
                            sponsorBlock &&
                                th.message?.contains("Unable to communicate with SponsorBlock API") ==
                                    true
                        ) {
                            th.printStackTrace()
                            onFinishDownloading(
                                preferences = this,
                                videoInfo = videoInfo,
                                downloadPath = pathBuilder.toString(),
                                sdcardUri = sdcardUri,
                            )
                        } else Result.failure(th)
                    }
                return onFinishDownloading(
                    preferences = this,
                    videoInfo = videoInfo,
                    downloadPath = pathBuilder.toString(),
                    sdcardUri = sdcardUri,
                )
            }
        } finally {
            cookieLease?.let { releaseCookieFile(it) }
        }
    }

    private fun onFinishDownloading(
        preferences: DownloadPreferences,
        videoInfo: VideoInfo,
        downloadPath: String,
        sdcardUri: String,
    ): Result<List<String>> =
        preferences.run {
            val fileName =
                preferences.newTitle.ifEmpty {
                    videoInfo.filename
                        ?: videoInfo.requestedDownloads?.firstOrNull()?.filename
                        ?: videoInfo.title
                }

            Log.d(TAG, "onFinishDownloading: $fileName")
            if (sdcard) {
                moveFilesToSdcard(
                        sdcardUri = sdcardUri,
                        tempPath = context.getSdcardTempDir(videoInfo.id),
                    )
                    .onSuccess {
                        if (privateMode) {
                            return Result.success(emptyList())
                        } else if (splitByChapter) {
                            insertSplitChapterIntoHistory(videoInfo, it)
                        } else {
                            insertInfoIntoDownloadHistory(videoInfo, it)
                        }
                    }
            } else {
                FileUtil.scanFileToMediaLibraryPostDownload(
                        title = fileName,
                        downloadDir = downloadPath,
                    )
                    .run {
                        if (privateMode) Result.success(emptyList())
                        else
                            Result.success(
                                if (splitByChapter) {
                                    insertSplitChapterIntoHistory(videoInfo, this)
                                } else {
                                    insertInfoIntoDownloadHistory(videoInfo, this)
                                }
                            )
                    }
            }
        }

    @CheckResult
    fun executeCustomCommandTask(
        urlString: String,
        taskId: String,
        template: CommandTemplate,
        preferences: DownloadPreferences,
        progressCallback: ((Float, Long, String) -> Unit),
    ): Result<YoutubeDLResponse> {
        val urlList = urlString.split(Regex("[\n ]")).filter { it.isNotBlank() }
        // 自定义命令也走 vault：多链接时只取首条的站点（Cookie 按站点隔离）。
        val cookieLease =
            if (preferences.cookies) urlList.firstOrNull()?.let { leaseCookieFile(it) } else null
        return try {
            val request =
                with(preferences) {
                    YoutubeDLRequest(urlList).apply {
                        commandDirectory.takeIf { it.isNotEmpty() }?.let { addOption("-P", it) }
                        addOption("--newline")
                        if (aria2c) {
                            enableAria2c()
                        }
                        if (useDownloadArchive) {
                            useDownloadArchive()
                        }
                        if (restrictFilenames) {
                            addOption("--restrict-filenames")
                        }
                        addOption(
                            "--config-locations",
                            FileUtil.writeContentToFile(template.template, context.getConfigFile())
                                .absolutePath,
                        )
                        if (cookies) {
                            enableCookies(cookieLease, userAgentString)
                        }
                    }
                }

            runCatching {
                YoutubeDL.getInstance()
                    .execute(request = request, processId = taskId, callback = progressCallback)
            }
        } finally {
            cookieLease?.let { releaseCookieFile(it) }
        }
    }

    suspend fun executeCommandInBackground(
        url: String,
        template: CommandTemplate = PreferenceUtil.getTemplate(),
        downloadPreferences: DownloadPreferences = DownloadPreferences.createFromPreferences(),
    ) {
        downloadPreferences.run {
            val taskId = Downloader.makeKey(url = url, templateName = template.name)
            val notificationId = taskId.toNotificationId()
            val urlList = url.split(Regex("[\n ]")).filter { it.isNotBlank() }
            // 自定义命令也走 vault：多链接时只取首条的站点（Cookie 按站点隔离）。
            val cookieLease =
                if (cookies) urlList.firstOrNull()?.let { leaseCookieFile(it) } else null

            ToastUtil.makeToastSuspend(context.getString(R.string.start_execute))
            try {
                val request =
                    YoutubeDLRequest(urlList).apply {
                        commandDirectory.takeIf { it.isNotEmpty() }?.let { addOption("-P", it) }
                        addOption("--newline")
                        if (aria2c) {
                            enableAria2c()
                        }
                        if (useDownloadArchive) {
                            useDownloadArchive()
                        }
                        if (restrictFilenames) {
                            addOption("--restrict-filenames")
                        }
                        addOption(
                            "--config-locations",
                            FileUtil.writeContentToFile(template.template, context.getConfigFile())
                                .absolutePath,
                        )
                        if (cookies) {
                            enableCookies(cookieLease, userAgentString)
                        }
                    }

                onProcessStarted()
                withContext(Dispatchers.Main) { onTaskStarted(template, url) }
                runCatching {
                        val response =
                            YoutubeDL.getInstance().execute(request = request, processId = taskId) {
                                progress,
                                _,
                                text ->
                                NotificationUtil.makeNotificationForCustomCommand(
                                    notificationId = notificationId,
                                    taskId = taskId,
                                    progress = progress.toInt(),
                                    templateName = template.name,
                                    taskUrl = url,
                                    text = text,
                                )
                                Downloader.updateTaskOutput(
                                    template = template,
                                    url = url,
                                    line = text,
                                    progress = progress,
                                )
                            }
                        onTaskEnded(template, url, response.out + "\n" + response.err)
                    }
                    .onFailure {
                        it.printStackTrace()
                        if (it is YoutubeDL.CanceledException) return@onFailure
                        it.message.run {
                            if (isNullOrEmpty()) onTaskEnded(template, url)
                            else onTaskError(this, template, url)
                        }
                    }
                onProcessEnded()
            } finally {
                cookieLease?.let { releaseCookieFile(it) }
            }
        }
    }

    private fun checkIfAv1HardwareAccelerated(): Boolean {
        if (PreferenceUtil.containsKey(AV1_HARDWARE_ACCELERATED)) {
            return AV1_HARDWARE_ACCELERATED.getBoolean()
        } else {
            val res =
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    false
                } else {
                    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                        info.supportedTypes.any { it.equals("video/av01", ignoreCase = true) } &&
                            info.isHardwareAccelerated
                    }
                }
            AV1_HARDWARE_ACCELERATED.updateBoolean(res)
            return res
        }
    }
}
