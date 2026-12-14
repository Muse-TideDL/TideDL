package com.tidedl.core.frame

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.frame.FrameExportPolicy.FrameFormat
import com.tidedl.core.naming.FilenameBudget

object FrameExportPolicyTest {
    fun runAll(): TestReport {
        val h = TestHarness("FrameExportPolicy")

        // 时间解析
        h.eq("纯秒数", 90.0, FrameExportPolicy.parseTimeInput("90"))
        h.eq("纯秒数小数", 90.5, FrameExportPolicy.parseTimeInput("90.5"))
        h.eq("mm:ss", 90.0, FrameExportPolicy.parseTimeInput("1:30"))
        h.eq("mm:ss 小数秒", 90.5, FrameExportPolicy.parseTimeInput("01:30.5"))
        h.eq("hh:mm:ss", 3723.0, FrameExportPolicy.parseTimeInput("1:02:03"))
        h.eq("全角冒号", 90.0, FrameExportPolicy.parseTimeInput("1：30"))
        h.eq("分钟可超 59", 5400.0, FrameExportPolicy.parseTimeInput("90:00"))
        h.eq("首尾空格", 30.0, FrameExportPolicy.parseTimeInput(" 0:30 "))
        h.eq("空输入", null, FrameExportPolicy.parseTimeInput(""))
        h.eq("乱码", null, FrameExportPolicy.parseTimeInput("abc"))
        h.eq("负数", null, FrameExportPolicy.parseTimeInput("-5"))
        h.eq("秒超 60", null, FrameExportPolicy.parseTimeInput("1:60"))
        h.eq("分超 60（hh 形式）", null, FrameExportPolicy.parseTimeInput("1:60:00"))
        h.eq("段数过多", null, FrameExportPolicy.parseTimeInput("1:2:3:4"))
        h.eq("空段", null, FrameExportPolicy.parseTimeInput("1::30"))
        h.eq("分钟带小数", null, FrameExportPolicy.parseTimeInput("1.5:30"))

        // 时间格式化
        h.eq("显示 mm:ss", "01:23", FrameExportPolicy.formatTimestamp(83.0))
        h.eq("显示带小数", "01:23.5", FrameExportPolicy.formatTimestamp(83.5))
        h.eq("显示 h:mm:ss", "1:02:03", FrameExportPolicy.formatTimestamp(3723.0))
        h.eq("显示零", "00:00", FrameExportPolicy.formatTimestamp(0.0))
        h.eq("文件名 mm", "01m23s", FrameExportPolicy.formatForFilename(83.0))
        h.eq("文件名 h", "1h02m03s", FrameExportPolicy.formatForFilename(3723.0))
        h.eq("文件名毫秒", "01m23s500ms", FrameExportPolicy.formatForFilename(83.5))

        // 钳制
        h.eq("负数钳到 0", 0.0, FrameExportPolicy.clampTime(-3.0, 100.0))
        h.eq("超结尾钳到时长-0.1", 99.9, FrameExportPolicy.clampTime(150.0, 100.0))
        h.eq("范围内不动", 50.0, FrameExportPolicy.clampTime(50.0, 100.0))
        h.eq("时长未知只钳下限", 150.0, FrameExportPolicy.clampTime(150.0, 0.0))
        h.eq("极短视频钳到 0", 0.0, FrameExportPolicy.clampTime(1.0, 0.05))

        // ffmpeg 参数：双 seek
        val args = FrameExportPolicy.ffmpegArgs("/v/in.mp4", "/o/out.jpg", 83.5, FrameFormat.JPG)
        h.eq(
            "双 seek 参数",
            listOf(
                "-hide_banner", "-loglevel", "error", "-y",
                "-ss", "81.5", "-i", "/v/in.mp4",
                "-ss", "2", "-frames:v", "1", "-an", "-q:v", "2", "/o/out.jpg",
            ),
            args,
        )
        val early = FrameExportPolicy.ffmpegArgs("/v/in.mp4", "/o/out.png", 1.0, FrameFormat.PNG)
        h.check("目标<2s 粗跳为 0", early[5] == "0" && early[9] == "1")
        h.check("PNG 不带 -q:v", "-q:v" !in early)
        val preview = FrameExportPolicy.ffmpegArgs(
            "/v/in.mp4", "/o/p.jpg", 10.0, FrameFormat.JPG, preview = true,
        )
        h.check("预览带缩放滤镜", preview.contains("scale='min(640,iw)':-2"))
        h.eq("seek 格式化整数", "2", FrameExportPolicy.formatSeekSeconds(2.0))
        h.eq("seek 格式化小数去尾零", "81.5", FrameExportPolicy.formatSeekSeconds(81.5))
        h.eq("seek 格式化毫秒", "0.125", FrameExportPolicy.formatSeekSeconds(0.125))

        // 文件名
        h.eq(
            "普通文件名",
            "我的视频 [01m23s].jpg",
            FrameExportPolicy.outputFileName("我的视频", 83.0, FrameFormat.JPG),
        )
        h.eq(
            "非法字符替换",
            "a_b_c [00m05s].png",
            FrameExportPolicy.outputFileName("a/b:c", 5.0, FrameFormat.PNG),
        )
        h.eq(
            "空主干回落",
            "frame [00m00s].jpg",
            FrameExportPolicy.outputFileName("  ", 0.0, FrameFormat.JPG),
        )
        val longName = FrameExportPolicy.outputFileName("潮".repeat(200), 3723.5, FrameFormat.JPG)
        h.check(
            "中文长名字节预算",
            FilenameBudget.utf8Bytes(longName) <= FrameExportPolicy.MAX_FILENAME_BYTES,
        )
        h.check("长名保留后缀", longName.endsWith(" [1h02m03s500ms].jpg"))

        // 视频判定
        h.check("mp4 是视频", FrameExportPolicy.isVideoFileName("a.MP4"))
        h.check("mkv 是视频", FrameExportPolicy.isVideoFileName("a.mkv"))
        h.check("mp3 不是视频", !FrameExportPolicy.isVideoFileName("a.mp3"))
        h.check("jpg 不是视频", !FrameExportPolicy.isVideoFileName("a.jpg"))
        h.check("无扩展名不是视频", !FrameExportPolicy.isVideoFileName("video"))

        return h.report()
    }
}
