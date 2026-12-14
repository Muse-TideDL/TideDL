package com.tidedl.core.frame

import com.tidedl.core.naming.FilenameBudget
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * 第十三轮：单帧导出纯策略（时间解析/格式化、钳制、ffmpeg 参数、文件名）。
 * 执行（ffmpeg 进程、MediaStore 写入、预览图）在 app 层。
 */
object FrameExportPolicy {

    enum class FrameFormat(val extension: String, val mimeType: String) {
        JPG("jpg", "image/jpeg"),
        PNG("png", "image/png"),
    }

    /** 可导出单帧的视频扩展名（音频/图片条目不给入口）。 */
    val VIDEO_EXTS: Set<String> =
        setOf("mp4", "mkv", "webm", "mov", "m4v", "ts", "flv", "avi", "3gp", "wmv", "mpg", "mpeg")

    fun isVideoFileName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in VIDEO_EXTS

    /**
     * 解析用户输入的时间点（秒）。支持：
     * - 纯秒数：`90`、`90.5`
     * - `mm:ss` / `m:ss.s`：`1:30`、`01:30.5`（分钟可超过 59，秒须 < 60）
     * - `hh:mm:ss`：`1:02:03`（分、秒须 < 60）
     * 全角冒号自动归一。负数、空、乱码返回 null。
     */
    fun parseTimeInput(input: String): Double? {
        val text = input.trim().replace('：', ':')
        if (text.isEmpty()) return null
        if (!text.contains(':')) {
            val seconds = text.toDoubleOrNull() ?: return null
            return seconds.takeIf { it.isFinite() && it >= 0.0 }
        }
        val parts = text.split(':')
        if (parts.size !in 2..3) return null
        val values = parts.map { part ->
            if (part.isEmpty()) return null
            part.toDoubleOrNull() ?: return null
        }
        if (values.any { !it.isFinite() || it < 0.0 }) return null
        // 只有最后一段（秒）可带小数；分/时必须是整数。
        if (values.dropLast(1).any { it != floor(it) }) return null
        val seconds = values.last()
        if (seconds >= 60.0) return null
        return if (parts.size == 2) {
            values[0] * 60.0 + seconds
        } else {
            if (values[1] >= 60.0) return null
            values[0] * 3600.0 + values[1] * 60.0 + seconds
        }
    }

    /** 显示用时间戳：`01:23` / `1:02:03`，有小数时保留一位（`01:23.5`）。 */
    fun formatTimestamp(seconds: Double): String {
        val total = seconds.coerceAtLeast(0.0)
        val whole = floor(total).toLong()
        val fraction = total - whole
        val h = whole / 3600
        val m = (whole % 3600) / 60
        val s = whole % 60
        val base = if (h > 0) {
            "%d:%02d:%02d".format(h, m, s)
        } else {
            "%02d:%02d".format(m, s)
        }
        return if (fraction >= 0.05) {
            base + "." + (fraction * 10).roundToLong().coerceIn(0, 9)
        } else {
            base
        }
    }

    /** 文件名用时间戳（无冒号）：`01m23s` / `1h02m03s`，毫秒非零时附 `500ms`。 */
    fun formatForFilename(seconds: Double): String {
        val totalMillis = (seconds.coerceAtLeast(0.0) * 1000).roundToLong()
        val h = totalMillis / 3_600_000
        val m = (totalMillis % 3_600_000) / 60_000
        val s = (totalMillis % 60_000) / 1000
        val ms = totalMillis % 1000
        val base = if (h > 0) {
            "%dh%02dm%02ds".format(h, m, s)
        } else {
            "%02dm%02ds".format(m, s)
        }
        return if (ms > 0) base + "%03dms".format(ms) else base
    }

    /**
     * 钳制到可取帧范围：负数→0；已知时长时上限为时长前 0.1 秒
     * （正好落在结尾 ffmpeg 往往取不到帧），时长极短时上限为 0。
     * 时长未知（<=0）只钳下限。
     */
    fun clampTime(seconds: Double, durationSec: Double): Double {
        val lower = seconds.coerceAtLeast(0.0)
        if (durationSec <= 0.0 || !durationSec.isFinite()) return lower
        val upper = (durationSec - 0.1).coerceAtLeast(0.0)
        return lower.coerceAtMost(upper)
    }

    /**
     * ffmpeg 单帧导出参数（不含 ffmpeg 本体路径）。
     * 双 seek：`-ss` 在 `-i` 前粗跳到目标前 2 秒（快），`-i` 后再
     * 精确 seek 剩余部分（逐帧解码，精度准），兼顾速度与准确。
     */
    fun ffmpegArgs(
        inputPath: String,
        outputPath: String,
        timeSec: Double,
        format: FrameFormat,
        preview: Boolean = false,
    ): List<String> {
        val target = timeSec.coerceAtLeast(0.0)
        val coarse = (target - COARSE_SEEK_BACK_SEC).coerceAtLeast(0.0)
        val fine = target - coarse
        val args = mutableListOf(
            "-hide_banner", "-loglevel", "error", "-y",
            "-ss", formatSeekSeconds(coarse),
            "-i", inputPath,
            "-ss", formatSeekSeconds(fine),
            "-frames:v", "1",
            "-an",
        )
        if (preview) {
            // 预览图限宽 640，省流量/内存；-2 保持宽高比且为偶数。
            args += listOf("-vf", "scale='min(640,iw)':-2")
        }
        if (format == FrameFormat.JPG) {
            args += listOf("-q:v", "2")
        }
        args += outputPath
        return args
    }

    private const val COARSE_SEEK_BACK_SEC = 2.0

    /** seek 秒数格式化：整数不带小数点，小数保留毫秒精度并去尾零。 */
    fun formatSeekSeconds(seconds: Double): String {
        val millis = (seconds.coerceAtLeast(0.0) * 1000).roundToLong()
        val whole = millis / 1000
        val rem = millis % 1000
        if (rem == 0L) return whole.toString()
        return "$whole." + "%03d".format(rem).trimEnd('0')
    }

    /**
     * 导出文件名：`<视频主干> [<时间戳>].<ext>`。
     * 主干清掉路径非法字符，按 UTF-8 字节预算截断（总长 ≤ 180 字节，
     * 给同名序号留余量），中文长名不超 255 字节上限。主干为空回落 `frame`。
     */
    fun outputFileName(videoStem: String, timeSec: Double, format: FrameFormat): String {
        val suffix = " [${formatForFilename(timeSec)}].${format.extension}"
        val budget = MAX_FILENAME_BYTES - FilenameBudget.utf8Bytes(suffix)
        var stem = sanitizeStem(videoStem)
        if (stem.isEmpty()) stem = "frame"
        stem = FilenameBudget.truncateUtf8(stem, budget).trimEnd('.', ' ')
        if (stem.isEmpty()) stem = "frame"
        return stem + suffix
    }

    const val MAX_FILENAME_BYTES = 180

    private fun sanitizeStem(stem: String): String =
        stem.map { ch ->
            if (ch in "/\\:*?\"<>|" || ch.code < 0x20) '_' else ch
        }.joinToString("").trim().trim('.', ' ')
}
