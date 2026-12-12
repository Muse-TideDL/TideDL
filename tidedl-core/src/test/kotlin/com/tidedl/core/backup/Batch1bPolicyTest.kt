package com.tidedl.core.backup

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.cookie.CookieHealth
import com.tidedl.core.naming.FilenameBudget
import com.tidedl.core.naming.FilenamePreview
import com.tidedl.core.queue.FailedLinkRecord
import com.tidedl.core.update.IncognitoPolicy
import com.tidedl.core.update.UpdateCheckPolicy

/** 第八轮 core 策略测试：备份红线/文件名预览/Cookie 健康/更新与无痕。 */
object Batch1bPolicyTest {

    private fun failed(url: String, at: Long, attempts: Int = 1) = FailedLinkRecord(
        url = url,
        normalizedUrl = url,
        title = null,
        reason = "boom",
        failedAtMillis = at,
        attempts = attempts,
        source = "download",
    )

    fun runAll(): TestReport {
        val h = TestHarness("Batch1bPolicyTest")

        // --- 备份版本判定 ---
        h.eq("当前版本可导入", FullBackupPolicy.VersionVerdict.OK,
            FullBackupPolicy.checkVersion(FullBackupPolicy.FORMAT_VERSION))
        h.eq("无版本号按旧格式", FullBackupPolicy.VersionVerdict.LEGACY_NO_VERSION,
            FullBackupPolicy.checkVersion(null))
        h.eq("未来版本拒绝", FullBackupPolicy.VersionVerdict.TOO_NEW,
            FullBackupPolicy.checkVersion(FullBackupPolicy.MAX_SUPPORTED_VERSION + 1))
        h.eq("版本 0 损坏", FullBackupPolicy.VersionVerdict.INVALID,
            FullBackupPolicy.checkVersion(0))
        h.eq("负版本损坏", FullBackupPolicy.VersionVerdict.INVALID,
            FullBackupPolicy.checkVersion(-3))

        // --- 设置白名单与红线 ---
        val bools = FullBackupPolicy.filterBooleans(
            mapOf("quick_download" to true, "proxy_url" to true, "unknown_key" to false)
        )
        h.eq("白名单布尔保留", true, bools["quick_download"])
        h.check("代理键不进备份", "proxy_url" !in bools)
        h.check("未知键丢弃", "unknown_key" !in bools)
        val strings = FullBackupPolicy.filterStrings(
            mapOf(
                "output_template" to "%(title)s.%(ext)s",
                "download_dir" to "/storage/emulated/0/Download",
                "user_agent_string" to "secret-ua",
                "sd_card_uri" to "content://x",
            )
        )
        h.eq("模板字符串保留", "%(title)s.%(ext)s", strings["output_template"])
        h.check("目录路径不进备份", "download_dir" !in strings)
        h.check("UA 自定义串不进备份", "user_agent_string" !in strings)
        h.check("SD 卡 URI 不进备份", "sd_card_uri" !in strings)
        val ints = FullBackupPolicy.filterInts(mapOf("quality" to 3, "task_list" to 1))
        h.eq("白名单整数保留", 3, ints["quality"])
        h.check("任务列表键不进备份", "task_list" !in ints)
        h.check("白名单与禁名单无交集",
            (FullBackupPolicy.BOOLEAN_KEYS + FullBackupPolicy.INT_KEYS +
                FullBackupPolicy.LONG_KEYS + FullBackupPolicy.STRING_KEYS)
                .intersect(FullBackupPolicy.FORBIDDEN_KEYS).isEmpty())

        // --- Cookie 元数据清洗（只有元数据，无密文字段） ---
        val meta = FullBackupPolicy.sanitizeCookieMetadata(
            listOf(
                FullBackupPolicy.CookieMetadata("x", "X 登录", 12, 100L, null),
                FullBackupPolicy.CookieMetadata("x", "X 新登录", 15, 200L, null),
                FullBackupPolicy.CookieMetadata("  ", null, 1, 300L, null),
                FullBackupPolicy.CookieMetadata("youtube", null, -5, 50L, 999L),
            )
        )
        h.eq("同站点只留最新", 2, meta.size)
        h.eq("保留最新一份", "X 新登录", meta.first { it.siteKey == "x" }.label)
        h.eq("条数钳制非负", 0, meta.first { it.siteKey == "youtube" }.cookieCount)

        // --- 失败链接合并 ---
        val merged = FullBackupPolicy.mergeFailedLinks(
            existing = listOf(failed("https://x.com/a/status/1", at = 100L, attempts = 2)),
            imported = listOf(
                failed("https://x.com/a/status/1?token=secret123", at = 200L, attempts = 1),
                failed("https://x.com/b/status/2", at = 150L),
            ),
        )
        // token 参数清洗后与现有同键去重：只剩 2 条。
        h.eq("合并去重", 2, merged.size)
        h.check("敏感参数已清洗", merged.none { "secret123" in it.url })
        h.eq("attempts 取较大", 2,
            merged.first { it.normalizedUrl.contains("/a/") }.attempts)
        h.eq("按时间倒序", 200L, merged.first().failedAtMillis)
        val capped = FullBackupPolicy.mergeFailedLinks(
            existing = emptyList(),
            imported = (1..60).map { failed("https://x.com/u/status/$it", at = it.toLong()) },
        )
        h.eq("合并截到上限", 50, capped.size)

        // --- 文件名预览 ---
        val preview = FilenamePreview.render("%(title).140B [%(id)s].%(ext)s")
        h.check("长标题被截断", preview.truncated)
        h.check("预览不超 255 字节", !preview.overLimit)
        h.check("预览保留完整 id", "[2130906662970253312]" in preview.fileName)
        h.check("预览以扩展名结尾", preview.fileName.endsWith(".mp4"))
        h.eq("字节数自洽", FilenameBudget.utf8Bytes(preview.fileName),
            preview.fileNameBytes)
        val unguarded = FilenamePreview.render("%(title)s.%(ext)s")
        h.check("无上限模板被守卫改写",
            unguarded.guardedTemplate != "%(title)s.%(ext)s")
        h.check("守卫后预览不超限", !unguarded.overLimit)
        val short = FilenamePreview.render(
            "%(uploader)s - %(title)s.%(ext)s",
            fields = FilenamePreview.SAMPLE_FIELDS + ("title" to "短标题"),
        )
        h.eq("短标题完整渲染", "示例作者 - 短标题.mp4", short.fileName)
        h.check("短标题不截断", !short.truncated)
        val unknown = FilenamePreview.render("%(title)s-%(nosuchfield)s.%(ext)s")
        h.eq("未知字段列出", listOf("nosuchfield"), unknown.unknownFields)
        val dirPreview = FilenamePreview.render("%(playlist)s/%(title).140B.%(ext)s")
        h.eq("目录段保留", "示例播放列表", dirPreview.renderedPath.substringBefore('/'))
        h.check("文件名段不含目录", '/' !in dirPreview.fileName)

        // --- Cookie 健康 ---
        val day = 86_400_000L
        val now = 1_000L * day
        h.eq("新保存为 FRESH", CookieHealth.Status.FRESH,
            CookieHealth.assess(now - day, null, false, now))
        h.eq("30 天为 AGING", CookieHealth.Status.AGING,
            CookieHealth.assess(now - 30 * day, null, false, now))
        h.eq("90 天为 STALE", CookieHealth.Status.STALE,
            CookieHealth.assess(now - 90 * day, null, false, now))
        h.eq("过期为 EXPIRED", CookieHealth.Status.EXPIRED,
            CookieHealth.assess(now - day, now - 1, false, now))
        h.eq("清除为 CLEARED", CookieHealth.Status.CLEARED,
            CookieHealth.assess(now - day, null, true, now))
        h.eq("保存天数", 45L, CookieHealth.ageDays(now - 45 * day, now))
        h.check("STALE 提示重登", CookieHealth.needsReloginHint(CookieHealth.Status.STALE))
        h.check("FRESH 不提示", !CookieHealth.needsReloginHint(CookieHealth.Status.FRESH))
        h.check("敏感帖失败像登录问题",
            CookieHealth.looksLikeLoginFailure("No video could be found; possibly sensitive"))
        h.check("401 像登录问题", CookieHealth.looksLikeLoginFailure("HTTP Error 401"))
        h.check("中文登录提示命中", CookieHealth.looksLikeLoginFailure("需要登录后查看"))
        h.check("网络失败不误报", !CookieHealth.looksLikeLoginFailure("Connection timed out"))
        h.check("空原因不误报", !CookieHealth.looksLikeLoginFailure(null))

        // --- 更新检查策略 ---
        h.check("从未检查应查", UpdateCheckPolicy.shouldAutoCheck(0L, now))
        h.check("24h 内不重复查",
            !UpdateCheckPolicy.shouldAutoCheck(now - day + 1, now))
        h.check("满 24h 应查", UpdateCheckPolicy.shouldAutoCheck(now - day, now))
        h.check("时钟回拨应查", UpdateCheckPolicy.shouldAutoCheck(now + day, now))
        h.check("有新版且未提醒过",
            UpdateCheckPolicy.shouldNotify("0.1.0-alpha.6", "0.1.0-alpha.7", null))
        h.check("同版本已提醒不重复",
            !UpdateCheckPolicy.shouldNotify("0.1.0-alpha.6", "0.1.0-alpha.7", "0.1.0-alpha.7"))
        h.check("提醒过旧版、新版再提醒",
            UpdateCheckPolicy.shouldNotify("0.1.0-alpha.6", "0.1.0-alpha.8", "0.1.0-alpha.7"))
        h.check("无新版不提醒",
            !UpdateCheckPolicy.shouldNotify("0.1.0-alpha.7", "0.1.0-alpha.7", null))
        h.check("旧版不提醒",
            !UpdateCheckPolicy.shouldNotify("0.1.0-alpha.7", "0.1.0-alpha.1", null))
        h.check("版本比较 alpha 递增",
            UpdateCheckPolicy.compareVersions("0.1.0-alpha.7", "0.1.0-alpha.6") > 0)
        h.check("版本比较带 v 前缀",
            UpdateCheckPolicy.compareVersions("v1.2.0", "1.1.9") > 0)

        // --- 无痕策略 ---
        h.check("无痕不记历史", !IncognitoPolicy.shouldRecordHistory(true))
        h.check("无痕不记失败链接", !IncognitoPolicy.shouldRecordFailedLink(true))
        h.check("正常记历史", IncognitoPolicy.shouldRecordHistory(false))
        h.check("正常记失败链接", IncognitoPolicy.shouldRecordFailedLink(false))

        return h.report()
    }
}
