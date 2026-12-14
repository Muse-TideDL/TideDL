package com.tidedl.app.tidedl

import com.tidedl.app.util.UpdateUtil
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第二轮修复（2026-12-10）回归测试：yt-dlp 版本下限比较。
 *
 * 背景：随包内置的 yt-dlp 已升到 2026.12.06（app/src/main/res/raw/ytdlp
 * 覆盖库自带的 R.raw.ytdlp），但已安装用户磁盘上已有旧二进制，更新器
 * 的每周节流会让设置页继续显示旧版本。记录版本低于下限时绕过节流。
 * isYtDlpOlderThan 是纯函数，这里直接测比较逻辑。
 */
class UpdateUtilTest {

    @Test
    fun olderThanFloor() {
        // 库 0.18.1 内嵌的 2025.11.12、0.18.0 内嵌的 2025.09.26 都低于下限
        assertTrue(UpdateUtil.isYtDlpOlderThan("2025.11.12"))
        assertTrue(UpdateUtil.isYtDlpOlderThan("2025.09.26"))
        // 从未更新过（空串）视为低于下限
        assertTrue(UpdateUtil.isYtDlpOlderThan(""))
        assertTrue(UpdateUtil.isYtDlpOlderThan("2026.12.05"))
        // 第十三轮随包下限升至 2026.12.12，上一随包版 2026.12.06 也低于下限
        assertTrue(UpdateUtil.isYtDlpOlderThan("2026.12.06"))
    }

    @Test
    fun notOlderThanFloor() {
        assertFalse(UpdateUtil.isYtDlpOlderThan("2026.12.12"))
        // nightly 开发版 2026.12.13.232658.dev0 比稳定版 2026.12.12 新
        assertFalse(UpdateUtil.isYtDlpOlderThan("2026.12.13.232658.dev0"))
        assertFalse(UpdateUtil.isYtDlpOlderThan("2027.01.01"))
    }

    @Test
    fun bundledFloorMatchesBundledBinary() {
        // 与 app/src/main/res/raw/ytdlp 的实际版本一致（下载时以官方
        // SHA2-256SUMS 校验，python3 yt-dlp --version 打印 2026.12.12）
        assertTrue(UpdateUtil.BUNDLED_YT_DLP_VERSION == "2026.12.12")
    }
}
