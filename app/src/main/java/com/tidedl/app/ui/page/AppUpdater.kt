package com.tidedl.app.ui.page

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.tidedl.app.R
import com.tidedl.app.util.APP_UPDATE_LAST_CHECK
import com.tidedl.app.util.APP_UPDATE_NOTIFIED_VERSION
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.util.PreferenceUtil.getLong
import com.tidedl.app.util.PreferenceUtil.getString
import com.tidedl.app.util.PreferenceUtil.updateLong
import com.tidedl.app.util.PreferenceUtil.updateString
import com.tidedl.app.util.ToastUtil
import com.tidedl.app.util.UpdateUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AppUpdater() {

    val context = LocalContext.current

    var showUpdateDialog by rememberSaveable { mutableStateOf(false) }
    var currentDownloadStatus by remember {
        mutableStateOf(UpdateUtil.DownloadStatus.NotYet as UpdateUtil.DownloadStatus)
    }
    val scope = rememberCoroutineScope()
    var updateJob: Job? = null
    var release by remember { mutableStateOf(UpdateUtil.Release()) }
    val settings =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            UpdateUtil.installLatestApk()
        }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
            if (result) {
                UpdateUtil.installLatestApk()
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    if (!context.packageManager.canRequestPackageInstalls())
                        settings.launch(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}"),
                            )
                        )
                    else UpdateUtil.installLatestApk()
                }
            }
        }

    LaunchedEffect(Unit) {
        if (
            !PreferenceUtil.isNetworkAvailableForDownload() || !PreferenceUtil.isAutoUpdateEnabled()
        )
            return@LaunchedEffect
        // 第八轮：自动检查 24 小时节流，同一新版只提醒一次，不骚扰。
        val now = System.currentTimeMillis()
        if (!com.tidedl.core.update.UpdateCheckPolicy.shouldAutoCheck(
                APP_UPDATE_LAST_CHECK.getLong(), now
            )
        ) {
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            runCatching {
                    APP_UPDATE_LAST_CHECK.updateLong(now)
                    UpdateUtil.checkForUpdate()?.let { found ->
                        val latest = found.name ?: found.tagName ?: ""
                        val current = com.tidedl.app.App.packageInfo.versionName ?: ""
                        if (com.tidedl.core.update.UpdateCheckPolicy.shouldNotify(
                                current, latest, APP_UPDATE_NOTIFIED_VERSION.getString()
                            )
                        ) {
                            APP_UPDATE_NOTIFIED_VERSION.updateString(latest)
                            release = found
                            showUpdateDialog = true
                        }
                    }
                }
                .onFailure { it.printStackTrace() }
        }
    }

    if (showUpdateDialog) {
        UpdateDialogImpl(
            onDismissRequest = {
                showUpdateDialog = false
                updateJob?.cancel()
            },
            title = release.name.toString(),
            onConfirmUpdate = {
                updateJob =
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                                UpdateUtil.downloadApk(release = release).collect { downloadStatus
                                    ->
                                    currentDownloadStatus = downloadStatus
                                    if (downloadStatus is UpdateUtil.DownloadStatus.Finished) {
                                        launcher.launch(
                                            Manifest.permission.REQUEST_INSTALL_PACKAGES
                                        )
                                    }
                                }
                            }
                            .onFailure {
                                it.printStackTrace()
                                currentDownloadStatus = UpdateUtil.DownloadStatus.NotYet
                                ToastUtil.makeToastSuspend(
                                    context.getString(R.string.app_update_failed)
                                )
                                return@launch
                            }
                    }
            },
            releaseNote = release.body.toString(),
            downloadStatus = currentDownloadStatus,
        )
    }
}
