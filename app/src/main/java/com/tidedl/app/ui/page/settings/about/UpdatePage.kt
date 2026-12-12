package com.tidedl.app.ui.page.settings.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tidedl.app.App
import com.tidedl.app.R
import com.tidedl.app.ui.common.intState
import com.tidedl.app.ui.component.BackButton
import com.tidedl.app.ui.component.PreferenceInfo
import com.tidedl.app.ui.component.PreferenceSingleChoiceItem
import com.tidedl.app.ui.component.PreferenceSubtitle
import com.tidedl.app.ui.component.PreferenceSwitchWithContainer
import com.tidedl.app.ui.page.UpdateDialog
import com.tidedl.app.util.APP_UPDATE_LAST_CHECK
import com.tidedl.app.util.AUTO_UPDATE
import com.tidedl.app.util.PRE_RELEASE
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.util.PreferenceUtil.getLong
import com.tidedl.app.util.PreferenceUtil.getString
import com.tidedl.app.util.PreferenceUtil.updateBoolean
import com.tidedl.app.util.PreferenceUtil.updateInt
import com.tidedl.app.util.PreferenceUtil.updateLong
import com.tidedl.app.util.STABLE
import com.tidedl.app.util.ToastUtil
import com.tidedl.app.util.UPDATE_CHANNEL
import com.tidedl.app.util.UpdateUtil
import com.tidedl.app.util.YT_DLP_UPDATE_TIME
import com.tidedl.app.util.YT_DLP_VERSION
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdatePage(onNavigateBack: () -> Unit) {
    val scrollBehavior =
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
            rememberTopAppBarState(),
            canScroll = { true },
        )
    var autoUpdate by remember { mutableStateOf(PreferenceUtil.isAutoUpdateEnabled()) }
    var updateChannel by UPDATE_CHANNEL.intState
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var release by remember { mutableStateOf(UpdateUtil.Release()) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showUnavailableDialog by remember { mutableStateOf(App.isFDroidBuild()) }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(modifier = Modifier, text = stringResource(id = R.string.auto_update))
                },
                navigationIcon = { BackButton { onNavigateBack() } },
                scrollBehavior = scrollBehavior,
            )
        },
        content = { paddings ->
            LazyColumn(modifier = Modifier.padding(paddings)) {
                item {
                    PreferenceSwitchWithContainer(
                        title = stringResource(id = R.string.enable_auto_update),
                        icon = null,
                        isChecked = autoUpdate,
                    ) {
                        autoUpdate = !autoUpdate
                        AUTO_UPDATE.updateBoolean(autoUpdate)
                    }
                }
                item {
                    // 第八轮：版本信息与检查状态一目了然，只提示不自更新。
                    var ytdlpVersion by remember { mutableStateOf(YT_DLP_VERSION.getString()) }
                    var lastChecked by remember {
                        mutableStateOf(APP_UPDATE_LAST_CHECK.getLong())
                    }
                    var checkingYtdlp by remember { mutableStateOf(false) }
                    val lastCheckedText = if (lastChecked <= 0L) {
                        stringResource(R.string.tidedl_never_checked)
                    } else {
                        stringResource(
                            R.string.tidedl_last_checked,
                            java.text.SimpleDateFormat(
                                "yyyy-MM-dd HH:mm", java.util.Locale.US
                            ).format(java.util.Date(lastChecked)),
                        )
                    }
                    PreferenceInfo(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        text = buildString {
                            append(stringResource(R.string.tidedl_current_version))
                            append(": ")
                            append(App.packageInfo.versionName ?: "-")
                            append("\n")
                            append(stringResource(R.string.tidedl_ytdlp_version_label))
                            append(": ")
                            append(ytdlpVersion.ifBlank { UpdateUtil.BUNDLED_YT_DLP_VERSION })
                            append("\n")
                            append(lastCheckedText)
                            append("\n")
                            append(stringResource(R.string.tidedl_update_hint))
                        },
                    )
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ProgressIndicatorButton(
                            modifier = Modifier.padding(horizontal = 24.dp)
                                .padding(bottom = 12.dp),
                            text = stringResource(R.string.tidedl_check_ytdlp_now),
                            icon = Icons.Outlined.Update,
                            isLoading = checkingYtdlp,
                        ) {
                            if (!checkingYtdlp) scope.launch {
                                checkingYtdlp = true
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        UpdateUtil.updateYtDlp()
                                    }
                                    ytdlpVersion = YT_DLP_VERSION.getString()
                                    lastChecked = System.currentTimeMillis()
                                    APP_UPDATE_LAST_CHECK.updateLong(lastChecked)
                                    ToastUtil.makeToastSuspend(
                                        context.getString(R.string.yt_dlp_up_to_date) +
                                            " (${ytdlpVersion})"
                                    )
                                }.onFailure {
                                    ToastUtil.makeToastSuspend(
                                        context.getString(R.string.yt_dlp_update_fail)
                                    )
                                }
                                checkingYtdlp = false
                            }
                        }
                    }
                }
                item {
                    PreferenceSubtitle(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        text = stringResource(id = R.string.update_channel),
                    )
                }
                item {
                    PreferenceSingleChoiceItem(
                        text = stringResource(id = R.string.stable_channel),
                        selected = updateChannel == STABLE,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        updateChannel = STABLE
                        UPDATE_CHANNEL.updateInt(updateChannel)
                    }
                }

                item {
                    PreferenceSingleChoiceItem(
                        text = stringResource(id = R.string.pre_release_channel),
                        selected = updateChannel == PRE_RELEASE,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        updateChannel = PRE_RELEASE
                        UPDATE_CHANNEL.updateInt(updateChannel)
                    }
                }
                item {
                    var isLoading by remember { mutableStateOf(false) }
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ProgressIndicatorButton(
                            modifier =
                                Modifier.padding(horizontal = 24.dp)
                                    .padding(top = 6.dp)
                                    .padding(bottom = 12.dp),
                            text = stringResource(id = R.string.check_for_updates),
                            icon = Icons.Outlined.Update,
                            isLoading = isLoading,
                        ) {
                            if (!isLoading)
                                scope.launch {
                                    runCatching {
                                            isLoading = true
                                            APP_UPDATE_LAST_CHECK.updateLong(
                                                System.currentTimeMillis()
                                            )
                                            withContext(Dispatchers.IO) {
                                                UpdateUtil.checkForUpdate()?.let {
                                                    release = it
                                                    showUpdateDialog = true
                                                }
                                                    ?: ToastUtil.makeToastSuspend(
                                                        context.getString(R.string.app_up_to_date)
                                                    )
                                            }
                                            isLoading = false
                                        }
                                        .onFailure {
                                            it.printStackTrace()
                                            ToastUtil.makeToastSuspend(
                                                context.getString(R.string.app_update_failed)
                                            )
                                            isLoading = false
                                        }
                                }
                        }
                    }
                    androidx.compose.material3.HorizontalDivider()
                }
                item {
                    PreferenceInfo(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        text = stringResource(id = R.string.update_channel_desc),
                    )
                }
            }
        },
    )
    if (showUpdateDialog)
        UpdateDialog(onDismissRequest = { showUpdateDialog = false }, release = release)

    if (showUnavailableDialog) {
        AutoUpdateUnavailableDialog {
            showUnavailableDialog = false
            onNavigateBack()
        }
    }
}

@Composable
fun ProgressIndicatorButton(
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        modifier = modifier,
        onClick = onClick,
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        if (isLoading)
            Box(modifier = Modifier.size(18.dp)) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp).align(Alignment.Center),
                    strokeWidth = 3.dp,
                )
            }
        else Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text = text, modifier = Modifier.padding(start = 8.dp))
    }
}
