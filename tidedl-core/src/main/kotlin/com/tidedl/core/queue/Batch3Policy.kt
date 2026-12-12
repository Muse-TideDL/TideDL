package com.tidedl.core.queue

/**
 * 第十一轮（YTDLnis 借鉴第三批上半）纯策略：订阅源监控、字幕烧录。
 * 只借设计思路自研，不引用 YTDLnis 代码。
 *
 * 两块都只做纯判定/拼装，执行在 app 层：
 * - 订阅：频道/播放列表/账号页链接定期 flat probe，按已见条目 ID
 *   diff 出新内容自动入队；首次添加默认只记录现状不回溯。
 * - 烧录：下载后 ffmpeg subtitles 滤镜把所选语言字幕烧进画面
 *   （硬字幕），必须重编码；无字幕时如实判定，不假装成功。
 */

// ------------------------------------------------------------------
// 订阅源监控
// ------------------------------------------------------------------

enum class SubscriptionMode { VIDEO, AUDIO, IMAGE }

object SubscriptionPolicy {
    /** 可选检查间隔（分钟）：1 小时 / 6 小时 / 每天。 */
    val INTERVAL_OPTIONS_MINUTES: List<Int> = listOf(60, 360, 1440)

    /** WorkManager 周期任务最小周期 15 分钟；间隔选项均远大于此。 */
    const val MIN_INTERVAL_MINUTES: Int = 15

    /** 单次检查最多自动入队条数：防源站一次刷出几百条把队列冲爆。 */
    const val MAX_NEW_PER_CHECK: Int = 20

    /** 每源保留的已见条目 ID 上限（超出丢最旧；被丢的旧条目若再出现会被当新条目，受单次上限兜底）。 */
    const val MAX_SEEN_IDS: Int = 500

    /** 首次添加可选「下最新 N 条」的上限。 */
    const val MAX_FIRST_RUN_LATEST: Int = 10

    /** 连续失败达到此次数在管理页醒目提示（不刷屏通知，只在页面内提示）。 */
    const val FAILURE_NOTICE_THRESHOLD: Int = 3

    /** flat probe 时向 yt-dlp 要的条目数上限（--playlist-end），够 diff 用即可，不全量拉。 */
    const val PROBE_ENTRY_LIMIT: Int = 50

    fun isValidInterval(minutes: Int): Boolean = minutes in INTERVAL_OPTIONS_MINUTES

    /** 间隔归一化：非法值回落到最近的合法选项（旧数据/手改备份防御）。 */
    fun normalizeInterval(minutes: Int): Int =
        INTERVAL_OPTIONS_MINUTES.minByOrNull { kotlin.math.abs(it - minutes) } ?: 360

    /** 下次检查时刻。 */
    fun nextCheckAt(lastCheckAtMillis: Long, intervalMinutes: Int): Long =
        lastCheckAtMillis + normalizeInterval(intervalMinutes) * 60_000L

    /** 是否到期该检查：从未检查（0）立即到期；停用源永不到期。 */
    fun isDue(
        enabled: Boolean,
        lastCheckAtMillis: Long,
        intervalMinutes: Int,
        nowMillis: Long,
    ): Boolean {
        if (!enabled) return false
        if (lastCheckAtMillis <= 0L) return true
        return nowMillis >= nextCheckAt(lastCheckAtMillis, intervalMinutes)
    }

    /** 订阅源链接校验：只接受 http/https 且带主机名（与自动化 Intent 同口径）。 */
    fun validateSourceUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return "链接不能为空"
        if (!AutomationPolicy.isHttpUrl(trimmed)) return "只支持 http/https 链接"
        return null
    }

    /**
     * 条目去重键：优先 extractor + 条目 ID（跨链接形态稳定），
     * 无 ID 时退回条目链接；都没有返回 null（该条目不可判定，跳过不下）。
     */
    fun entryKey(extractorKey: String?, entryId: String?, entryUrl: String?): String? {
        val id = entryId?.trim().orEmpty()
        if (id.isNotEmpty()) {
            val extractor = extractorKey?.trim()?.lowercase().orEmpty()
            return if (extractor.isNotEmpty()) "$extractor:$id" else id
        }
        val url = entryUrl?.trim().orEmpty()
        return url.ifEmpty { null }
    }

    data class DiffResult(
        /** 本次要自动入队的条目键（保持源站顺序，最新在前由源站决定）。 */
        val toDownloadKeys: List<String>,
        /** 更新后的已见键集合（已截断到上限，顺序为新→旧）。 */
        val updatedSeenKeys: List<String>,
        /** 因单次上限被推迟的新条目数（未标记已见，下次检查继续）。 */
        val deferredCount: Int,
    )

    /**
     * 新内容判定。
     *
     * - [firstRun]（首次添加/已见为空）：默认只记录现状不回溯，
     *   [firstRunLatest] > 0 时下最新 N 条（钳制到 [MAX_FIRST_RUN_LATEST]）。
     * - 常规检查：未见过的条目为新内容，最多入队 [MAX_NEW_PER_CHECK] 条；
     *   超出的不标记已见，下次检查继续入队（不丢、不冲爆队列）。
     * - 已见集合 = 本次条目键（新→旧）+ 旧已见中未再出现的键，
     *   截断到 [MAX_SEEN_IDS]；入队/推迟口径见上，推迟条目不进已见。
     * - [entryKeys] 含重复键时只算一次（源站 flat 列表偶有重复）。
     */
    fun diff(
        seenKeys: List<String>,
        entryKeys: List<String>,
        firstRun: Boolean,
        firstRunLatest: Int = 0,
    ): DiffResult {
        val entries = entryKeys.filter { it.isNotBlank() }.distinct()
        val seenSet = seenKeys.toSet()
        val fresh = entries.filter { it !in seenSet }
        val limit = if (firstRun) {
            firstRunLatest.coerceIn(0, MAX_FIRST_RUN_LATEST)
        } else {
            MAX_NEW_PER_CHECK
        }
        val toDownload = fresh.take(limit)
        val deferred = if (firstRun) 0 else fresh.size - toDownload.size
        // 已见更新：本次条目全部记录（首次回溯的旧条目也记，避免下次当新内容），
        // 但常规检查被推迟的条目除外——它们还没下，下次要继续。
        val deferredKeys = if (firstRun) emptySet() else fresh.drop(limit).toSet()
        val updated = (entries.filter { it !in deferredKeys } + seenKeys)
            .distinct()
            .take(MAX_SEEN_IDS)
        return DiffResult(
            toDownloadKeys = toDownload,
            updatedSeenKeys = updated,
            deferredCount = deferred,
        )
    }

    /** 仅 Wi-Fi 时是否应推迟本次检查（计量网络推迟，等非计量网络再查）。 */
    fun shouldDeferForNetwork(wifiOnly: Boolean, isMetered: Boolean): Boolean =
        wifiOnly && isMetered

    /** 连续失败是否该醒目提示。 */
    fun shouldNoticeFailures(consecutiveFailures: Int): Boolean =
        consecutiveFailures >= FAILURE_NOTICE_THRESHOLD

    /**
     * 失败原因清洗（管理页展示用）：截断、去换行、抹掉疑似
     * Cookie/令牌片段，避免把登录态写进订阅记录。
     */
    fun sanitizeError(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return "检查失败（无详情）"
        val cleaned = text
            .replace(Regex("(?i)(cookie|token|authorization|session)[^\\s]*"), "$1=***")
            .replace(Regex("\\s+"), " ")
        return if (cleaned.length > 200) cleaned.take(200) + "…" else cleaned
    }

    /** 已见键列表编码（存 DB 单列，换行分隔；键本身不含换行）。 */
    fun encodeSeenKeys(keys: List<String>): String =
        keys.filter { it.isNotBlank() }.distinct().take(MAX_SEEN_IDS).joinToString("\n")

    fun decodeSeenKeys(encoded: String?): List<String> =
        encoded?.split("\n")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.distinct()?.take(MAX_SEEN_IDS) ?: emptyList()
}

// ------------------------------------------------------------------
// 字幕烧录
// ------------------------------------------------------------------

object SubtitleBurnPolicy {
    /** 烧录样式：克制可读（字号/描边/底部边距），不做样式编辑器。 */
    const val FORCE_STYLE: String =
        "FontSize=18,Outline=2,Shadow=1,MarginV=24,PrimaryColour=&HFFFFFF,OutlineColour=&H000000"

    /** 可烧录的字幕扩展名（ffmpeg subtitles 滤镜可读；lrc/json3 不行）。 */
    val BURNABLE_SUBTITLE_EXTS: Set<String> = setOf("srt", "vtt", "ass", "ssa")

    /** 视频文件扩展名（找下载产物用；排除 .part 与字幕/封面）。 */
    val VIDEO_EXTS: Set<String> = setOf("mp4", "mkv", "webm", "mov", "m4v", "ts", "flv", "avi")

    /**
     * 是否执行烧录：开关开、非纯音频、非按章节拆分
     * （拆分产物多文件且字幕对应关系不明，跳过并明示）。
     */
    fun shouldBurn(burnEnabled: Boolean, extractAudio: Boolean, splitByChapter: Boolean): Boolean =
        burnEnabled && !extractAudio && !splitByChapter

    /**
     * 烧录开启时 yt-dlp 字幕参数口径（与 DownloadUtil 两处拼装对齐）：
     * 强制写字幕文件并转 srt（滤镜最稳），不嵌入（烧录替代嵌入，
     * 避免 mkv remux 与烧录重编码叠加）；语言沿用用户所选。
     */
    data class YtDlpSubtitleArgs(
        val writeSubs: Boolean,
        val writeAutoSubs: Boolean,
        val embedSubs: Boolean,
        val convertTo: String?,
    )

    fun ytDlpSubtitleArgs(
        burnEnabled: Boolean,
        downloadSubtitle: Boolean,
        autoSubtitle: Boolean,
        embedSubtitle: Boolean,
        keepSubtitle: Boolean,
        convertSubtitleFormat: String?,
    ): YtDlpSubtitleArgs = if (burnEnabled) {
        YtDlpSubtitleArgs(
            writeSubs = true,
            writeAutoSubs = autoSubtitle,
            embedSubs = false,
            convertTo = "srt",
        )
    } else if (!downloadSubtitle) {
        YtDlpSubtitleArgs(
            writeSubs = false,
            writeAutoSubs = false,
            embedSubs = false,
            convertTo = null,
        )
    } else {
        // 与既有视频路径一致：嵌入且不保留文件时不写字幕文件，
        // 其余情况写文件；自动字幕/转换沿用用户设置。
        YtDlpSubtitleArgs(
            writeSubs = !embedSubtitle || keepSubtitle,
            writeAutoSubs = autoSubtitle,
            embedSubs = embedSubtitle,
            convertTo = convertSubtitleFormat,
        )
    }

    /**
     * 为视频文件挑字幕文件：同目录、文件名以视频主干开头
     * （yt-dlp 命名为 主干.语言.srt；裁剪产物主干含 [起-止]，
     * 字幕同理），扩展名可烧录。优先 [preferredLangs] 顺序命中的
     * 语言，其次 srt 优先，再按文件名排序保证确定性。
     * 找不到返回 null——调用方必须如实提示「无字幕，未烧录」。
     */
    fun pickSubtitleFile(
        videoFileName: String,
        siblingFileNames: List<String>,
        preferredLangs: List<String> = emptyList(),
    ): String? {
        val stem = videoFileName.substringBeforeLast('.', videoFileName)
        if (stem.isEmpty()) return null
        val candidates = siblingFileNames.filter { name ->
            val ext = name.substringAfterLast('.', "").lowercase()
            ext in BURNABLE_SUBTITLE_EXTS &&
                (name == "$stem.$ext" || name.startsWith("$stem."))
        }
        if (candidates.isEmpty()) return null
        fun langOf(name: String): String {
            // 主干.语言.ext → 语言；主干.ext → 空
            val middle = name.removePrefix(stem).removePrefix(".")
                .substringBeforeLast('.', "")
            return middle.lowercase()
        }
        val langRank = preferredLangs.map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != ".*" }
        return candidates.sortedWith(
            compareBy<String> { name ->
                val lang = langOf(name)
                val idx = langRank.indexOfFirst { pref ->
                    lang == pref || lang.startsWith("$pref-") || pref.startsWith("$lang-")
                }
                if (idx >= 0) idx else langRank.size + 1
            }.thenBy { name ->
                if (name.endsWith(".srt", ignoreCase = true)) 0 else 1
            }.thenBy { it }
        ).first()
    }

    /** 是否为可烧录的视频产物文件名（排除 .part/临时/字幕）。 */
    fun isVideoFileName(name: String): Boolean {
        val lower = name.lowercase()
        if (lower.endsWith(".part") || lower.contains(".part-")) return false
        return lower.substringAfterLast('.', "") in VIDEO_EXTS
    }

    /**
     * ffmpeg subtitles 滤镜路径转义：滤镜参数里 `:` `\` `'` `[` `]`
     * `;` `,` 都有特殊含义，中文标题/空格靠单引号包裹 + 转义单引号。
     * 调用方把结果放进 subtitles='...'（本函数返回已转义的内层文本）。
     */
    fun escapeFilterPath(path: String): String = buildString {
        for (ch in path) {
            when (ch) {
                '\\' -> append("\\\\")
                '\'' -> append("'\\''")
                ':' -> append("\\:")
                '[', ']', ';', ',' -> append('\\').append(ch)
                else -> append(ch)
            }
        }
    }

    /** subtitles 滤镜完整参数（-vf 的值）。 */
    fun subtitlesFilter(subtitlePath: String): String =
        "subtitles='${escapeFilterPath(subtitlePath)}':force_style='$FORCE_STYLE'"

    /**
     * ffmpeg 烧录命令参数（不含 ffmpeg 本体路径）。
     * 视频重编码（硬字幕必然），音频直拷贝；[encoder] 首选 libx264，
     * 随包 ffmpeg 无此编码器时调用方以 mpeg4 重试（见 fallbackEncoder）。
     */
    fun ffmpegArgs(
        inputPath: String,
        subtitlePath: String,
        outputPath: String,
        encoder: String = "libx264",
    ): List<String> {
        val args = mutableListOf(
            "-y",
            "-i", inputPath,
            "-vf", subtitlesFilter(subtitlePath),
            "-c:v", encoder,
        )
        if (encoder == "libx264") {
            args += listOf("-preset", "veryfast", "-crf", "20")
        } else {
            args += listOf("-q:v", "3")
        }
        args += listOf("-c:a", "copy", outputPath)
        return args
    }

    /** ffmpeg 输出是否表明编码器不存在（触发 mpeg4 兜底重试）。 */
    fun isUnknownEncoder(output: String): Boolean =
        output.contains("Unknown encoder", ignoreCase = true) ||
            output.contains("Encoder not found", ignoreCase = true)

    /** 烧录临时输出名：主干.burned.mp4（成功后替换原文件，最终为 mp4）。 */
    fun burnedTempName(videoFileName: String): String {
        val stem = videoFileName.substringBeforeLast('.', videoFileName)
        return "$stem.burned.mp4"
    }

    /** 烧录完成后的最终文件名：同主干 .mp4。 */
    fun burnedFinalName(videoFileName: String): String {
        val stem = videoFileName.substringBeforeLast('.', videoFileName)
        return "$stem.mp4"
    }

    enum class BurnOutcome { BURNED, NO_SUBTITLE, FFMPEG_FAILED, CANCELLED, SKIPPED }

    /** 结果文案（任务日志/toast 用，如实说明，不假装成功）。 */
    fun outcomeMessage(outcome: BurnOutcome): String = when (outcome) {
        BurnOutcome.BURNED -> "字幕已烧录进画面（硬字幕）"
        BurnOutcome.NO_SUBTITLE -> "未找到所选语言字幕，视频已下载但未烧录"
        BurnOutcome.FFMPEG_FAILED -> "字幕烧录失败，保留未烧录的原视频"
        BurnOutcome.CANCELLED -> "烧录已取消，保留未烧录的原视频"
        BurnOutcome.SKIPPED -> "本次下载未烧录字幕"
    }
}
