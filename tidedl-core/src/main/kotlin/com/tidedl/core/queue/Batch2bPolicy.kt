package com.tidedl.core.queue

/**
 * 第十轮（YTDLnis 借鉴第二批下半）纯策略：定时下载、视频裁剪、
 * 自动化 Intent。只借设计思路自研，不引用 YTDLnis 代码。
 *
 * 三块都只做纯判定/解析，执行在 app 层：
 * - 定时：任务带 scheduledAtMillis，调度泵只放行到期任务，
 *   WorkManager 负责到点唤醒（应用被杀/重启后仍有效）。
 * - 裁剪：时间段解析/校验/编码，执行走 yt-dlp --download-sections；
 *   精确裁剪另加 --force-keyframes-at-cuts（ffmpeg 重编码，慢）。
 * - 自动化 Intent：外部参数白名单校验，绝不接受任意命令。
 */

// ------------------------------------------------------------------
// 定时下载
// ------------------------------------------------------------------

object SchedulePolicy {
    /** 定时上限：30 天内。太远的定时多半是误填，且 WorkManager 延迟精度无意义。 */
    const val MAX_SCHEDULE_AHEAD_MILLIS: Long = 30L * 24 * 60 * 60 * 1000

    /** 无网络重试退避上限（WorkManager exponential backoff 的封顶参考）。 */
    const val MAX_RETRY_BACKOFF_MILLIS: Long = 60L * 60 * 1000

    /** 是否到期可执行：无定时（null/0）恒到期；定时任务到点（含等于）放行。 */
    fun isDue(scheduledAtMillis: Long?, nowMillis: Long): Boolean =
        scheduledAtMillis == null || scheduledAtMillis <= 0L || scheduledAtMillis <= nowMillis

    /** 距到期毫秒数（已到期/无定时为 0），供 WorkManager initialDelay。 */
    fun delayMillis(scheduledAtMillis: Long?, nowMillis: Long): Long =
        if (isDue(scheduledAtMillis, nowMillis)) 0L
        else (scheduledAtMillis!! - nowMillis).coerceAtLeast(0L)

    /**
     * 校验定时时刻：必须在未来且不超过上限。
     * 返回 null = 合法；否则为拒绝原因（供 UI/Intent 明示，不静默改时间）。
     */
    fun validate(scheduledAtMillis: Long, nowMillis: Long): String? = when {
        scheduledAtMillis <= nowMillis -> "定时时间已过去"
        scheduledAtMillis - nowMillis > MAX_SCHEDULE_AHEAD_MILLIS -> "定时不能超过 30 天"
        else -> null
    }

    /**
     * 到点无网络/执行失败的重试退避：第 n 次（从 0 起）等
     * 30s × 2^n，封顶 1 小时。与 WorkManager backoff 口径一致，
     * 这里只算数值供策略测试与文档说明。
     */
    fun retryBackoffMillis(attempt: Int): Long {
        val shift = attempt.coerceIn(0, 10)
        return (30_000L shl shift).coerceAtMost(MAX_RETRY_BACKOFF_MILLIS)
    }

    /** 相对延迟选项（分钟）→ 绝对时刻；非法延迟返回 null。 */
    fun fromDelayMinutes(delayMinutes: Long, nowMillis: Long): Long? {
        if (delayMinutes <= 0L) return null
        val at = nowMillis + delayMinutes * 60_000L
        return if (validate(at, nowMillis) == null) at else null
    }
}

// ------------------------------------------------------------------
// 视频/音频裁剪
// ------------------------------------------------------------------

/** 一段裁剪区间（秒，整数；yt-dlp --download-sections 的 *start-end）。 */
data class ClipSection(val startSec: Int, val endSec: Int) {
    val durationSec: Int get() = endSec - startSec
    fun toYtDlpArg(): String = "*$startSec-$endSec"
    fun encode(): String = "$startSec-$endSec"
}

object ClipPolicy {
    /** 最多段数：多段每段一个文件，太多易失控；8 段足够截片段场景。 */
    const val MAX_SECTIONS: Int = 8

    /**
     * 解析时间戳：纯秒数（"90"）、分:秒（"1:30"）、时:分:秒（"1:02:03"）。
     * 秒/分段必须 <60（首段除外，如 "90:00" 表示 90 分钟合法）。
     * 非法返回 null，不猜。
     */
    fun parseTimestamp(text: String): Int? {
        val parts = text.trim().split(":")
        if (parts.isEmpty() || parts.size > 3) return null
        val nums = parts.map { part ->
            if (part.isEmpty() || part.any { !it.isDigit() }) return null
            part.toIntOrNull() ?: return null
        }
        // 非首段必须 <60（"1:90" 是误填，不是 150 秒）。
        if (nums.drop(1).any { it >= 60 }) return null
        return when (nums.size) {
            1 -> nums[0]
            2 -> nums[0] * 60 + nums[1]
            else -> nums[0] * 3600 + nums[1] * 60 + nums[2]
        }
    }

    /**
     * 解析裁剪输入："开始-结束" 多段逗号分隔，如 "0:30-1:00, 2:00-2:45"；
     * 也接受纯秒 "30-60"。空输入返回空列表（不裁剪）。
     * 任一段非法返回 null（整体拒绝，不部分生效，避免下错片段）。
     * [durationSec] 已知时校验结束不超总时长（允许等于）。
     */
    fun parseSections(input: String, durationSec: Int? = null): List<ClipSection>? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        val chunks = trimmed.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (chunks.isEmpty() || chunks.size > MAX_SECTIONS) return null
        val sections = mutableListOf<ClipSection>()
        for (chunk in chunks) {
            val dash = chunk.indexOf('-')
            if (dash <= 0 || dash != chunk.lastIndexOf('-')) return null
            val start = parseTimestamp(chunk.substring(0, dash)) ?: return null
            val end = parseTimestamp(chunk.substring(dash + 1)) ?: return null
            if (end <= start) return null
            if (durationSec != null && durationSec > 0 && end > durationSec) return null
            sections += ClipSection(start, end)
        }
        // 段间重叠/乱序不拒绝：yt-dlp 各段独立成文件，顺序即用户意图。
        return sections
    }

    /** 校验已构造的区间（如格式页滑杆）：结束>开始、开始≥0、不超总时长。 */
    fun validate(section: ClipSection, durationSec: Int? = null): String? = when {
        section.startSec < 0 -> "开始时间不能为负"
        section.endSec <= section.startSec -> "结束时间必须晚于开始时间"
        durationSec != null && durationSec > 0 && section.endSec > durationSec ->
            "结束时间超过视频总时长"
        else -> null
    }

    /** 编码存任务字段："30-60,120-165"；空列表编码为空串。 */
    fun encode(sections: List<ClipSection>): String =
        sections.joinToString(",") { it.encode() }

    /** 解码任务字段；损坏数据返回空列表（宁可整段下，不下错片段）。 */
    fun decode(encoded: String?): List<ClipSection> {
        if (encoded.isNullOrBlank()) return emptyList()
        return parseSections(encoded) ?: emptyList()
    }

    /** 秒 → "1:02:03" / "1:30" 展示。 */
    fun formatTimestamp(totalSec: Int): String {
        val sec = totalSec.coerceAtLeast(0)
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s)
        else "%d:%02d".format(m, s)
    }
}

// ------------------------------------------------------------------
// 自动化 Intent
// ------------------------------------------------------------------

/**
 * 自动化 Intent 白名单解析（Tasker/快捷指令类工具触发）。
 *
 * 安全边界（写死，不可配置放宽）：
 * - 只接受 http/https 链接；file/content/javascript 等 scheme 一律拒绝。
 * - 模式只认 quick/preset/image/audio 四种；未知模式拒绝，不猜。
 * - 出现命令类 extras（command/template/args 等）整体拒绝——
 *   自定义命令绝不经 Intent 暴露，防其他应用借 TideDL 执行任意命令。
 * - 定时/裁剪参数走与 UI 相同的校验（SchedulePolicy/ClipPolicy）。
 */
object AutomationPolicy {
    const val ACTION_DOWNLOAD: String = "com.tidedl.app.action.DOWNLOAD"
    const val EXTRA_URL: String = "url"
    const val EXTRA_MODE: String = "mode"
    const val EXTRA_SCHEDULE_AT_MILLIS: String = "schedule_at_millis"
    const val EXTRA_DELAY_MINUTES: String = "delay_minutes"
    const val EXTRA_CLIP: String = "clip"
    const val EXTRA_CLIP_PRECISE: String = "clip_precise"

    /** 出现即整体拒绝的 extras 名（命令执行面）。 */
    val FORBIDDEN_EXTRAS: Set<String> = setOf(
        "command", "template", "args", "arguments", "yt_dlp_args",
        "custom_command", "exec", "shell",
    )

    enum class Mode { QUICK, PRESET, IMAGE, AUDIO }

    data class Request(
        val url: String,
        val mode: Mode,
        val scheduledAtMillis: Long?,
        val clipSections: List<ClipSection>,
        val clipPrecise: Boolean,
    )

    sealed interface Result {
        data class Ok(val request: Request) : Result
        data class Rejected(val reason: String) : Result
    }

    /**
     * 从 extras 键值解析。app 层把 Intent extras 转成 Map 传入，
     * 数值型可为 Long/Int/String（自动化工具传参类型不一，统一收口）。
     */
    fun parse(extras: Map<String, Any?>, nowMillis: Long): Result {
        val forbidden = extras.keys.firstOrNull { it.lowercase() in FORBIDDEN_EXTRAS }
        if (forbidden != null) {
            return Result.Rejected("自动化 Intent 不接受命令参数：$forbidden")
        }
        val url = (extras[EXTRA_URL] as? String)?.trim().orEmpty()
        if (!isHttpUrl(url)) {
            return Result.Rejected("链接缺失或不是 http/https 链接")
        }
        val modeText = (extras[EXTRA_MODE] as? String)?.trim()?.lowercase()
        val mode = when (modeText) {
            null, "", "quick" -> Mode.QUICK
            "preset" -> Mode.PRESET
            "image" -> Mode.IMAGE
            "audio" -> Mode.AUDIO
            else -> return Result.Rejected("未知下载模式：$modeText（可选 quick/preset/image/audio）")
        }
        // 定时：绝对时刻优先，其次相对延迟；两者都给以绝对为准。
        var scheduledAt: Long? = null
        val atRaw = extras[EXTRA_SCHEDULE_AT_MILLIS]
        val delayRaw = extras[EXTRA_DELAY_MINUTES]
        if (atRaw != null) {
            val at = toLong(atRaw) ?: return Result.Rejected("schedule_at_millis 不是有效时间戳")
            SchedulePolicy.validate(at, nowMillis)?.let { return Result.Rejected(it) }
            scheduledAt = at
        } else if (delayRaw != null) {
            val delay = toLong(delayRaw) ?: return Result.Rejected("delay_minutes 不是有效数字")
            scheduledAt = SchedulePolicy.fromDelayMinutes(delay, nowMillis)
                ?: return Result.Rejected("delay_minutes 必须为正且不超过 30 天")
        }
        val clipText = (extras[EXTRA_CLIP] as? String).orEmpty()
        val clips = ClipPolicy.parseSections(clipText)
            ?: return Result.Rejected("clip 格式应为 开始-结束，如 0:30-1:00，多段逗号分隔")
        if (clips.isNotEmpty() && mode == Mode.IMAGE) {
            return Result.Rejected("图片模式不支持裁剪")
        }
        val precise = when (val raw = extras[EXTRA_CLIP_PRECISE]) {
            null -> false
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
        return Result.Ok(Request(url, mode, scheduledAt, clips, precise))
    }

    fun isHttpUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        // scheme 后必须有主机名（至少一个非 / 字符），且无空白/控制字符。
        val rest = url.substringAfter("://")
        if (rest.isEmpty() || rest.startsWith("/")) return false
        return url.none { it.isWhitespace() || it.code < 0x20 }
    }

    private fun toLong(raw: Any?): Long? = when (raw) {
        is Long -> raw
        is Int -> raw.toLong()
        is String -> raw.trim().toLongOrNull()
        else -> null
    }
}
