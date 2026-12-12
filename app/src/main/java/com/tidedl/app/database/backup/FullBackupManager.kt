package com.tidedl.app.database.backup

import com.tidedl.app.App
import com.tidedl.app.tidedl.FailedLinkStore
import com.tidedl.app.util.DatabaseUtil
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.core.backup.FullBackupPolicy
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.queue.FailedLinkRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.koin.core.context.GlobalContext

/**
 * 全量备份导出/导入（第八轮，借鉴 YTDLnis 备份恢复思路，自研）。
 *
 * 内容：白名单设置、下载历史、失败链接、命令模板/快捷选项、
 * Cookie 档案**元数据**。红线：Cookie 明文/密文/IV 绝不进备份
 * （见 [FullBackupPolicy]），恢复后提示重新登录。
 *
 * 导入两阶段：[validate] 只解析校验并给摘要，不动现有数据；
 * 用户确认后 [apply] 才写入。校验失败/版本过新直接拒绝。
 */
object FullBackupManager {

    private val format = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    data class Summary(
        val formatVersion: Int?,
        val appVersion: String?,
        val settingsCount: Int,
        val historyCount: Int,
        val failedLinkCount: Int,
        val templateCount: Int,
        val shortcutCount: Int,
        /** 备份里记着的 Cookie 站点（恢复后需重新登录）。 */
        val cookieSites: List<String>,
    )

    sealed class Validation {
        data class Ok(val backup: Backup, val summary: Summary) : Validation()
        data class Rejected(val reason: Reason) : Validation()
        enum class Reason { PARSE_FAILED, VERSION_TOO_NEW, VERSION_INVALID, EMPTY }
    }

    data class ImportResult(
        val settingsApplied: Int,
        val databaseImported: Int,
        val failedLinksAfterMerge: Int,
        val cookieSitesNeedingRelogin: List<String>,
    )

    suspend fun exportToJson(): String {
        val settings = PreferenceUtil.exportSettings()
        val cookieMetadata = runCatching {
            val vault = GlobalContext.get().get<CookieVault>()
            FullBackupPolicy.sanitizeCookieMetadata(
                vault.listAllProfiles()
                    .filter { !it.cleared }
                    .map {
                        FullBackupPolicy.CookieMetadata(
                            siteKey = it.siteKey,
                            label = it.label,
                            cookieCount = it.cookieCount,
                            createdAtMillis = it.createdAtMillis,
                            expiresAtMillis = it.expiresAtMillis,
                        )
                    }
            ).map {
                CookieMetadataBackup(
                    siteKey = it.siteKey,
                    label = it.label,
                    cookieCount = it.cookieCount,
                    createdAtMillis = it.createdAtMillis,
                    expiresAtMillis = it.expiresAtMillis,
                )
            }
        }.getOrDefault(emptyList())

        val backup = Backup(
            templates = DatabaseUtil.getTemplateList(),
            shortcuts = DatabaseUtil.getShortcutList(),
            downloadHistory = DatabaseUtil.getDownloadHistoryList(),
            formatVersion = FullBackupPolicy.FORMAT_VERSION,
            exportedAtMillis = System.currentTimeMillis(),
            appVersion = App.packageInfo.versionName,
            settingsBooleans = settings.booleans,
            settingsInts = settings.ints,
            settingsLongs = settings.longs,
            settingsStrings = settings.strings,
            failedLinks = FailedLinkStore.links().map {
                FailedLinkBackup(
                    url = it.url,
                    normalizedUrl = it.normalizedUrl,
                    title = it.title,
                    reason = it.reason,
                    failedAtMillis = it.failedAtMillis,
                    attempts = it.attempts,
                    source = it.source,
                )
            },
            cookieMetadata = cookieMetadata,
        )
        return format.encodeToString(backup)
    }

    /** 只校验不写入：解析、版本、内容非空。失败不破坏现有数据。 */
    fun validate(json: String): Validation {
        val backup = runCatching { format.decodeFromString<Backup>(json) }
            .getOrElse { return Validation.Rejected(Validation.Reason.PARSE_FAILED) }
        when (FullBackupPolicy.checkVersion(backup.formatVersion)) {
            FullBackupPolicy.VersionVerdict.TOO_NEW ->
                return Validation.Rejected(Validation.Reason.VERSION_TOO_NEW)
            FullBackupPolicy.VersionVerdict.INVALID ->
                return Validation.Rejected(Validation.Reason.VERSION_INVALID)
            else -> Unit
        }
        val summary = summarize(backup)
        val total = summary.settingsCount + summary.historyCount +
            summary.failedLinkCount + summary.templateCount + summary.shortcutCount
        if (total == 0 && summary.cookieSites.isEmpty()) {
            return Validation.Rejected(Validation.Reason.EMPTY)
        }
        return Validation.Ok(backup, summary)
    }

    private fun summarize(backup: Backup): Summary {
        val settingsCount =
            FullBackupPolicy.filterBooleans(backup.settingsBooleans ?: emptyMap()).size +
                FullBackupPolicy.filterInts(backup.settingsInts ?: emptyMap()).size +
                FullBackupPolicy.filterLongs(backup.settingsLongs ?: emptyMap()).size +
                FullBackupPolicy.filterStrings(backup.settingsStrings ?: emptyMap()).size
        return Summary(
            formatVersion = backup.formatVersion,
            appVersion = backup.appVersion,
            settingsCount = settingsCount,
            historyCount = backup.downloadHistory?.size ?: 0,
            failedLinkCount = backup.failedLinks?.size ?: 0,
            templateCount = backup.templates?.size ?: 0,
            shortcutCount = backup.shortcuts?.size ?: 0,
            cookieSites = FullBackupPolicy.sanitizeCookieMetadata(
                (backup.cookieMetadata ?: emptyList()).map {
                    FullBackupPolicy.CookieMetadata(
                        siteKey = it.siteKey,
                        label = it.label,
                        cookieCount = it.cookieCount,
                        createdAtMillis = it.createdAtMillis,
                        expiresAtMillis = it.expiresAtMillis,
                    )
                }
            ).map { it.siteKey },
        )
    }

    /**
     * 应用已校验的备份。设置覆盖写入（白名单内），历史/模板/快捷选项
     * 合并去重，失败链接合并，Cookie 只回提示名单不建档案。
     */
    suspend fun apply(backup: Backup): ImportResult {
        val settingsApplied = PreferenceUtil.importSettings(
            PreferenceUtil.SettingsSnapshot(
                booleans = backup.settingsBooleans ?: emptyMap(),
                ints = backup.settingsInts ?: emptyMap(),
                longs = backup.settingsLongs ?: emptyMap(),
                strings = backup.settingsStrings ?: emptyMap(),
            )
        )
        val databaseImported = DatabaseUtil.importBackup(
            backup = backup,
            types = setOf(
                BackupUtil.BackupType.DownloadHistory,
                BackupUtil.BackupType.CommandTemplate,
                BackupUtil.BackupType.CommandShortcut,
            ),
        )
        val importedFailed = (backup.failedLinks ?: emptyList()).map {
            FailedLinkRecord(
                url = it.url,
                normalizedUrl = it.normalizedUrl,
                title = it.title,
                reason = it.reason,
                failedAtMillis = it.failedAtMillis,
                attempts = it.attempts,
                source = it.source,
            )
        }
        val merged = FullBackupPolicy.mergeFailedLinks(
            existing = FailedLinkStore.links(),
            imported = importedFailed,
        )
        FailedLinkStore.replaceAll(merged)
        return ImportResult(
            settingsApplied = settingsApplied,
            databaseImported = databaseImported,
            failedLinksAfterMerge = merged.size,
            cookieSitesNeedingRelogin = summarize(backup).cookieSites,
        )
    }
}
