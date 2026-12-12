package com.tidedl.app

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.ui.common.LocalDarkTheme
import com.tidedl.app.ui.common.SettingsProvider
import com.tidedl.app.ui.component.TideDLModalBottomSheet
import com.tidedl.app.ui.page.downloadv2.configure.Config
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialog
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.Action
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SelectionState
import com.tidedl.app.ui.page.downloadv2.configure.DuplicatePromptDialog
import com.tidedl.app.ui.page.downloadv2.configure.FormatPage
import com.tidedl.app.ui.page.downloadv2.configure.PlaylistSelectionPage
import com.tidedl.app.ui.theme.TideDLTheme
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.util.matchUrlFromSharedText
import com.tidedl.app.util.setLanguage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.androidx.viewmodel.ext.android.getViewModel

private const val TAG = "QuickDownloadActivity"

/**
 * 分享入口（第七轮强化，借鉴 YTDLnis 分享底部卡设计思路，自研实现）：
 * 从 X 等 App 分享链接过来时先弹底部卡——快速下载 / 预设下载 / 图片 /
 * 打开配置——不用进主页再粘贴。选「打开配置」才走原配置弹窗流程。
 */
class QuickDownloadActivity : ComponentActivity() {
    private var sharedUrlCached: String = ""

    private enum class Stage { ShareCard, Configure, Done }

    private fun Intent.getSharedURL(): String? {
        val intent = this

        return when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.dataString
            }

            Intent.ACTION_SEND -> {
                intent.getStringExtra(Intent.EXTRA_TEXT)?.let { sharedContent ->
                    intent.removeExtra(Intent.EXTRA_TEXT)
                    matchUrlFromSharedText(sharedContent)
                }
            }

            else -> {
                null
            }
        }
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getSharedURL()?.let { sharedUrlCached = it }

        if (sharedUrlCached.isEmpty()) {
            finish()
        }

        App.startService()

        enableEdgeToEdge()

        window.run {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                setType(WindowManager.LayoutParams.TYPE_SYSTEM_ALERT)
            }
        }

        if (Build.VERSION.SDK_INT < 33) {
            runBlocking { setLanguage(PreferenceUtil.getLocaleFromPreference()) }
        }

        val viewModel: DownloadDialogViewModel = getViewModel()

        setContent {
            SettingsProvider(calculateWindowSizeClass(this).widthSizeClass) {
                TideDLTheme(
                    darkTheme = LocalDarkTheme.current.isDarkTheme(),
                    isHighContrastModeEnabled = LocalDarkTheme.current.isHighContrastModeEnabled,
                ) {
                    var preferences by remember {
                        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
                    }
                    var stage by remember { mutableStateOf(Stage.ShareCard) }

                    val sheetValue = viewModel.sheetValueFlow.collectAsStateWithLifecycle().value
                    val state = viewModel.sheetStateFlow.collectAsStateWithLifecycle().value
                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    val selectionState =
                        viewModel.selectionStateFlow.collectAsStateWithLifecycle().value
                    val duplicatePrompt =
                        viewModel.duplicatePromptFlow.collectAsStateWithLifecycle().value

                    var showDialog by remember { mutableStateOf(false) }

                    LaunchedEffect(sheetValue, selectionState, stage, duplicatePrompt) {
                        when (stage) {
                            Stage.ShareCard -> Unit
                            Stage.Done -> {
                                // 等重复提示处理完再退出分享卡。
                                if (duplicatePrompt == null) {
                                    delay(350)
                                    this@QuickDownloadActivity.finish()
                                }
                            }
                            Stage.Configure -> {
                                if (sheetValue == DownloadDialogViewModel.SheetValue.Expanded) {
                                    showDialog = true
                                } else if (
                                    sheetValue == DownloadDialogViewModel.SheetValue.Hidden &&
                                    duplicatePrompt == null
                                ) {
                                    launch { sheetState.hide() }
                                        .invokeOnCompletion {
                                            showDialog = false
                                            if (selectionState == SelectionState.Idle) {
                                                this@QuickDownloadActivity.finish()
                                            }
                                        }
                                }
                            }
                        }
                    }

                    if (stage == Stage.ShareCard) {
                        val cardSheetState =
                            rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        TideDLModalBottomSheet(
                            sheetState = cardSheetState,
                            onDismissRequest = { finish() },
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.tidedl_share_card_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                )
                                Text(
                                    text = sharedUrlCached,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                                )
                                Button(
                                    onClick = {
                                        viewModel.postAction(
                                            Action.DownloadQuick(
                                                urlList = listOf(sharedUrlCached),
                                                preferences = preferences,
                                            )
                                        )
                                        stage = Stage.Done
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Outlined.FlashOn, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.tidedl_quick_download))
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.postAction(
                                                Action.DownloadWithPreset(
                                                    urlList = listOf(sharedUrlCached),
                                                    preferences = preferences,
                                                )
                                            )
                                            stage = Stage.Done
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            Icons.Outlined.FileDownload, null,
                                            Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.tidedl_preset_download))
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.postAction(
                                                Action.DownloadQuick(
                                                    urlList = listOf(sharedUrlCached),
                                                    preferences = preferences,
                                                    imageOnly = true,
                                                )
                                            )
                                            stage = Stage.Done
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Outlined.Image, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.tidedl_image))
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            stage = Stage.Configure
                                            viewModel.postAction(
                                                Action.ShowSheet(listOf(sharedUrlCached))
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Outlined.Settings, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.tidedl_open_configure))
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    TextButton(
                                        onClick = { finish() },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(stringResource(R.string.cancel))
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                            }
                        }
                    }

                    if (showDialog && stage == Stage.Configure) {
                        DownloadDialog(
                            state = state,
                            sheetState = sheetState,
                            config = Config(),
                            preferences = preferences,
                            onPreferencesUpdate = { preferences = it },
                            onActionPost = { viewModel.postAction(it) },
                        )
                    }

                    if (duplicatePrompt != null) {
                        DuplicatePromptDialog(duplicatePrompt) { viewModel.postAction(it) }
                    }

                    when (selectionState) {
                        is SelectionState.FormatSelection ->
                            FormatPage(
                                state = selectionState,
                                onDismissRequest = {
                                    viewModel.postAction(Action.Reset)
                                    this.finish()
                                },
                            )

                        SelectionState.Idle -> {}
                        is SelectionState.PlaylistSelection -> {
                            PlaylistSelectionPage(
                                state = selectionState,
                                onDismissRequest = {
                                    viewModel.postAction(Action.Reset)
                                    this.finish()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
