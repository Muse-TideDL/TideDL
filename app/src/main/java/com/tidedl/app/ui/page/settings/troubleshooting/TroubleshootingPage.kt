package com.tidedl.app.ui.page.settings.troubleshooting

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Spellcheck
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.App
import com.tidedl.app.R
import com.tidedl.app.ui.common.Route
import com.tidedl.app.ui.common.booleanState
import com.tidedl.app.ui.component.PreferenceInfo
import com.tidedl.app.ui.component.PreferenceItem
import com.tidedl.app.ui.component.PreferenceSubtitle
import com.tidedl.app.ui.component.PreferenceSwitch
import com.tidedl.app.ui.page.settings.BasePreferencePage
import com.tidedl.app.ui.page.settings.general.YtdlpUpdateChannelDialog
import com.tidedl.app.util.PreferenceUtil.getString
import com.tidedl.app.util.PreferenceUtil.updateBoolean
import com.tidedl.app.util.RESTRICT_FILENAMES
import com.tidedl.app.util.UpdateUtil
import com.tidedl.app.util.YT_DLP_VERSION
import com.tidedl.app.util.makeToast
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TroubleShootingPage(
    modifier: Modifier = Modifier,
    onNavigateTo: (String) -> Unit,
    onBack: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    BasePreferencePage(
        modifier = modifier,
        title = stringResource(R.string.trouble_shooting),
        onBack = onBack,
    ) {
        LazyColumn(contentPadding = it) {
            item {
                OutlinedCard(modifier = Modifier.padding(16.dp)) {
                    PreferenceInfo(
                        modifier = Modifier,
                        text = stringResource(R.string.issue_tracker_hint),
                    )
                    val knownIssueUrlTideDl = "https://github.com/Muse-TideDL/TideDL/issues"
                    PreferenceItem(
                        title = "TideDL Issue Tracker",
                        description = null,
                        icon = Icons.AutoMirrored.Outlined.OpenInNew,
                        onClick = { uriHandler.openUri(knownIssueUrlTideDl) },
                    )

                    val knownIssueUrlYtdlp = "https://github.com/yt-dlp/yt-dlp/issues/3766"
                    PreferenceItem(
                        title = "yt-dlp Issue Tracker",
                        description = null,
                        icon = Icons.AutoMirrored.Outlined.OpenInNew,
                        onClick = { uriHandler.openUri(knownIssueUrlYtdlp) },
                    )

                    Spacer(Modifier.height(8.dp))
                }
            }
            item { PreferenceSubtitle(text = stringResource(R.string.update)) }
            item {
                var isUpdating by remember { mutableStateOf(false) }
                var showYtdlpDialog by remember { mutableStateOf(false) }

                var ytdlpVersion by remember {
                    mutableStateOf(
                        YoutubeDL.getInstance().version(context.applicationContext)
                            ?: context.getString(R.string.ytdlp_update)
                    )
                }
                PreferenceItem(
                    title = stringResource(id = R.string.ytdlp_update_action),
                    description = ytdlpVersion,
                    leadingIcon = {
                        if (isUpdating) {
                            CircularProgressIndicator(
                                modifier =
                                    Modifier.padding(start = 8.dp, end = 16.dp)
                                        .size(24.dp)
                                        .padding(2.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Update,
                                contentDescription = null,
                                modifier = Modifier.padding(start = 8.dp, end = 16.dp).size(24.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                    isUpdating = true
                                    UpdateUtil.updateYtDlp()
                                    ytdlpVersion = YT_DLP_VERSION.getString()
                                }
                                .onFailure { th ->
                                    th.printStackTrace()
                                    withContext(Dispatchers.Main) {
                                        context.makeToast(
                                            App.context.getString(R.string.yt_dlp_update_fail)
                                        )
                                    }
                                }
                                .onSuccess {
                                    withContext(Dispatchers.Main) {
                                        context.makeToast(
                                            context.getString(R.string.yt_dlp_up_to_date) +
                                                " (${YT_DLP_VERSION.getString()})"
                                        )
                                    }
                                }
                            isUpdating = false
                        }
                    },
                    onClickLabel = stringResource(id = R.string.update),
                    trailingIcon = {
                        IconButton(onClick = { showYtdlpDialog = true }) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(id = R.string.open_settings),
                            )
                        }
                    },
                )
                if (showYtdlpDialog) {
                    YtdlpUpdateChannelDialog(onDismissRequest = { showYtdlpDialog = false })
                }
            }

            // 第十二轮 alpha.11：YouTube 环境信息 + 本地失败分类统计。
            // 如实说明随包能力边界（QuickJS 有、PO Token/curl-cffi 无），
            // 统计仅本机 MMKV、无痕不记、可清零。
            item { PreferenceSubtitle(text = stringResource(R.string.tidedl_yt_section)) }
            item {
                val ytStats by com.tidedl.app.tidedl.YoutubeFailureStore.statsFlow
                    .collectAsStateWithLifecycle()
                val ytdlpVersionText = remember {
                    YoutubeDL.getInstance().version(context.applicationContext)
                        ?: YT_DLP_VERSION.getString().ifBlank { "?" }
                }
                OutlinedCard(modifier = Modifier.padding(16.dp)) {
                    PreferenceInfo(
                        text = stringResource(R.string.tidedl_yt_env_info, ytdlpVersionText),
                    )
                    PreferenceInfo(
                        text = stringResource(R.string.tidedl_yt_env_limits),
                    )
                    PreferenceItem(
                        title = stringResource(R.string.tidedl_yt_stats_title),
                        description = stringResource(R.string.tidedl_yt_stats_desc),
                        icon = Icons.Outlined.Settings,
                    )
                    if (ytStats.total == 0) {
                        PreferenceInfo(
                            text = stringResource(R.string.tidedl_yt_stats_none),
                        )
                    } else {
                        com.tidedl.core.engine.YoutubeFailureCategory.entries
                            .filter { ytStats.countOf(it) > 0 }
                            .forEach { category ->
                                PreferenceItem(
                                    title = stringResource(
                                        R.string.tidedl_yt_stats_count,
                                        stringResource(
                                            com.tidedl.app.tidedl
                                                .youtubeFailureLabelRes(category)
                                        ),
                                        ytStats.countOf(category),
                                    ),
                                    description = null,
                                )
                            }
                        PreferenceItem(
                            title = stringResource(
                                R.string.tidedl_yt_stats_total, ytStats.total
                            ),
                            description = if (ytStats.lastFailureAtMillis > 0L) {
                                stringResource(
                                    R.string.tidedl_yt_stats_last,
                                    java.text.SimpleDateFormat(
                                        "yyyy-MM-dd HH:mm", java.util.Locale.getDefault()
                                    ).format(java.util.Date(ytStats.lastFailureAtMillis)),
                                )
                            } else {
                                null
                            },
                        )
                        PreferenceItem(
                            title = stringResource(R.string.tidedl_yt_stats_clear),
                            description = null,
                            icon = Icons.Outlined.Settings,
                            onClick = {
                                com.tidedl.app.tidedl.YoutubeFailureStore.clear()
                                context.makeToast(R.string.tidedl_yt_stats_cleared)
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }

            item { PreferenceSubtitle(text = stringResource(R.string.network)) }
            item {
                PreferenceItem(
                    title = stringResource(R.string.cookies),
                    description = stringResource(R.string.cookies_desc),
                    icon = Icons.Outlined.Cookie,
                    onClick = { onNavigateTo(Route.COOKIE_PROFILE) },
                )
            }
            item { PreferenceSubtitle(text = stringResource(R.string.download_directory)) }
            item {
                // 第八轮：临时文件清理（只清 tmp 目录残留分片，不动下载文件）。
                var tempSizeText by remember { mutableStateOf<String?>(null) }
                var cleaning by remember { mutableStateOf(false) }
                fun tempDirs() = listOf(
                    com.tidedl.app.util.FileUtil.getExternalTempDir(),
                    with(com.tidedl.app.util.FileUtil) { context.getInternalTempDir() },
                )
                fun refreshSize() {
                    scope.launch(Dispatchers.IO) {
                        val bytes = tempDirs().sumOf { dir ->
                            dir.walkTopDown().filter { it.isFile }
                                .sumOf { it.length() }
                        }
                        tempSizeText = when {
                            bytes <= 0L -> context.getString(R.string.tidedl_temp_none)
                            bytes < 1024L * 1024 -> "${bytes / 1024} KB"
                            else -> String.format(
                                java.util.Locale.US, "%.1f MB", bytes / 1048576.0
                            )
                        }
                    }
                }
                androidx.compose.runtime.LaunchedEffect(Unit) { refreshSize() }
                PreferenceItem(
                    title = stringResource(R.string.tidedl_temp_cleanup),
                    description = stringResource(
                        R.string.tidedl_temp_cleanup_desc, tempSizeText ?: "…"
                    ),
                    icon = Icons.Outlined.Settings,
                    enabled = !cleaning,
                    onClick = {
                        cleaning = true
                        scope.launch(Dispatchers.IO) {
                            var count = 0
                            tempDirs().forEach { dir ->
                                count += com.tidedl.app.util.FileUtil.clearTempFiles(dir)
                            }
                            withContext(Dispatchers.Main) {
                                context.makeToast(
                                    context.getString(R.string.tidedl_temp_cleaned, count)
                                )
                            }
                            cleaning = false
                            refreshSize()
                        }
                    },
                )
            }
            item {
                var restrictFilenames by RESTRICT_FILENAMES.booleanState
                PreferenceSwitch(
                    title = stringResource(id = R.string.restrict_filenames),
                    icon = Icons.Outlined.Spellcheck,
                    description = stringResource(id = R.string.restrict_filenames_desc),
                    isChecked = restrictFilenames,
                ) {
                    restrictFilenames = !restrictFilenames
                    RESTRICT_FILENAMES.updateBoolean(restrictFilenames)
                }
            }
        }
    }
}
