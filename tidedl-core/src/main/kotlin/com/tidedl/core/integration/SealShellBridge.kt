package com.tidedl.core.integration

import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.FormatOption
import com.tidedl.core.engine.MediaItem
import com.tidedl.core.engine.ProbeResult
import com.tidedl.core.image.NativeImageExtractor
import com.tidedl.core.naming.NamingTemplate
import com.tidedl.core.preview.PreviewModel
import com.tidedl.core.router.MediaKind

/**
 * Stage-0 外壳集成：Seal 壳与 tidedl-core 之间的纯 Kotlin 映射层。
 *
 * 本文件只依赖 tidedl-core 自身与 Kotlin 标准库，不引用任何 Seal 类型：
 * 壳工程把 Seal 的 VideoInfo / DownloadPreferences 先翻译成这里的
 * 中性输入（[SealProbeInput] / [SealPreferencesInput]），再调本层。
 * 这样映射逻辑可以进 run_tests.sh 的纯 Kotlin 测试覆盖，而 Android
 * 壳只剩薄薄一层调用（见 seal-copy 的 `com.tidedl.app.tidedl.TideDlBridge`）。
 *
 * 约束（M1_INTEGRATION.md §2，阶段 0）：
 * - 本层只做“算”：路由、预览模型、拆分计划、参数生成、参数校验、命名渲染。
 *   不驱动下载、不写持久化、不订阅进度。下载执行、状态、取消、入库
 *   全部仍走 Seal 的 DownloaderV2 / DownloadUtil。
 * - `buildCommandArgs` 的产出只用于对照校验与日志，绝不能直接交给
 *   YoutubeDL.execute；执行参数的唯一来源仍是 DownloadUtil.downloadVideo。
 */
object SealPreviewMapper {

    /** Seal VideoInfo 的一个格式（壳工程从 VideoInfo.formats 翻译过来）。 */
    data class SealFormatInput(
        val formatId: String?,
        val formatNote: String?,
        val ext: String?,
        val vcodec: String?,
        val acodec: String?,
        val width: Double?,
        val height: Double?,
        val fileSize: Double?,
        val fileSizeApprox: Double?,
    ) {
        val isAudioOnly: Boolean get() = vcodec == null || vcodec == "none"
        val containsVideo: Boolean get() = vcodec != null && vcodec != "none"
    }

    /**
     * 一次 probe 的中性输入。壳工程在 DownloadUtil.fetchVideoInfoFromUrl
     * 成功后填写；rawDumpJson 来自 fetchVideoInfoJsonFromUrl（同一次
     * --dump-single-json 的原文），有它才能提取图片（VideoInfo 本身
     * 只有单个 thumbnail 字段，没有图集列表）。
     */
    data class SealProbeInput(
        val sourceUrl: String,
        val siteId: String?,
        val title: String?,
        val author: String?,
        val thumbnailUrl: String?,
        val durationSeconds: Long?,
        val formats: List<SealFormatInput> = emptyList(),
        val rawDumpJson: String? = null,
        val expectedImageCount: Int? = null,
    )

    /** VideoInfo.formats → FormatOption（画质标签 + 大小 + 音视频判定）。 */
    fun mapFormats(formats: List<SealFormatInput>): List<FormatOption> =
        formats.mapNotNull { f ->
            val id = f.formatId ?: return@mapNotNull null
            val resolution = f.formatNote
                ?: f.height?.let { "${it.toInt()}p" }
            val codec = f.vcodec?.takeIf { it != "none" }
            val size = (f.fileSize ?: f.fileSizeApprox)?.toLong()
            val sizeLabel = size?.let { "约 ${PreviewModel.formatBytes(it)}" }
            val label = listOfNotNull(resolution, codec, sizeLabel)
                .joinToString(" · ")
                .ifBlank { id }
            FormatOption(
                id = id,
                label = label,
                ext = f.ext ?: "mp4",
                width = f.width?.toInt(),
                height = f.height?.toInt(),
                fileSizeBytes = size,
                isAudioOnly = f.isAudioOnly,
            )
        }

    /**
     * 中性输入 → ProbeResult。视频项永远来自 formats；图片项只在
     * rawDumpJson 非空时由 NativeImageExtractor 提取（X name=orig 改写、
     * 同图多尺寸去重、轮播不完整提示都在提取器里）。
     */
    fun toProbeResult(input: SealProbeInput): ProbeResult {
        val formatOptions = mapFormats(input.formats)
        val mediaItems = mutableListOf<MediaItem>()
        if (formatOptions.isNotEmpty() || input.rawDumpJson == null) {
            mediaItems += MediaItem(
                id = "video-0",
                kind = if (formatOptions.isNotEmpty() && formatOptions.all { it.isAudioOnly }) {
                    MediaKind.AUDIO
                } else {
                    MediaKind.VIDEO
                },
                sourceRef = input.sourceUrl,
                title = input.title,
                fileSizeBytes = formatOptions.mapNotNull { it.fileSizeBytes }.sum()
                    .takeIf { it > 0L },
                ext = formatOptions.firstOrNull()?.ext,
                preferredEngine = EngineId.YTDLP,
            )
        }
        var isOriginalQuality = false
        // 直链图片：没有 yt-dlp JSON 也能成图（直链即原图），siteId 可为空。
        val directItem = NativeImageExtractor.directImageItem(input.sourceUrl, siteId = input.siteId)
        if (directItem != null) {
            isOriginalQuality = true
            mediaItems += directItem.toMediaItem()
        } else if (input.rawDumpJson != null) {
            // 未知站点也提取：siteId 缺省用 "web"，原图判定仍只认
            // X name=orig / 直链，其余如实标缩略图，不冒充。
            val extraction = NativeImageExtractor.extractFromYtDlpJson(
                jsonText = input.rawDumpJson,
                siteId = input.siteId ?: "web",
                expectedTotalCount = input.expectedImageCount,
            )
            isOriginalQuality = extraction.images.any { it.isOriginal }
            mediaItems += extraction.images.map { image ->
                MediaItem(
                    id = "img-${image.index}",
                    kind = MediaKind.GALLERY,
                    sourceRef = image.url,
                    title = input.title,
                    width = image.width,
                    height = image.height,
                    fileSizeBytes = image.fileSizeBytes,
                    ext = image.ext,
                    preferredEngine = EngineId.NATIVE_IMAGE,
                )
            }
        }
        return ProbeResult(
            sourceUrl = input.sourceUrl,
            siteId = input.siteId,
            title = input.title,
            author = input.author,
            thumbnailUrl = input.thumbnailUrl,
            durationSeconds = input.durationSeconds,
            mediaItems = mediaItems,
            formats = formatOptions,
            isOriginalQuality = isOriginalQuality,
        )
    }

    /** 中性输入 → 预览模型（视频格式 + 图片网格 + 不完整提示 + 大小预估）。 */
    fun toPreviewModel(input: SealProbeInput): PreviewModel {
        val probe = toProbeResult(input)
        NativeImageExtractor.directImageItem(input.sourceUrl, siteId = input.siteId)?.let {
            return PreviewModel.fromProbe(probe, listOf(it))
        }
        if (input.rawDumpJson != null) {
            val extraction = NativeImageExtractor.extractFromYtDlpJson(
                jsonText = input.rawDumpJson,
                siteId = input.siteId ?: "web",
                expectedTotalCount = input.expectedImageCount,
            )
            return PreviewModel.fromExtraction(probe, extraction)
        }
        return PreviewModel.fromProbe(probe, emptyList())
    }
}

/**
 * Seal DownloadPreferences → tidedl-core DownloadOptions 的 P0 映射
 * （M1_INTEGRATION.md §9 Q-11：先映射 P0 字段，其余仍走 DownloadUtil）。
 *
 * 壳工程在翻译时负责把 Seal 的 int 枚举翻成字符串（音频格式、
 * 字幕转码格式）与 toFormatSorter() 的产出；本层只做字段搬运与
 * 空白/非法值归一化，不读任何 Seal 类型。
 */
data class SealPreferencesInput(
    val audioOnly: Boolean = false,
    /** formatIdString；空白 = 未选格式（引擎默认最佳）。 */
    val selectedFormatId: String? = null,
    /** DownloadPreferences.toFormatSorter() 的产出；空白 = 不传 -S。 */
    val formatSorter: String? = null,
    /** 音频输出格式，只认 "mp3"/"m4a"，其余一律回落 mp3（与 Seal 一致）。 */
    val audioFormat: String = "mp3",
    val subtitleLangs: List<String> = emptyList(),
    val embedSubtitles: Boolean = false,
    val autoSubtitles: Boolean = false,
    val autoTranslatedSubtitles: Boolean = false,
    /** 字幕转码格式，只认 ass/srt/vtt/lrc，其余忽略。 */
    val convertSubtitleFormat: String? = null,
    val embedThumbnail: Boolean = false,
    /** 写缩略图文件（Seal 的 createThumbnail）。 */
    val writeThumbnail: Boolean = false,
    /** 启用 Cookie 时填入 vault 档案 id；不启用为 null。 */
    val cookieProfileId: String? = null,
    val playlistRange: String? = null,
    val useAria2c: Boolean = false,
    val concurrentFragments: Int? = null,
    val downloadArchiveFilePath: String? = null,
    val sponsorBlockCategories: String? = null,
    val maxDownloadRateKbps: Int? = null,
    val proxyUrl: String? = null,
    val forceIpv4: Boolean = false,
    val restrictFilenames: Boolean = false,
    val embedMetadata: Boolean = false,
    val debug: Boolean = false,
)

object SealOptionsMapper {
    fun toDownloadOptions(input: SealPreferencesInput): DownloadOptions = DownloadOptions(
        audioOnly = input.audioOnly,
        selectedFormatId = input.selectedFormatId?.takeIf { it.isNotBlank() },
        formatSorter = input.formatSorter?.takeIf { it.isNotBlank() },
        audioFormat = if (input.audioFormat in setOf("mp3", "m4a")) input.audioFormat else "mp3",
        subtitleLangs = input.subtitleLangs.filter { it.isNotBlank() },
        embedSubtitles = input.embedSubtitles,
        autoSubtitles = input.autoSubtitles,
        autoTranslatedSubtitles = input.autoTranslatedSubtitles,
        convertSubtitleFormat = input.convertSubtitleFormat
            ?.takeIf { it in setOf("ass", "srt", "vtt", "lrc") },
        embedThumbnail = input.embedThumbnail,
        writeThumbnail = input.writeThumbnail,
        cookieProfileId = input.cookieProfileId?.takeIf { it.isNotBlank() },
        playlistRange = input.playlistRange?.takeIf { it.isNotBlank() },
        useAria2c = input.useAria2c,
        concurrentFragments = input.concurrentFragments,
        downloadArchiveFilePath = input.downloadArchiveFilePath?.takeIf { it.isNotBlank() },
        sponsorBlockCategories = input.sponsorBlockCategories?.takeIf { it.isNotBlank() },
        maxDownloadRateKbps = input.maxDownloadRateKbps,
        proxyUrl = input.proxyUrl?.takeIf { it.isNotBlank() },
        forceIpv4 = input.forceIpv4,
        restrictFilenames = input.restrictFilenames,
        embedMetadata = input.embedMetadata,
        debug = input.debug,
    )
}

/**
 * buildCommandArgs 产出的对照校验（M1_INTEGRATION.md §2 阶段 0 验收：
 * “buildCommandArgs 与 DownloadUtil 的参数 diff 有日志可查，且 diff 项
 * 与 Q-13 清单一致、无新增未知 diff”）。
 *
 * - [checkGenerated]：只看生成结果自身的不变量（互斥项、--cookies 路径
 *   必须是临时文件、末尾必须是源链接等），不需要 DownloadUtil 的参数表。
 * - [diff]：调用方把 DownloadUtil 侧记录的参数表（downloadVideo 内
 *   `request.buildCommand()` 的日志）与生成结果逐项比对；Q-13 已列为
 *   “仍走 DownloadUtil”的项（-P、--playlist-items、--download-sections、
 *   --split-chapters、--replace-in-metadata、--parse-metadata、--config）
 *   被识别为预期差异，不报未知。
 */
object ArgsDiffChecker {

    enum class Severity { ERROR, WARNING }

    data class ArgIssue(val severity: Severity, val arg: String, val message: String)

    /** Q-13 明确列为“仍走 DownloadUtil”的参数（预期差异，不是问题）。 */
    val KNOWN_DOWNLOAD_UTIL_ONLY_ARGS: Set<String> = setOf(
        "-P", "--playlist-items", "--no-playlist", "--download-sections",
        "--split-chapters", "--replace-in-metadata", "--parse-metadata",
        "--config", "--audio-multistreams",
    )

    /** 固定名明文 cookies.txt（旧链路）——临时文件绝不能叫这个名字。 */
    const val LEGACY_COOKIE_FILE_NAME: String = "cookies.txt"

    fun checkGenerated(args: List<String>): List<ArgIssue> {
        val issues = mutableListOf<ArgIssue>()
        if (args.isEmpty()) {
            return listOf(ArgIssue(Severity.ERROR, "", "生成的参数表为空"))
        }
        val hasFormat = "-f" in args
        val hasSorter = "-S" in args
        if (hasFormat && hasSorter) {
            issues += ArgIssue(Severity.ERROR, "-f/-S", "显式 -f 与 -S 排序器不得同时出现（Seal 规则：显式 -f 优先）")
        }
        val hasAria2c = args.zipWithNext().any { (a, b) -> a == "--downloader" && b == "libaria2c.so" }
        val hasFragments = "--concurrent-fragments" in args
        if (hasAria2c && hasFragments) {
            issues += ArgIssue(Severity.ERROR, "--downloader/--concurrent-fragments", "aria2c 与并发分片互斥（Seal 规则：aria2c 优先）")
        }
        val cookiesIndex = args.indexOf("--cookies")
        if (cookiesIndex >= 0) {
            val path = args.getOrNull(cookiesIndex + 1)
            if (path.isNullOrBlank()) {
                issues += ArgIssue(Severity.ERROR, "--cookies", "--cookies 缺少路径")
            } else if (path.substringAfterLast('/').substringAfterLast('\\') == LEGACY_COOKIE_FILE_NAME) {
                issues += ArgIssue(
                    Severity.ERROR, "--cookies",
                    "--cookies 指向固定名明文 cookies.txt：必须经 CookieVault 解密导出临时文件（R2 禁令）",
                )
            }
        }
        val outputIndex = args.indexOf("-o")
        if (outputIndex >= 0 && args.getOrNull(outputIndex + 1).isNullOrBlank()) {
            issues += ArgIssue(Severity.ERROR, "-o", "-o 缺少输出模板")
        }
        val rateIndex = args.indexOf("-r")
        if (rateIndex >= 0) {
            val rate = args.getOrNull(rateIndex + 1)
            if (rate == null || !Regex("""\d+K""").matches(rate)) {
                issues += ArgIssue(Severity.WARNING, "-r", "限速值应为 <数字>K 形，如 500K")
            }
        }
        // 末尾必须是源链接（buildCommandArgs 总是最后拼 task.sourceUrl）。
        val last = args.last()
        if (!last.startsWith("http://") && !last.startsWith("https://")) {
            issues += ArgIssue(Severity.WARNING, last, "参数表末尾不是 http(s) 链接，可能不是 buildCommandArgs 的产出")
        }
        return issues
    }

    enum class DiffKind { ONLY_IN_REFERENCE, ONLY_IN_GENERATED, VALUE_DIFFERS }

    data class ArgDiff(val kind: DiffKind, val token: String, val detail: String)

    /**
     * 把两份参数表按“选项 → 值”展开后逐项比对（只认 `--opt value` 与
     * `--opt=value` 两种形状；无值开关只比有无）。返回全部差异；
     * 调用方用 [isExpectedDiff] 判断是否属于 Q-13 已知项。
     */
    fun diff(reference: List<String>, generated: List<String>): List<ArgDiff> {
        fun expand(args: List<String>): Map<String, List<String>> {
            val map = mutableMapOf<String, MutableList<String>>()
            var i = 0
            while (i < args.size) {
                val token = args[i]
                if (token.startsWith("--") && token.contains("=")) {
                    val (key, value) = token.split("=", limit = 2)
                    map.getOrPut(key) { mutableListOf() } += value
                    i++
                } else if (token.startsWith("-")) {
                    val value = args.getOrNull(i + 1)
                    if (value != null && !value.startsWith("-")) {
                        map.getOrPut(token) { mutableListOf() } += value
                        i += 2
                    } else {
                        map.getOrPut(token) { mutableListOf() } += ""
                        i++
                    }
                } else {
                    // 位置参数（源链接）：记在 "" 键下，不参与选项比对。
                    i++
                }
            }
            return map
        }
        val ref = expand(reference)
        val gen = expand(generated)
        val diffs = mutableListOf<ArgDiff>()
        for ((key, refValues) in ref) {
            val genValues = gen[key]
            if (genValues == null) {
                diffs += ArgDiff(DiffKind.ONLY_IN_REFERENCE, key, "参考侧有，生成侧无：${refValues.joinToString(",")}")
            } else if (refValues != genValues) {
                diffs += ArgDiff(DiffKind.VALUE_DIFFERS, key, "参考=${refValues.joinToString(",")}，生成=${genValues.joinToString(",")}")
            }
        }
        for ((key, genValues) in gen) {
            if (key !in ref) {
                diffs += ArgDiff(DiffKind.ONLY_IN_GENERATED, key, "生成侧有，参考侧无：${genValues.joinToString(",")}")
            }
        }
        return diffs
    }

    /** 该差异是否属于 Q-13 已知“仍走 DownloadUtil”的项（预期差异）。 */
    fun isExpectedDiff(diff: ArgDiff): Boolean = diff.token in KNOWN_DOWNLOAD_UTIL_ONLY_ARGS
}

/** 命名模板的壳侧薄封装：把 VideoInfo 字段翻成 Vars 再渲染。 */
object NamingBridge {
    fun suggestedVideoPath(
        title: String?,
        author: String?,
        date: String?,
        quality: String?,
        ext: String?,
    ): String = NamingTemplate.videoPath(
        NamingTemplate.Vars(
            author = author,
            date = date,
            title = title,
            quality = quality,
            ext = ext,
        )
    )

    fun suggestedAudioPath(
        title: String?,
        author: String?,
        date: String?,
        ext: String?,
    ): String = NamingTemplate.audioPath(
        NamingTemplate.Vars(author = author, date = date, title = title, ext = ext)
    )

    fun suggestedGalleryPath(
        site: String?,
        author: String?,
        postId: String?,
        index: Int,
        ext: String?,
    ): String = NamingTemplate.galleryPath(
        NamingTemplate.Vars(site = site, author = author, postId = postId, index = index, ext = ext)
    )
}
