package com.tidedl.app.database.backup

import com.tidedl.app.database.objects.CommandTemplate
import com.tidedl.app.database.objects.DownloadedVideoInfo
import com.tidedl.app.database.objects.OptionShortcut
import kotlinx.serialization.Serializable

/**
 * 备份文件结构。旧版只有 templates/shortcuts/downloadHistory；
 * 第八轮全量备份新增 formatVersion 与设置/失败链接/Cookie 元数据。
 *
 * 红线：[cookieMetadata] 只有站点/档案名/条数/时间，**没有** Cookie
 * 明文、密文、IV 或密钥信息（R2 加密禁令）。恢复后需重新登录。
 */
@Serializable
data class Backup(
    val templates: List<CommandTemplate>? = null,
    val shortcuts: List<OptionShortcut>? = null,
    val downloadHistory: List<DownloadedVideoInfo>? = null,
    /** 全量备份格式版本；旧备份为 null，按旧格式兼容导入。 */
    val formatVersion: Int? = null,
    val exportedAtMillis: Long? = null,
    val appVersion: String? = null,
    val settingsBooleans: Map<String, Boolean>? = null,
    val settingsInts: Map<String, Int>? = null,
    val settingsLongs: Map<String, Long>? = null,
    val settingsStrings: Map<String, String>? = null,
    val failedLinks: List<FailedLinkBackup>? = null,
    val cookieMetadata: List<CookieMetadataBackup>? = null,
)

@Serializable
data class FailedLinkBackup(
    val url: String,
    val normalizedUrl: String,
    val title: String? = null,
    val reason: String = "",
    val failedAtMillis: Long = 0L,
    val attempts: Int = 1,
    val source: String = "download",
)

/** Cookie 档案元数据（仅提示重新登录用，绝不含任何 Cookie 内容）。 */
@Serializable
data class CookieMetadataBackup(
    val siteKey: String,
    val label: String? = null,
    val cookieCount: Int = 0,
    val createdAtMillis: Long = 0L,
    val expiresAtMillis: Long? = null,
)
