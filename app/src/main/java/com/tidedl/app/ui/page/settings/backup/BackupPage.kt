package com.tidedl.app.ui.page.settings.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tidedl.app.R
import com.tidedl.app.database.backup.Backup
import com.tidedl.app.database.backup.FullBackupManager
import com.tidedl.app.ui.component.PreferenceInfo
import com.tidedl.app.ui.component.PreferenceItem
import com.tidedl.app.ui.page.settings.BasePreferencePage
import com.tidedl.app.util.ToastUtil
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 备份与恢复页（第八轮）：导出走系统文件选择（CreateDocument），
 * 导入走文件选择（OpenDocument），先校验+摘要确认、再应用。
 * Cookie 本身绝不进备份，恢复后提示重新登录（见 FullBackupManager）。
 */
@Composable
fun BackupPage(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingBackup by remember { mutableStateOf<Backup?>(null) }
    var pendingSummary by remember { mutableStateOf<FullBackupManager.Summary?>(null) }
    var busy by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val ok = runCatching {
                val json = withContext(Dispatchers.IO) { FullBackupManager.exportToJson() }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("openOutputStream null")
                }
            }.isSuccess
            busy = false
            ToastUtil.makeToastSuspend(
                context.getString(
                    if (ok) R.string.tidedl_backup_exported
                    else R.string.tidedl_backup_export_failed
                )
            )
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val validation = runCatching {
                val json = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    } ?: error("openInputStream null")
                }
                withContext(Dispatchers.IO) { FullBackupManager.validate(json) }
            }.getOrNull()
            busy = false
            when (validation) {
                is FullBackupManager.Validation.Ok -> {
                    pendingBackup = validation.backup
                    pendingSummary = validation.summary
                }
                is FullBackupManager.Validation.Rejected -> {
                    ToastUtil.makeToastSuspend(
                        context.getString(
                            when (validation.reason) {
                                FullBackupManager.Validation.Reason.VERSION_TOO_NEW ->
                                    R.string.tidedl_backup_too_new
                                FullBackupManager.Validation.Reason.EMPTY ->
                                    R.string.tidedl_backup_empty
                                else -> R.string.tidedl_backup_invalid
                            }
                        )
                    )
                }
                null -> ToastUtil.makeToastSuspend(
                    context.getString(R.string.tidedl_backup_import_failed)
                )
            }
        }
    }

    BasePreferencePage(
        title = stringResource(R.string.tidedl_backup_restore),
        onBack = onNavigateBack,
    ) { padding ->
        LazyColumn(contentPadding = padding) {
            item {
                PreferenceItem(
                    title = stringResource(R.string.tidedl_backup_export),
                    description = stringResource(R.string.tidedl_backup_export_desc),
                    icon = Icons.Outlined.Backup,
                    enabled = !busy,
                ) {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    exportLauncher.launch("tidedl-backup-$stamp.json")
                }
            }
            item {
                PreferenceItem(
                    title = stringResource(R.string.tidedl_backup_import),
                    description = stringResource(R.string.tidedl_backup_import_desc),
                    icon = Icons.Outlined.Restore,
                    enabled = !busy,
                ) {
                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            item {
                PreferenceInfo(
                    text = stringResource(R.string.tidedl_backup_cookie_note, "—"),
                )
            }
        }
    }

    val backup = pendingBackup
    val summary = pendingSummary
    if (backup != null && summary != null) {
        AlertDialog(
            onDismissRequest = {
                pendingBackup = null
                pendingSummary = null
            },
            title = { Text(stringResource(R.string.tidedl_backup_confirm_title)) },
            text = {
                Text(
                    buildString {
                        append(
                            stringResource(
                                R.string.tidedl_backup_confirm_desc,
                                summary.settingsCount,
                                summary.historyCount,
                                summary.failedLinkCount,
                                summary.templateCount,
                            )
                        )
                        if (summary.cookieSites.isNotEmpty()) {
                            append("\n\n")
                            append(
                                stringResource(
                                    R.string.tidedl_backup_cookie_note,
                                    summary.cookieSites.joinToString(", "),
                                )
                            )
                        }
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val result = runCatching {
                                withContext(Dispatchers.IO) {
                                    FullBackupManager.apply(backup)
                                }
                            }.getOrNull()
                            busy = false
                            pendingBackup = null
                            pendingSummary = null
                            ToastUtil.makeToastSuspend(
                                when {
                                    result == null ->
                                        context.getString(R.string.tidedl_backup_import_failed)
                                    result.cookieSitesNeedingRelogin.isNotEmpty() ->
                                        context.getString(
                                            R.string.tidedl_backup_done_cookie,
                                            result.cookieSitesNeedingRelogin
                                                .joinToString(", "),
                                        )
                                    else -> context.getString(
                                        R.string.tidedl_backup_done,
                                        result.settingsApplied,
                                        result.databaseImported,
                                    )
                                }
                            )
                        }
                    },
                ) { Text(stringResource(R.string.tidedl_backup_import)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingBackup = null
                        pendingSummary = null
                    }
                ) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
