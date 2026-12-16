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
import com.tidedl.app.tidedl.NativeInitGate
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
import com.tidedl.core.queue.SubtitleBurnPolicy
import com.tidedl.core.router.LinkRouter
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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

    /**
     * alpha.14 缓存键收窄：旧键含整个 DownloadPreferences.hashCode()，
     * 改名（newTitle）、定时（scheduledAtMillis）、裁剪（videoClips）
     * 等与 probe 无关的字段一变就 cache miss，白跑一次 yt-dlp 冷启动。
     * 现在只含 buildProbeRequest / flat probe 实际用到的字段：
     * extractAudio、restrictFilenames、格式排序（formatSorting/
     * sortingFields + toFormatSorter 的输入 videoFormat/videoResolution/
     * supportAv1HardwareDecoding/useCustomAudioPreset/audioFormat/
     * audioQuality）、cookies+userAgentString、proxy+proxyUrl、
     * forceIpv4、autoSubtitle+autoTranslatedSubtitles。
     * 开关关闭时其从属字段归一化为空，避免无效区分。
     */
    private fun probeCacheKey(
        mode: String,
        url: String,
        playlistIndex: Int?,
        preferences: DownloadPreferences,
    ): String {
        val p = preferences
        val relevant = listOf(
            p.extractAudio,
            p.restrictFilenames,
            p.formatSorting,
            if (p.formatSorting) p.sortingFields else "",
            p.videoFormat,
            p.videoResolution,
            p.supportAv1HardwareDecoding,
            p.useCustomAudioPreset,
            if (p.useCustomAudioPreset) p.audioFormat else 0,
            if (p.useCustomAudioPreset) p.audioQuality else 0,
            p.cookies,
            if (p.cookies) p.userAgentString else "",
            p.proxy,
            if (p.proxy) p.proxyUrl else "",
            p.forceIpv4,
            p.autoSubtitle,
            if (p.autoSubtitle) p.autoTranslatedSubtitles else true,
        )
        return "$mode|$url|${playlistIndex ?: ""}|" +
            relevant.joinToString(separator = "\u0001")
    }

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
        // 第十一轮订阅检查：后台静默（不 toast）+ 条目上限（不全量拉）。
        showToast: Boolean = true,
        playlistEnd: Int? = null,
    ): Result<Pair<YoutubeDLInfo, String>> {
        val cacheKey = probeCacheKey("flat${playlistEnd ?: ""}", playlistURL, null, downloadPreferences)
        probeCache.get(cacheKey)?.let { cached ->
            Log.i(PERF_TAG, "probe cache hit (flat) url=$playlistURL")
            return runCatching { parsePlaylistOrVideoInfo(cached) to cached }
        }
        val startedAt = SystemClock.elapsedRealtime()
        val cookieLease =
            if (downloadPreferences.cookies) leaseCookieFile(playlistURL) else null
        return try {
            // alpha.14 init 门控：冷启动 init 未完成时先等（超时放行）。
            NativeInitGate.awaitReadyBlocking()
            YoutubeDL.runCatching {
                if (showToast) {
                    ToastUtil.makeToastSuspend(context.getString(R.string.fetching_playlist_info))
                }
                val request = YoutubeDLRequest(playlistURL)
                with(request) {
                    addOption("--flat-playlist")
                    if (playlistEnd != null && playlistEnd > 0) {
                        addOption("--playlist-end", playlistEnd)
                    }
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
        showToast: Boolean = true,
        playlistEnd: Int? = null,
    ): Result<YoutubeDLInfo> =
        getPlaylistOrVideoInfoWithJson(
            playlistURL, downloadPreferences, showToast, playlistEnd,
        ).map { it.first }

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
            NativeInitGate.awaitReadyBlocking()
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
        // 第十一轮字幕烧录（默认关；只由配置页/格式页每任务开关设置，
        // 全局偏好只决定开关预选，不直接让所有下载都烧录）。
        val burnSubtitle: Boolean = false,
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
                // 第十一轮字幕烧录：开启时强制写字幕文件并转 srt、
                // 不嵌入（烧录替代嵌入，下载后 ffmpeg 硬字幕重编码）；
                // 未开启时口径与既有完全一致（见 SubtitleBurnPolicy）。
                val burn = SubtitleBurnPolicy.shouldBurn(burnSubtitle, extractAudio, splitByChapter)
                val subArgs = SubtitleBurnPolicy.ytDlpSubtitleArgs(
                    burnEnabled = burn,
                    downloadSubtitle = downloadSubtitle,
                    autoSubtitle = autoSubtitle,
                    embedSubtitle = embedSubtitle,
                    keepSubtitle = keepSubtitle,
                    convertSubtitleFormat = when (convertSubtitle) {
                        CONVERT_ASS -> "ass"
                        CONVERT_SRT -> "srt"
                        CONVERT_VTT -> "vtt"
                        CONVERT_LRC -> "lrc"
                        else -> null
                    },
                )
                if (subArgs.writeSubs || subArgs.embedSubs || subArgs.writeAutoSubs) {
                    if (subArgs.writeAutoSubs) {
                        addOption("--write-auto-subs")
                        if (!autoTranslatedSubtitles) {
                            addOption("--extractor-args", "youtube:skip=translated_subs")
                        }
                    }
                    subtitleLanguage
                        .takeIf { it.isNotEmpty() }
                        ?.let { addOption("--sub-langs", it) }
                    if (subArgs.embedSubs) {
                        addOption("--embed-subs")
                    }
                    if (subArgs.writeSubs) {
                        addOption("--write-subs")
                    }
                    subArgs.convertTo?.let { addOption("--convert-subs", it) }
                }
                if (mergeToMkv && !burn) {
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
            NativeInitGate.awaitReadyBlocking()
            with(downloadPreferences) {
                val request = YoutubeDLRequest(url)
                val pathBuilder = StringBuilder()
                val outputBuilder = StringBuilder()
                // 第十一轮烧录：下载前快照目录，下载后 diff 出本次产物
                // （标题截断/改名/裁剪后缀都靠 diff，不靠文件名猜）。
                var burnSnapshot: Map<String, Pair<Long, Long>> = emptyMap()
                fun burnDir(): File =
                    if (sdcard) context.getSdcardTempDir(videoInfo.id)
                    else File(pathBuilder.toString())
                fun burnStep(): Result<Unit> = burnSubtitlesIfNeeded(
                    preferences = this,
                    videoInfo = videoInfo,
                    taskId = taskId,
                    downloadDir = burnDir(),
                    snapshot = burnSnapshot,
                    progressCallback = progressCallback,
                )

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

                        // alpha.14 aria2c 懒 init：首次启用才 init；
                        // init 失败回落内置下载器（+并发分片），不整单失败。
                        if (aria2c && NativeInitGate.ensureAria2c(context)) {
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
                        if (SubtitleBurnPolicy.shouldBurn(burnSubtitle, extractAudio, splitByChapter)) {
                            burnSnapshot = snapshotDirectory(burnDir())
                        }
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
                            burnStep().onFailure { return Result.failure(it) }
                            onFinishDownloading(
                                preferences = this,
                                videoInfo = videoInfo,
                                downloadPath = pathBuilder.toString(),
                                sdcardUri = sdcardUri,
                            )
                        } else Result.failure(th)
                    }
                // 第十一轮烧录后处理：在入库/媒体扫描/SD 卡搬移之前，
                // 产物替换为硬字幕版；无字幕/烧录失败保留原视频并明示，
                // 只有用户取消/暂停才让任务按取消结算。
                burnStep().onFailure { return Result.failure(it) }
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

    // ------------------------------------------------------------------
    // 第十一轮字幕烧录后处理（ffmpeg subtitles 滤镜，硬字幕重编码）
    // ------------------------------------------------------------------

    /** 在途烧录进程（taskId → Process），暂停/取消时杀掉。 */
    private val burnProcesses = ConcurrentHashMap<String, Process>()
    private val burnCancelled = ConcurrentHashMap.newKeySet<String>()

    /**
     * 暂停/取消时停掉烧录进程。返回是否确有在途烧录被停
     * （DownloaderV2 据此决定取消是否生效：烧录阶段 yt-dlp 进程
     * 已结束，destroyProcessById 会返回 false）。
     */
    fun cancelBurnProcess(taskId: String): Boolean {
        val process = burnProcesses[taskId] ?: return false
        burnCancelled += taskId
        process.destroy()
        return true
    }

    private fun snapshotDirectory(dir: File): Map<String, Pair<Long, Long>> {
        if (!dir.isDirectory) return emptyMap()
        return runCatching {
            dir.walkTopDown().maxDepth(3)
                .filter { it.isFile }
                .associate { it.absolutePath to (it.lastModified() to it.length()) }
        }.getOrDefault(emptyMap())
    }

    /**
     * 烧录本次下载产物。结果口径：
     * - 未开启/纯音频/章节拆分：直接成功（SKIPPED 不打扰）。
     * - 无字幕/ffmpeg 失败：保留原视频、toast + 日志如实说明，任务仍成功
     *   （视频本身下好了，不假装烧录成功，也不把任务打成失败）。
     * - 用户取消/暂停：返回 failure(CanceledException)，任务按取消结算，
     *   原视频保留（下次继续会重新下载/烧录）。
     */
    private fun burnSubtitlesIfNeeded(
        preferences: DownloadPreferences,
        videoInfo: VideoInfo,
        taskId: String,
        downloadDir: File,
        snapshot: Map<String, Pair<Long, Long>>,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Result<Unit> {
        if (!SubtitleBurnPolicy.shouldBurn(
                preferences.burnSubtitle, preferences.extractAudio, preferences.splitByChapter,
            )
        ) {
            return Result.success(Unit)
        }
        val current = snapshotDirectory(downloadDir)
        val newFiles = current.keys
            .filter { path -> snapshot[path] != current[path] }
            .map { File(it) }
            .filter { it.isFile }
        val videos = newFiles.filter { SubtitleBurnPolicy.isVideoFileName(it.name) }
        if (videos.isEmpty()) {
            Log.w(TAG, "烧录：未找到本次视频产物，跳过（dir=$downloadDir）")
            toastBurnOutcome(SubtitleBurnPolicy.BurnOutcome.NO_SUBTITLE)
            return Result.success(Unit)
        }
        val preferredLangs = preferences.subtitleLanguage
            .split(",")
            .map { it.trim().substringBefore(".").substringBefore("*") }
            .filter { it.isNotEmpty() }
        var burned = 0
        var noSubtitle = 0
        var failed = 0
        for (video in videos) {
            val siblings = newFiles
                .filter { it.parentFile?.absolutePath == video.parentFile?.absolutePath }
                .map { it.name }
            val subtitleName = SubtitleBurnPolicy.pickSubtitleFile(
                video.name, siblings, preferredLangs,
            )
            if (subtitleName == null) {
                noSubtitle++
                Log.w(TAG, "烧录：${video.name} 无所选语言字幕，未烧录")
                continue
            }
            val subtitle = File(video.parentFile, subtitleName)
            when (runFfmpegBurn(video, subtitle, preferences, videoInfo, taskId, progressCallback)) {
                SubtitleBurnPolicy.BurnOutcome.BURNED -> {
                    burned++
                    if (!preferences.keepSubtitle) {
                        runCatching { subtitle.delete() }
                    }
                }
                SubtitleBurnPolicy.BurnOutcome.CANCELLED -> {
                    toastBurnOutcome(SubtitleBurnPolicy.BurnOutcome.CANCELLED)
                    return Result.failure(YoutubeDL.CanceledException())
                }
                else -> failed++
            }
        }
        val outcome = when {
            burned > 0 && noSubtitle == 0 && failed == 0 ->
                SubtitleBurnPolicy.BurnOutcome.BURNED
            burned == 0 && failed > 0 -> SubtitleBurnPolicy.BurnOutcome.FFMPEG_FAILED
            burned == 0 -> SubtitleBurnPolicy.BurnOutcome.NO_SUBTITLE
            else -> SubtitleBurnPolicy.BurnOutcome.BURNED
        }
        Log.i(TAG, "烧录完成：成功 $burned，无字幕 $noSubtitle，失败 $failed")
        toastBurnOutcome(outcome)
        return Result.success(Unit)
    }

    private fun toastBurnOutcome(outcome: SubtitleBurnPolicy.BurnOutcome) {
        val text = context.getString(
            when (outcome) {
                SubtitleBurnPolicy.BurnOutcome.BURNED -> R.string.tidedl_burn_done
                SubtitleBurnPolicy.BurnOutcome.NO_SUBTITLE -> R.string.tidedl_burn_no_subtitle
                SubtitleBurnPolicy.BurnOutcome.FFMPEG_FAILED -> R.string.tidedl_burn_failed
                SubtitleBurnPolicy.BurnOutcome.CANCELLED -> R.string.tidedl_burn_cancelled
                SubtitleBurnPolicy.BurnOutcome.SKIPPED -> return
            }
        )
        ToastUtil.makeToastSuspend(text)
    }

    /** 随包 ffmpeg 二进制：youtubedl-android 以 libffmpeg.so 形式随包。 */
    internal fun findFfmpegBinary(): File? {
        val candidates = mutableListOf(
            File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so"),
        )
        runCatching {
            context.filesDir.walkTopDown().maxDepth(3)
                .filter { it.isFile && (it.name == "libffmpeg.so" || it.name == "ffmpeg") }
                .forEach { candidates += it }
        }
        return candidates.firstOrNull { it.isFile && it.canExecute() }
            ?: candidates.firstOrNull { it.isFile }
    }

    private fun runFfmpegBurn(
        video: File,
        subtitle: File,
        preferences: DownloadPreferences,
        videoInfo: VideoInfo,
        taskId: String,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): SubtitleBurnPolicy.BurnOutcome {
        val ffmpeg = findFfmpegBinary()
        if (ffmpeg == null) {
            Log.w(TAG, "烧录：未找到随包 ffmpeg，保留原视频")
            return SubtitleBurnPolicy.BurnOutcome.FFMPEG_FAILED
        }
        val tempOut = File(video.parentFile, SubtitleBurnPolicy.burnedTempName(video.name))
        val durationSec = if (preferences.videoClips.isNotEmpty()) {
            preferences.videoClips.sumOf { (it.end - it.start).coerceAtLeast(0) }.toDouble()
        } else {
            videoInfo.duration ?: 0.0
        }
        // 首选 libx264；随包 ffmpeg 无此编码器时以 mpeg4 兜底重试一次。
        for (encoder in listOf("libx264", "mpeg4")) {
            val args = SubtitleBurnPolicy.ffmpegArgs(
                video.absolutePath, subtitle.absolutePath, tempOut.absolutePath, encoder,
            )
            val (exitCode, output) = runFfmpegProcess(
                ffmpeg, args, taskId, durationSec, progressCallback,
            )
            if (burnCancelled.remove(taskId)) {
                runCatching { tempOut.delete() }
                return SubtitleBurnPolicy.BurnOutcome.CANCELLED
            }
            if (exitCode == 0 && tempOut.isFile && tempOut.length() > 0L) {
                val finalFile = File(
                    video.parentFile, SubtitleBurnPolicy.burnedFinalName(video.name),
                )
                // 先把烧录产物改名顶上（Linux rename 原子替换同名文件），
                // 成功后再删原视频；改名失败原视频完好，不丢数据。
                val replaced = runCatching {
                    val renamed = tempOut.renameTo(finalFile) ||
                        run {
                            if (finalFile.exists()) finalFile.delete()
                            tempOut.renameTo(finalFile)
                        }
                    if (renamed && video.absolutePath != finalFile.absolutePath) {
                        video.delete()
                    }
                    renamed
                }.getOrDefault(false)
                if (replaced && finalFile.isFile) {
                    Log.i(TAG, "烧录成功：${finalFile.name}（encoder=$encoder）")
                    return SubtitleBurnPolicy.BurnOutcome.BURNED
                }
                Log.w(TAG, "烧录产物替换失败：${video.name}")
                runCatching { tempOut.delete() }
                return SubtitleBurnPolicy.BurnOutcome.FFMPEG_FAILED
            }
            runCatching { tempOut.delete() }
            if (encoder == "libx264" && SubtitleBurnPolicy.isUnknownEncoder(output)) {
                Log.w(TAG, "随包 ffmpeg 无 libx264，改用 mpeg4 重试烧录")
                continue
            }
            Log.w(TAG, "烧录失败 exit=$exitCode：${output.takeLast(500)}")
            return SubtitleBurnPolicy.BurnOutcome.FFMPEG_FAILED
        }
        return SubtitleBurnPolicy.BurnOutcome.FFMPEG_FAILED
    }

    private fun runFfmpegProcess(
        ffmpeg: File,
        args: List<String>,
        taskId: String,
        durationSec: Double,
        progressCallback: ((Float, Long, String) -> Unit)?,
    ): Pair<Int, String> {
        val process = try {
            // 随包 ffmpeg 是 nativeLibraryDir 里的 libffmpeg.so，依赖的
            // 共享库由 FFmpeg.init 解压到 filesDir；直接 ProcessBuilder
            // 时要把这些目录加进 LD_LIBRARY_PATH，否则加载失败。
            val libraryDirs = mutableListOf(context.applicationInfo.nativeLibraryDir)
            runCatching {
                context.filesDir.walkTopDown().maxDepth(4)
                    .filter { it.isFile && it.name.startsWith("libavcodec") }
                    .forEach { it.parentFile?.absolutePath?.let(libraryDirs::add) }
            }
            ProcessBuilder(listOf(ffmpeg.absolutePath) + args)
                .redirectErrorStream(true)
                .apply {
                    environment()["LD_LIBRARY_PATH"] =
                        libraryDirs.distinct().joinToString(":")
                }
                .start()
        } catch (e: Exception) {
            Log.w(TAG, "启动 ffmpeg 失败", e)
            return -1 to (e.message ?: "ffmpeg start failed")
        }
        burnProcesses[taskId] = process
        val tail = StringBuilder()
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                tail.append(line).append('\n')
                if (tail.length > 8192) tail.delete(0, tail.length - 8192)
                if (durationSec > 0 && progressCallback != null) {
                    parseFfmpegTimeSec(line)?.let { doneSec ->
                        val percent = (doneSec / durationSec * 100.0)
                            .coerceIn(0.0, 100.0).toFloat()
                        progressCallback(
                            percent,
                            0L,
                            context.getString(R.string.tidedl_burn_progress),
                        )
                    }
                }
            }
            return process.waitFor() to tail.toString()
        } catch (e: Exception) {
            Log.w(TAG, "ffmpeg 烧录进程异常", e)
            return -1 to (tail.toString() + (e.message ?: ""))
        } finally {
            burnProcesses.remove(taskId, process)
        }
    }

    /** 解析 ffmpeg 进度行 time=HH:MM:SS.ss。 */
    private fun parseFfmpegTimeSec(line: String): Double? {
        val match = Regex("""time=(\d+):(\d+):(\d+(?:\.\d+)?)""").find(line) ?: return null
        val (h, m, s) = match.destructured
        return h.toDouble() * 3600 + m.toDouble() * 60 + s.toDouble()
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
                        if (aria2c && NativeInitGate.ensureAria2c(context)) {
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

            NativeInitGate.awaitReadyBlocking()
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
                        if (aria2c && NativeInitGate.ensureAria2c(context)) {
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
                NativeInitGate.awaitReadyBlocking()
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
