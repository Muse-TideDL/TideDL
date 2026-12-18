package com.tidedl.app.ui.page.downloadv2.configure

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ModalBottomSheetValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.filled.SettingsSuggest
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NewLabel
import androidx.compose.material.icons.outlined.SettingsSuggest
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tidedl.core.naming.RenamePolicy
import com.tidedl.core.queue.ClipPolicy
import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.MediaKind
import com.tidedl.core.image.ImageEntryPolicy
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.SiteCatalog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.App
import com.tidedl.app.R
import com.tidedl.app.ui.common.AsyncImageImpl
import com.tidedl.app.ui.common.HapticFeedback.longPressHapticFeedback
import com.tidedl.app.ui.common.motion.materialSharedAxisX
import com.tidedl.app.ui.component.ButtonChip
import com.tidedl.app.ui.component.DrawerSheetSubtitle
import com.tidedl.app.ui.component.OutlinedButtonWithIcon
import com.tidedl.app.ui.component.TideDLModalBottomSheet
import com.tidedl.app.ui.component.TideDLModalBottomSheetM2Variant
import com.tidedl.app.ui.component.SingleChoiceChip
import com.tidedl.app.ui.component.SingleChoiceSegmentedButton
import com.tidedl.app.ui.component.VideoFilterChip
import com.tidedl.app.ui.page.command.TemplatePickerDialog
import com.tidedl.app.ui.page.downloadv2.configure.ActionButton.Download
import com.tidedl.app.ui.page.downloadv2.configure.ActionButton.FetchInfo
import com.tidedl.app.ui.page.downloadv2.configure.ActionButton.StartTask
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.Action
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SelectionState
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SheetState.Configure
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SheetState.Error
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SheetState.InputUrl
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SheetState.Loading
import com.tidedl.app.ui.page.settings.command.CommandTemplateDialog
import com.tidedl.app.ui.page.settings.format.AudioQuickSettingsDialog
import com.tidedl.app.ui.page.settings.format.VideoQuickSettingsDialog
import com.tidedl.app.ui.page.settings.network.CookiesQuickSettingsDialog
import com.tidedl.app.ui.page.settings.network.CookiesViewModel
import com.tidedl.app.ui.theme.TideDLTheme
import com.tidedl.app.util.AUDIO_CONVERSION_FORMAT
import com.tidedl.app.util.AUDIO_CONVERT
import com.tidedl.app.util.AUDIO_FORMAT
import com.tidedl.app.util.AUDIO_QUALITY
import com.tidedl.app.util.COOKIES
import com.tidedl.app.util.CUSTOM_COMMAND
import com.tidedl.app.util.DownloadType
import com.tidedl.app.util.DownloadType.Audio
import com.tidedl.app.util.DownloadType.Command
import com.tidedl.app.util.DownloadType.Image
import com.tidedl.app.util.DownloadType.Playlist
import com.tidedl.app.util.DownloadType.Video
import com.tidedl.app.util.DownloadType.entries
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.FORMAT_SELECTION
import com.tidedl.app.util.PreferenceStrings
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.util.BURN_SUBTITLE
import com.tidedl.app.util.QUICK_DOWNLOAD
import com.tidedl.app.util.PreferenceUtil.getBoolean
import com.tidedl.app.util.PreferenceUtil.updateBoolean
import com.tidedl.app.util.PreferenceUtil.updateInt
import com.tidedl.app.util.SUBTITLE
import com.tidedl.app.util.TEMPLATE_ID
import com.tidedl.app.util.THUMBNAIL
import com.tidedl.app.util.ToastUtil
import com.tidedl.app.util.USE_CUSTOM_AUDIO_PRESET
import com.tidedl.app.util.VIDEO_FORMAT
import com.tidedl.app.util.VIDEO_QUALITY
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

@Composable
private fun DownloadType.label(): String =
    stringResource(
        when (this) {
            Audio -> R.string.audio
            Video -> R.string.video
            Image -> R.string.tidedl_image
            Command -> R.string.commands
            Playlist -> R.string.playlist
        }
    )

val PreferencesMock = DownloadUtil.DownloadPreferences.EMPTY

data class Config(
    val downloadType: DownloadType? = PreferenceUtil.getDownloadType(),
    val typeEntries: List<DownloadType> =
        // 展示顺序：视频 / 音频 / 图片 / 播放列表（/ 命令），图片不再藏着。
        listOf(Video, Audio, Image, Playlist) +
            if (CUSTOM_COMMAND.getBoolean()) listOf(Command) else emptyList(),
    val useFormatSelection: Boolean = FORMAT_SELECTION.getBoolean(),
    val savedLinks: Set<String> = PreferenceUtil.getSavedLinks(),
) {
    companion object {
        fun updatePreferences(newValue: Config, oldValue: Config) {
            with(newValue) {
                if (downloadType != oldValue.downloadType) {
                    downloadType?.let { PreferenceUtil.updateDownloadType(it) }
                }
                if (useFormatSelection != oldValue.useFormatSelection) {
                    FORMAT_SELECTION.updateBoolean(useFormatSelection)
                }
                if (savedLinks != oldValue.savedLinks) {
                    PreferenceUtil.updateSavedLinks(savedLinks)
                }
            }
        }
    }
}


/** 第七轮重复下载提示：已下载/已在队列时先问，不无声重复下。 */
@Composable
fun DuplicatePromptDialog(
    duplicatePrompt: DownloadDialogViewModel.DuplicatePrompt,
    onActionPost: (Action) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onActionPost(Action.DismissDuplicate) },
        title = {
            Text(
                stringResource(
                    if (duplicatePrompt.active) {
                        R.string.tidedl_duplicate_active_title
                    } else {
                        R.string.tidedl_duplicate_title
                    }
                )
            )
        },
        text = {
            Column {
                Text(
                    stringResource(
                        if (duplicatePrompt.active) {
                            R.string.tidedl_duplicate_active_desc
                        } else {
                            R.string.tidedl_duplicate_completed_desc
                        }
                    )
                )
                val label = duplicatePrompt.title?.takeIf { it.isNotBlank() }
                    ?: duplicatePrompt.url
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onActionPost(Action.ConfirmDuplicate) }) {
                Text(
                    stringResource(
                        if (duplicatePrompt.active) {
                            R.string.tidedl_duplicate_keep_existing
                        } else {
                            R.string.tidedl_duplicate_download_anyway
                        }
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = { onActionPost(Action.DismissDuplicate) }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadDialog(
    modifier: Modifier = Modifier,
    config: Config,
    sheetState: SheetState,
    preferences: DownloadUtil.DownloadPreferences,
    onPreferencesUpdate: (DownloadUtil.DownloadPreferences) -> Unit,
    state: DownloadDialogViewModel.SheetState = InputUrl,
    onActionPost: (Action) -> Unit = {},
    duplicatePrompt: DownloadDialogViewModel.DuplicatePrompt? = null,
) {
    var showVideoPresetDialog by remember { mutableStateOf(false) }
    var showAudioPresetDialog by remember { mutableStateOf(false) }

    TideDLModalBottomSheet(
        sheetState = sheetState,
        contentPadding = PaddingValues(),
        onDismissRequest = { onActionPost(Action.HideSheet) },
    ) {
        DownloadDialogContent(
            modifier = modifier,
            state = state,
            config = config,
            preferences = preferences,
            onPreferencesUpdate = onPreferencesUpdate,
            onPresetEdit = { type ->
                when (type) {
                    Audio -> showAudioPresetDialog = true

                    Video -> showVideoPresetDialog = true

                    else -> {}
                }
            },
            onActionPost = onActionPost,
        )
    }

    if (duplicatePrompt != null) {
        DuplicatePromptDialog(duplicatePrompt, onActionPost)
    }

    if (showVideoPresetDialog) {
        var res by remember(preferences) { mutableIntStateOf(preferences.videoResolution) }
        var format by remember(preferences) { mutableIntStateOf(preferences.videoFormat) }

        VideoQuickSettingsDialog(
            videoResolution = res,
            videoFormatPreference = format,
            onResolutionSelect = { res = it },
            onFormatSelect = { format = it },
            onDismissRequest = { showVideoPresetDialog = false },
            onSave = {
                VIDEO_FORMAT.updateInt(format)
                VIDEO_QUALITY.updateInt(res)
                onPreferencesUpdate(DownloadUtil.DownloadPreferences.createFromPreferences())
            },
        )
    }

    if (showAudioPresetDialog) {
        var quality by remember(preferences) { mutableIntStateOf(preferences.audioQuality) }
        var customPreset by
            remember(preferences) { mutableStateOf(preferences.useCustomAudioPreset) }
        var conversionFmt by
            remember(preferences) { mutableIntStateOf(preferences.audioConvertFormat) }
        var convertAudio by remember(preferences) { mutableStateOf(preferences.convertAudio) }
        var preferredFormat by remember(preferences) { mutableIntStateOf(preferences.audioFormat) }

        AudioQuickSettingsDialog(
            modifier = Modifier,
            preferences = preferences,
            audioQuality = quality,
            onQualitySelect = { quality = it },
            useCustomAudioPreset = customPreset,
            onCustomPresetToggle = { customPreset = it },
            convertAudio = convertAudio,
            onConvertToggled = { convertAudio = it },
            conversionFormat = conversionFmt,
            onConversionSelect = { conversionFmt = it },
            preferredFormat = preferredFormat,
            onPreferredSelect = { preferredFormat = it },
            onDismissRequest = { showAudioPresetDialog = false },
            onSave = {
                AUDIO_QUALITY.updateInt(quality)
                USE_CUSTOM_AUDIO_PRESET.updateBoolean(customPreset)
                AUDIO_CONVERSION_FORMAT.updateInt(conversionFmt)
                AUDIO_CONVERT.updateBoolean(convertAudio)
                AUDIO_FORMAT.updateInt(preferredFormat)
                onPreferencesUpdate(DownloadUtil.DownloadPreferences.createFromPreferences())
            },
        )
    }
}

@Composable
private fun ErrorPage(modifier: Modifier = Modifier, state: Error, onActionPost: (Action) -> Unit) {
    val view = LocalView.current
    val clipboardManager = LocalClipboardManager.current
    val url =
        state.action.run {
            when (this) {
                is Action.FetchFormats -> url
                is Action.FetchPlaylist -> url
                else -> {
                    throw IllegalArgumentException()
                }
            }
        }
    // 人话分类提示优先（YouTube 分类 / 登录失效），否则通用下一步；
    // 原始错误折叠在详情里，message 为 null 时不显示字面量 "null"。
    val rawMessage = state.throwable.message?.takeIf { it.isNotBlank() }
    val hintRes = com.tidedl.core.engine.YoutubeFailureClassifier
        .classifyForUrl(url, rawMessage)
        ?.let { com.tidedl.app.tidedl.youtubeFailureHintRes(it) }
        ?: if (rawMessage != null &&
            com.tidedl.core.cookie.CookieHealth.looksLikeLoginFailure(rawMessage)
        ) {
            R.string.tidedl_cookie_relogin_hint
        } else {
            R.string.tidedl_parse_failed_hint
        }
    var showDetails by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = stringResource(R.string.fetch_info_error_msg),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = stringResource(hintRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp).fillMaxWidth(),
        )
        TextButton(onClick = { showDetails = !showDetails }) {
            Text(
                stringResource(
                    if (showDetails) R.string.tidedl_hide_error_details
                    else R.string.tidedl_show_error_details
                )
            )
            Icon(
                imageVector = if (showDetails) Icons.Outlined.ExpandLess
                else Icons.Outlined.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
        if (showDetails) {
            Text(
                text = rawMessage ?: stringResource(R.string.unknown_error),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 12.dp),
                overflow = TextOverflow.Clip,
            )
        }

        Row(
            modifier = Modifier.padding(bottom = 16.dp)
                .navigationBarsPadding()
                .imePadding()
        ) {
            FilledTonalButton(onClick = { onActionPost(state.action) }) {
                Text(stringResource(R.string.tidedl_failed_retry))
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    view.longPressHapticFeedback()
                    clipboardManager.setText(
                        AnnotatedString(
                            App.getVersionReport() + "\nURL: ${url}\n${rawMessage ?: ""}"
                        )
                    )
                    ToastUtil.makeToast(R.string.error_copied)
                }
            ) {
                Text(stringResource(R.string.copy_error_report))
            }
        }
    }
}

@Composable
private fun DownloadDialogContent(
    modifier: Modifier = Modifier,
    state: DownloadDialogViewModel.SheetState,
    config: Config,
    preferences: DownloadUtil.DownloadPreferences,
    onPreferencesUpdate: (DownloadUtil.DownloadPreferences) -> Unit,
    onPresetEdit: (DownloadType?) -> Unit,
    onActionPost: (Action) -> Unit,
) {
    AnimatedContent(
        modifier = modifier,
        targetState = state,
        label = "",
        transitionSpec = {
            materialSharedAxisX(initialOffsetX = { it / 4 }, targetOffsetX = { -it / 4 })
        },
    ) { state ->
        when (state) {
            is Configure -> {
                check(state.urlList.isNotEmpty())
                if (state.urlList.size == 1) {
                    ConfigurePage(
                        url = state.urlList.first(),
                        config = config,
                        preferences = preferences,
                        onPresetEdit = onPresetEdit,
                        onConfigSave = {
                            Config.updatePreferences(newValue = it, oldValue = config)
                        },
                        settingChips = {
                            AdditionalSettings(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                isQuickDownload = false,
                                preference = preferences,
                                selectedType = config.downloadType,
                                onPreferenceUpdate = {
                                    onPreferencesUpdate(
                                        DownloadUtil.DownloadPreferences.createFromPreferences()
                                    )
                                },
                            )
                        },
                        onActionPost = { onActionPost(it) },
                    )
                } else {
                    ConfigurePagePlaylistVariant(
                        initialDownloadType = config.downloadType ?: Video,
                        preferences = preferences,
                        onPreferencesUpdate = onPreferencesUpdate,
                        onPresetEdit = onPresetEdit,
                        onDismissRequest = { onActionPost(Action.HideSheet) },
                    ) {
                        onActionPost(
                            Action.DownloadWithPreset(
                                urlList = state.urlList,
                                preferences = preferences.copy(extractAudio = it == Audio),
                                imageOnly = it == Image,
                            )
                        )
                    }
                }
            }

            is Error -> {
                ErrorPage(state = state, onActionPost = onActionPost)
            }

            is Loading -> {
                // 第六轮：转圈之外明示正在解析，避免「点了没反应」体感。
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 120.dp)) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                    Text(
                        text = stringResource(R.string.fetching_info),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 16.dp),
                    )
                }
            }

            InputUrl -> {
                InputUrlPage(
                    config = config,
                    onConfigUpdate = { Config.updatePreferences(newValue = it, oldValue = config) },
                    onActionPost = onActionPost,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview
@Composable
private fun ErrorPreview() {
    TideDLModalBottomSheet(
        onDismissRequest = {},
        sheetState =
            with(LocalDensity.current) {
                SheetState(
                    initialValue = SheetValue.Expanded,
                    skipPartiallyExpanded = true,
                    velocityThreshold = { 56.dp.toPx() },
                    positionalThreshold = { 125.dp.toPx() },
                )
            },
    ) {
        ErrorPage(
            state =
                Error(
                    action =
                        Action.FetchFormats(
                            url = "",
                            audioOnly = true,
                            preferences = PreferencesMock,
                        ),
                    throwable = Exception("Not good"),
                ),
            onActionPost = {},
        )
    }
}

@Composable
fun FormatPage(
    modifier: Modifier = Modifier,
    state: SelectionState.FormatSelection,
    onDismissRequest: () -> Unit,
    onActionPost: (Action) -> Unit = {},
) {
    val sheetState =
        androidx.compose.material.rememberModalBottomSheetState(
            initialValue = ModalBottomSheetValue.Hidden,
            skipHalfExpanded = true,
        )

    LaunchedEffect(state) { sheetState.show() }
    val scope = rememberCoroutineScope()
    BackHandler { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() } }

    TideDLModalBottomSheetM2Variant(sheetState = sheetState, sheetGesturesEnabled = false) {
        if (state.imageOnly) {
            // 纯图片帖：没有视频格式页，直接展示图片勾选 + 下载按钮，
            // 不再出现空白页或只能看不能下。
            // 与 ConfigurePage 同结构：内容独立滚动，按钮行粘底
            // （navigationBars + ime），图片再多主按钮也不被挤出屏幕。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 16.dp)
                ) {
                    Header(
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                        title = state.info.title.ifBlank {
                            stringResource(R.string.tidedl_image)
                        },
                        icon = Icons.Outlined.Image,
                    )
                    TideDlPreviewNotes(state)
                    TideDlImageSelection(state, onActionPost)
                }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .navigationBarsPadding()
                        .imePadding(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButtonWithIcon(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        onClick = {
                            scope.launch { sheetState.hide() }
                                .invokeOnCompletion { onDismissRequest() }
                        },
                        icon = Icons.Outlined.Cancel,
                        text = stringResource(R.string.cancel),
                    )
                    Button(
                        onClick = { onActionPost(Action.DownloadSelectedImages) },
                        enabled = (state.previewModel?.selectedImageCount ?: 0) > 0,
                    ) {
                        Icon(Icons.Outlined.FileDownload, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                R.string.tidedl_download_images,
                                state.previewModel?.selectedImageCount ?: 0,
                            )
                        )
                    }
                }
            }
        } else {
            FormatPage(
                modifier = modifier,
                videoInfo = state.info,
                onNavigateBack = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() }
                },
                splitPlan = state.splitPlan,
                previewModel = state.previewModel,
            )
            TideDlPreviewNotes(state)
            TideDlImageSelection(state, onActionPost)
        }
    }
}

/**
 * Stage-0 TideDL 预览备注（最小展示）：建议保存路径、图片数量/大小预估、
 * 混合帖拆分说明。文案在 strings.xml（tidedl_*），中英文均已提供。
 * 全部字段为空时不渲染任何内容。
 */
@Composable
private fun TideDlPreviewNotes(state: SelectionState.FormatSelection) {
    val preview = state.previewModel
    val splitPlan = state.splitPlan
    val lines = buildList {
        state.notice?.let { add(it) }
        if (preview != null && preview.totalImageCount > 0) {
            add(stringResource(R.string.tidedl_detected_images, preview.totalImageCount))
        }
        state.suggestedOutputPath?.let { add(stringResource(R.string.tidedl_save_as, it)) }
        if (preview != null && preview.totalImageCount > 0) {
            add(
                stringResource(
                    R.string.tidedl_images_count_size,
                    preview.totalImageCount,
                    preview.estimatedSizeLabel,
                )
            )
            preview.incompleteNote?.let { add(it) }
        }
        if (splitPlan != null && splitPlan.split) {
            val videoCount = splitPlan.subtasks.count { it.type == MediaKind.VIDEO }
            val imageCount = splitPlan.subtasks.count { it.engine == EngineId.NATIVE_IMAGE }
            add(
                stringResource(
                    R.string.tidedl_mixed_post_split,
                    splitPlan.subtasks.size,
                    videoCount,
                    imageCount,
                )
            )
        }
        splitPlan?.warnings?.forEach { add(it) }
    }
    if (lines.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        lines.forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 图片勾选（第五轮升级）：缩略图网格（Coil 现成加载）、勾选态描边+角标、
 * 全选/反选/全不选、已选数量与大小预估。无图片时不渲染。
 * 勾选状态经 Action 回 ViewModel，入队时按已选项下载。
 */
@Composable
private fun TideDlImageSelection(
    state: SelectionState.FormatSelection,
    onActionPost: (Action) -> Unit,
) {
    val preview = state.previewModel ?: return
    if (preview.images.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(
                    R.string.tidedl_images_selected,
                    preview.selectedImageCount,
                    preview.totalImageCount,
                    preview.estimatedSizeLabel,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onActionPost(Action.SelectAllImages) }) {
                Text(stringResource(R.string.select_all))
            }
            TextButton(onClick = { onActionPost(Action.InvertImages) }) {
                Text(stringResource(R.string.tidedl_invert_selection))
            }
            TextButton(onClick = { onActionPost(Action.DeselectAllImages) }) {
                Text(stringResource(R.string.tidedl_select_none))
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 2.dp),
        ) {
            gridItems(preview.images, key = { it.index }) { image ->
                val shape = RoundedCornerShape(16.dp)
                Column(
                    modifier = Modifier
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .then(
                            if (image.selected) {
                                Modifier.border(
                                    2.dp,
                                    MaterialTheme.colorScheme.primary,
                                    shape,
                                )
                            } else {
                                Modifier.border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant,
                                    shape,
                                )
                            }
                        )
                        .toggleable(
                            value = image.selected,
                            role = Role.Checkbox,
                        ) {
                            onActionPost(Action.ToggleImageSelection(image.index))
                        }
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    ) {
                        AsyncImageImpl(
                            // alpha.15 图集：网格用预览图（regular/large），
                            // 原图只在下载时拉；无预览图回退原图地址。
                            model = image.previewUrl ?: image.url,
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                            contentScale = ContentScale.Crop,
                        )
                        if (image.selected) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(24.dp)
                                    .background(
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                        RoundedCornerShape(12.dp),
                                    ),
                            )
                        }
                        Surface(
                            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = image.qualityLabel,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = "${(image.index + 1).toString().padStart(3, '0')} · " +
                            image.resolutionLabel +
                            (image.ext?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (image.selected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
/*@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", uiMode = Configuration.UI_MODE_NIGHT_NO)*/
@Composable
private fun ConfigurePagePreview() {
    TideDLTheme() {
        TideDLModalBottomSheet(
            sheetState =
                with(LocalDensity.current) {
                    SheetState(
                        initialValue = SheetValue.Expanded,
                        skipPartiallyExpanded = true,
                        velocityThreshold = { 56.dp.toPx() },
                        positionalThreshold = { 125.dp.toPx() },
                    )
                },
            onDismissRequest = {},
            contentPadding = PaddingValues(),
        ) {
            ConfigurePage(
                config =
                    Config(
                        downloadType = Audio,
                        useFormatSelection = true,
                        typeEntries = entries - Command,
                    ),
                preferences = PreferencesMock,
                onConfigSave = {},
                settingChips = {},
            ) {}
        }
    }
}

/**
 * 自动识别提示（第五轮）：粘贴链接后明确告诉用户这是图片/图集/混合帖，
 * 图片入口不用猜。普通视频不显示，避免打扰。
 */
@Composable
fun TideDlDetectionBanner(url: String, modifier: Modifier = Modifier) {
    if (url.isBlank()) return
    val hintResult = remember(url) {
        runCatching { ImageEntryPolicy.hintFor(LinkRouter.route(url)) }.getOrNull()
    } ?: return
    val text = when (hintResult.hint) {
        ImageEntryPolicy.Hint.DIRECT_IMAGE ->
            stringResource(R.string.tidedl_detected_direct_image)
        ImageEntryPolicy.Hint.GALLERY -> stringResource(R.string.tidedl_detected_gallery)
        ImageEntryPolicy.Hint.MIXED_POST -> stringResource(R.string.tidedl_detected_mixed)
        ImageEntryPolicy.Hint.DEFERRED -> stringResource(
            // alpha.15：Pixiv/Danbooru 单作品已支持，延期只剩批量页，
            // 文案如实区分；整站延期站点仍用 M2 文案。
            if (hintResult.deferredNotice?.siteId in setOf("pixiv", "danbooru")) {
                R.string.tidedl_gallery_batch_deferred
            } else {
                R.string.tidedl_detected_deferred
            },
            hintResult.deferredNotice?.siteDisplayName ?: "",
        )
        ImageEntryPolicy.Hint.NONE -> return
    }
    Surface(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ConfigurePage(
    modifier: Modifier = Modifier,
    url: String = "",
    config: Config,
    preferences: DownloadUtil.DownloadPreferences,
    settingChips: @Composable () -> Unit,
    onPresetEdit: (DownloadType?) -> Unit = {},
    onConfigSave: (Config) -> Unit,
    onActionPost: (Action) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // 自动识别为主：直链图片/图集默认切到「图片」类型，用户可再改；
    // 混合帖保持视频（预设会视频+图片一起下）。
    val detectedHint = remember(url) {
        if (url.isBlank()) null
        else runCatching { ImageEntryPolicy.hintFor(LinkRouter.route(url)).hint }.getOrNull()
    }
    var selectedType by remember(config, url) {
        mutableStateOf(
            if ((detectedHint == ImageEntryPolicy.Hint.DIRECT_IMAGE ||
                    detectedHint == ImageEntryPolicy.Hint.GALLERY) &&
                config.downloadType != Command
            ) {
                Image
            } else {
                config.downloadType
            }
        )
    }
    var useFormatSelection by remember(config) { mutableStateOf(config.useFormatSelection) }
    // 第七轮快速下载：设置里开了默认快速时预选；每次可单次切换。
    var quickSelected by remember(config, url) {
        mutableStateOf(QUICK_DOWNLOAD.getBoolean() && !config.useFormatSelection)
    }
    val canProceed = selectedType in config.typeEntries

    // 第九轮下载前改名（可选）：配置页尚不知原标题，留空用原标题；
    // 填了只影响该任务（preferences.newTitle），不改全局模板。
    // 快速下载不强制改名，填了则同样生效。
    var renameStem by remember(config, url) { mutableStateOf("") }
    // 第十轮定时/裁剪（可选，默认立即/不裁剪，主流程不多一步）：
    // scheduleChoice: 0 立即 / 1 15分钟 / 2 1小时 / 3 今晚23:00 / 4 明天08:00。
    var scheduleChoice by remember(config, url) { mutableStateOf(0) }
    var clipInput by remember(config, url) { mutableStateOf("") }
    var clipPrecise by remember(config, url) { mutableStateOf(false) }
    // 第十一轮字幕烧录（默认关；字幕设置里可改默认预选）：仅视频类型，
    // 开启后下载所选语言字幕并重编码烧进画面，界面明示代价。
    var burnSubtitle by remember(config, url) {
        mutableStateOf(BURN_SUBTITLE.getBoolean())
    }
    val clipSections = remember(clipInput) { ClipPolicy.parseSections(clipInput) }
    val clipValid = clipSections != null
    var showTemplateSelectionDialog by remember { mutableStateOf(false) }
    var showTemplateCreatorDialog by remember { mutableStateOf(false) }
    var showTemplateEditorDialog by remember { mutableStateOf(false) }
    val template by
        remember(showTemplateCreatorDialog, showTemplateSelectionDialog, showTemplateEditorDialog) {
            mutableStateOf(PreferenceUtil.getTemplate())
        }

    LaunchedEffect(selectedType) {
        if (selectedType == Playlist) {
            useFormatSelection = false
        }
    }

    // 真机 bug 修复：内容变长（改名/定时/裁剪等）后下载按钮被挤出
    // 底部弹窗可视区。中间内容独立滚动，ActionButtons 粘性固定底部
    // 安全区（navigationBars + ime），键盘弹起也不被遮挡。
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
        ) {
        Column(modifier = modifier.padding(horizontal = 20.dp)) {
            Header(
                modifier = Modifier.align(Alignment.CenterHorizontally),
                title = stringResource(R.string.settings_before_download),
                icon = Icons.Outlined.DoneAll,
            )
            TideDlDetectionBanner(url = url)
            DrawerSheetSubtitle(text = stringResource(id = R.string.download_type))
            DownloadTypeSelectionGroup(
                typeEntries = config.typeEntries,
                selectedType = selectedType,
                onSelect = { selectedType = it },
            )
            if (selectedType != Command && selectedType != Playlist) {
                val renameEval = RenamePolicy.evaluate(renameStem)
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    value = renameStem,
                    onValueChange = { renameStem = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.tidedl_rename_stem)) },
                    supportingText = {
                        Column {
                            Text(stringResource(R.string.tidedl_rename_stem_hint))
                            if (renameStem.isNotBlank()) {
                                Text(
                                    stringResource(
                                        R.string.tidedl_rename_bytes,
                                        renameEval.cleanedBytes,
                                        RenamePolicy.STEM_BUDGET_BYTES,
                                    )
                                )
                                if (renameEval.truncated) {
                                    Text(
                                        stringResource(
                                            R.string.tidedl_rename_truncated,
                                            renameEval.effective,
                                        )
                                    )
                                }
                                if (renameEval.sanitized) {
                                    Text(stringResource(R.string.tidedl_rename_sanitized))
                                }
                            }
                            Text(stringResource(R.string.tidedl_rename_image_note))
                        }
                    },
                )
            }
            if (selectedType != Command && selectedType != Playlist) {
                DrawerSheetSubtitle(text = stringResource(R.string.tidedl_schedule))
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    listOf(
                        R.string.tidedl_schedule_now,
                        R.string.tidedl_schedule_15m,
                        R.string.tidedl_schedule_1h,
                        R.string.tidedl_schedule_tonight,
                        R.string.tidedl_schedule_tomorrow,
                    ).forEachIndexed { index, labelRes ->
                        VideoFilterChip(
                            selected = scheduleChoice == index,
                            onClick = { scheduleChoice = index },
                            label = stringResource(labelRes),
                        )
                    }
                }
                if (scheduleChoice != 0) {
                    Text(
                        text = stringResource(R.string.tidedl_schedule_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (selectedType == Video || selectedType == Audio) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        value = clipInput,
                        onValueChange = { clipInput = it },
                        singleLine = true,
                        isError = !clipValid,
                        label = { Text(stringResource(R.string.tidedl_clip)) },
                        supportingText = {
                            Text(
                                stringResource(
                                    if (clipValid) R.string.tidedl_clip_hint
                                    else R.string.tidedl_clip_invalid
                                )
                            )
                        },
                    )
                    if (clipInput.isNotBlank() && clipValid) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .toggleable(value = clipPrecise) { clipPrecise = it },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.tidedl_clip_precise),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = stringResource(R.string.tidedl_clip_precise_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Checkbox(
                                checked = clipPrecise,
                                onCheckedChange = { clipPrecise = it },
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
                if (selectedType == Video) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .toggleable(value = burnSubtitle) { burnSubtitle = it }
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.tidedl_burn_subtitle),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(R.string.tidedl_burn_subtitle_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Checkbox(
                            checked = burnSubtitle,
                            onCheckedChange = { burnSubtitle = it },
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
            }
            Column(modifier = Modifier.animateContentSize()) {
                if (selectedType != Command) {
                    DrawerSheetSubtitle(
                        text = stringResource(id = R.string.format_selection),
                        modifier = Modifier,
                    )
                    if (selectedType != Playlist) {
                        SingleChoiceItem(
                            modifier = Modifier,
                            title = stringResource(R.string.tidedl_quick_download),
                            desc = stringResource(R.string.tidedl_quick_download_desc),
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.FlashOn,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            selected = quickSelected,
                            onClick = {
                                quickSelected = true
                                useFormatSelection = false
                            },
                        )
                    }
                    Preset(
                        modifier = Modifier,
                        preference = preferences,
                        selected = !useFormatSelection && !quickSelected,
                        downloadType = selectedType,
                        onClick = {
                            useFormatSelection = false
                            quickSelected = false
                        },
                        showEditIcon = !useFormatSelection && !quickSelected && selectedType != Playlist && selectedType != Image,
                        onEdit = { onPresetEdit(selectedType) },
                    )
                    Custom(
                        selected = useFormatSelection,
                        enabled = selectedType != Playlist,
                        downloadType = selectedType,
                        onClick = {
                            useFormatSelection = true
                            quickSelected = false
                        },
                    )
                } else {
                    if (showTemplateSelectionDialog) {
                        TemplatePickerDialog { showTemplateSelectionDialog = false }
                    }
                    if (showTemplateCreatorDialog) {
                        CommandTemplateDialog(
                            onDismissRequest = { showTemplateCreatorDialog = false },
                            confirmationCallback = { scope.launch { TEMPLATE_ID.updateInt(it) } },
                        )
                    }
                    if (showTemplateEditorDialog) {
                        CommandTemplateDialog(
                            commandTemplate = template,
                            onDismissRequest = { showTemplateEditorDialog = false },
                        )
                    }
                    DrawerSheetSubtitle(
                        text = stringResource(id = R.string.template_selection),
                        modifier = Modifier,
                    )
                    LazyRow(modifier = Modifier) {
                        item {
                            ButtonChip(
                                icon = Icons.Outlined.Code,
                                label = template.name,
                                onClick = { showTemplateSelectionDialog = true },
                            )
                        }
                        item {
                            ButtonChip(
                                icon = Icons.Outlined.NewLabel,
                                label = stringResource(id = R.string.new_template),
                                onClick = { showTemplateCreatorDialog = true },
                            )
                        }
                        item {
                            ButtonChip(
                                icon = Icons.Outlined.Edit,
                                label = stringResource(id = R.string.edit_template, template.name),
                                onClick = { showTemplateEditorDialog = true },
                            )
                        }
                    }
                }
            }
        }
        var expanded by remember { mutableStateOf(false) }
        ExpandableTitle(expanded = expanded, onClick = { expanded = true }) { settingChips() }
        }

        ActionButtons(
            modifier = Modifier.padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .imePadding(),
            canProceed = canProceed && clipValid,
            selectedType = selectedType,
            useFormatSelection = useFormatSelection,
            onCancel = { onActionPost(Action.HideSheet) },
            onDownload = {
                onConfigSave(
                    config.copy(
                        useFormatSelection = useFormatSelection,
                        downloadType = selectedType,
                    )
                )
                val renameEffective = RenamePolicy.evaluate(renameStem).effective
                if (quickSelected && selectedType != Playlist) {
                    onActionPost(
                        Action.DownloadQuick(
                            urlList = listOf(url),
                            preferences = preferences.copy(
                                extractAudio = selectedType == Audio,
                                newTitle = renameEffective,
                                scheduledAtMillis = scheduleChoiceToMillis(scheduleChoice),
                                videoClips = (clipSections ?: emptyList()).map {
                                    com.tidedl.app.util.VideoClip(it.startSec, it.endSec)
                                },
                                clipPrecise = clipPrecise,
                                burnSubtitle = burnSubtitle && selectedType == Video,
                            ),
                            imageOnly = selectedType == Image,
                        )
                    )
                } else {
                    onActionPost(
                        Action.DownloadWithPreset(
                            urlList = listOf(url),
                            preferences = preferences.copy(
                                extractAudio = selectedType == Audio,
                                newTitle = renameEffective,
                                scheduledAtMillis = scheduleChoiceToMillis(scheduleChoice),
                                videoClips = (clipSections ?: emptyList()).map {
                                    com.tidedl.app.util.VideoClip(it.startSec, it.endSec)
                                },
                                clipPrecise = clipPrecise,
                                burnSubtitle = burnSubtitle && selectedType == Video,
                            ),
                            imageOnly = selectedType == Image,
                        )
                    )
                }
            },
            onFetchInfo = {
                onConfigSave(
                    config.copy(
                        useFormatSelection = useFormatSelection,
                        downloadType = selectedType,
                    )
                )
                if (selectedType == Playlist) {
                    onActionPost(Action.FetchPlaylist(url = url, preferences = preferences))
                } else {
                    onActionPost(
                        Action.FetchFormats(
                            url = url,
                            audioOnly = selectedType == Audio,
                            preferences = preferences,
                        )
                    )
                }
            },
            onTaskStart = {
                onConfigSave(
                    config.copy(
                        useFormatSelection = useFormatSelection,
                        downloadType = selectedType,
                    )
                )
                onActionPost(
                    Action.RunCommand(url = url, template = template, preferences = preferences)
                )
            },
        )
    }
}

@Composable
fun ConfigurePagePlaylistVariant(
    modifier: Modifier = Modifier,
    initialDownloadType: DownloadType,
    preferences: DownloadUtil.DownloadPreferences,
    onPreferencesUpdate: (DownloadUtil.DownloadPreferences) -> Unit,
    onPresetEdit: (DownloadType?) -> Unit = {},
    onDismissRequest: () -> Unit,
    onDownload: (DownloadType) -> Unit,
) {

    var selectedType by remember(initialDownloadType) {
        mutableStateOf(
            if (initialDownloadType in listOf(Video, Audio, Image)) initialDownloadType else Video
        )
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
        ) {
        Column(modifier = modifier.padding(horizontal = 20.dp)) {
            Header(
                modifier = Modifier.align(Alignment.CenterHorizontally),
                title = stringResource(R.string.settings_before_download),
                icon = Icons.Outlined.DoneAll,
            )
            DrawerSheetSubtitle(text = stringResource(id = R.string.download_type))
            DownloadTypeSelectionGroup(
                typeEntries = listOf(Video, Audio, Image),
                selectedType = selectedType,
                onSelect = { selectedType = it },
            )
            DrawerSheetSubtitle(
                text = stringResource(id = R.string.format_selection),
                modifier = Modifier,
            )
            Preset(
                modifier = Modifier,
                preference = preferences,
                selected = true,
                downloadType = selectedType,
                onClick = { onPresetEdit(selectedType) },
                showEditIcon = true,
                onEdit = { onPresetEdit(selectedType) },
            )
        }
        var expanded by remember { mutableStateOf(false) }
        ExpandableTitle(expanded = expanded, onClick = { expanded = true }) {
            AdditionalSettings(
                modifier = Modifier.padding(horizontal = 16.dp),
                isQuickDownload = false,
                preference = preferences,
                selectedType = Audio,
                onPreferenceUpdate = {
                    onPreferencesUpdate(DownloadUtil.DownloadPreferences.createFromPreferences())
                },
            )
        }

        }
        ActionButtons(
            modifier = Modifier.padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .imePadding(),
            canProceed = true,
            selectedType = selectedType,
            useFormatSelection = false,
            onCancel = onDismissRequest,
            onDownload = {
                onDownload(selectedType)
                onDismissRequest()
            },
            onFetchInfo = { throw IllegalStateException() },
            onTaskStart = { throw IllegalStateException() },
        )
    }
}

@Composable
private fun AdditionalSettings(
    modifier: Modifier = Modifier,
    isQuickDownload: Boolean,
    selectedType: DownloadType?,
    preference: DownloadUtil.DownloadPreferences,
    onNavigateToCookieGeneratorPage: (String) -> Unit = {},
    onPreferenceUpdate: () -> Unit,
) {
    // Stage-0：Cookie 选择器走 vault 档案（CookiesViewModel），不再读 Room 明文表。
    val cookiesViewModel: CookiesViewModel = koinViewModel()
    val cookiesProfiles by cookiesViewModel.cookiesFlow.collectAsStateWithLifecycle()
    var showCookiesDialog by rememberSaveable { mutableStateOf(false) }

    with(preference) {
        Row(modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            if (cookiesProfiles.isNotEmpty()) {
                VideoFilterChip(
                    selected = preference.cookies,
                    onClick = {
                        if (isQuickDownload) {
                            COOKIES.updateBoolean(!cookies)
                            onPreferenceUpdate()
                        } else {
                            showCookiesDialog = true
                        }
                    },
                    label = stringResource(id = R.string.cookies),
                )
            }

            VideoFilterChip(
                selected = downloadSubtitle,
                enabled = selectedType != Command,
                onClick = {
                    SUBTITLE.updateBoolean(!downloadSubtitle)
                    onPreferenceUpdate()
                },
                label = stringResource(id = R.string.download_subtitles),
            )
            VideoFilterChip(
                selected = createThumbnail,
                enabled = selectedType != Command,
                onClick = {
                    THUMBNAIL.updateBoolean(!createThumbnail)
                    onPreferenceUpdate()
                },
                label = stringResource(R.string.create_thumbnail),
            )
        }

        if (showCookiesDialog && cookiesProfiles.isNotEmpty()) {
            CookiesQuickSettingsDialog(
                onDismissRequest = { showCookiesDialog = false },
                onConfirm = {},
                cookieProfiles = cookiesProfiles,
                onCookieProfileClicked = {
                    onNavigateToCookieGeneratorPage(SiteCatalog.loginUrlForSiteKey(it.siteKey))
                },
                isCookiesEnabled = cookies,
                onCookiesToggled = {
                    COOKIES.updateBoolean(!cookies)
                    onPreferenceUpdate()
                },
            )
        }
    }
}

@Composable
fun ExpandableTitle(
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    onClick: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column {
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(thickness = Dp.Hairline, modifier = Modifier.padding(horizontal = 20.dp))
        Column(
            modifier =
                modifier
                    .clickable(
                        onClick = onClick,
                        onClickLabel = stringResource(R.string.show_more_actions),
                        enabled = !expanded,
                    )
                    .padding(top = 12.dp, bottom = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.width(24.dp))
                Text(
                    text = stringResource(R.string.additional_settings),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.weight(1f))
                if (!expanded) {
                    Icon(
                        imageVector = Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(32.dp))
                }
            }
            AnimatedVisibility(expanded) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    content()
                }
            }
        }
    }
}

@Composable
private fun SingleChoiceItem(
    modifier: Modifier = Modifier,
    title: String,
    desc: String,
    selected: Boolean,
    icon: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClick: () -> Unit = {},
) {
    val corner by
        animateDpAsState(
            if (selected) 28.dp else 16.dp,
            animationSpec =
                spring(
                    stiffness = Spring.StiffnessMedium,
                    visibilityThreshold = Dp.VisibilityThreshold,
                ),
            label = "",
        )
    val color by
        animateColorAsState(
            if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
            label = "",
        )

    Surface(
        selected = selected,
        onClick = onClick,
        color = color,
        shape = RoundedCornerShape(corner),
        modifier = modifier.padding(vertical = 4.dp).run { if (!enabled) alpha(0.32f) else this },
        enabled = enabled,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    icon?.invoke()
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(text = title, style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 32.dp),
                )
            }
            action?.invoke()
        }
    }
}

@Composable
internal fun Header(modifier: Modifier = Modifier, icon: ImageVector, title: String) {
    Column(modifier = modifier) {
        Icon(
            modifier = Modifier.align(Alignment.CenterHorizontally),
            imageVector = icon,
            contentDescription = null,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            modifier =
                Modifier.align(Alignment.CenterHorizontally).padding(top = 16.dp, bottom = 8.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DownloadTypeSelectionGroup(
    modifier: Modifier = Modifier,
    typeEntries: List<DownloadType>,
    selectedType: DownloadType?,
    onSelect: (DownloadType) -> Unit,
) {
    val typeCount = typeEntries.size
    if (typeCount > 4) {
        LazyRow(modifier = modifier) {
            items(typeEntries) { type ->
                SingleChoiceChip(
                    selected = selectedType == type,
                    label = type.label(),
                    onClick = { onSelect(type) },
                )
            }
        }
    } else {
        SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
            typeEntries.forEachIndexed { index, type ->
                SingleChoiceSegmentedButton(
                    selected = selectedType == type,
                    onClick = { onSelect(type) },
                    shape = SegmentedButtonDefaults.itemShape(index, typeCount),
                ) {
                    Text(text = type.label())
                }
            }
        }
    }
}

@Composable
private fun Preset(
    modifier: Modifier = Modifier,
    preference: DownloadUtil.DownloadPreferences,
    downloadType: DownloadType?,
    selected: Boolean,
    showEditIcon: Boolean,
    onEdit: () -> Unit,
    onClick: () -> Unit,
) {
    val description =
        when (downloadType) {
            Audio -> {
                PreferenceStrings.getAudioPresetText(preference)
            }

            Video -> {
                PreferenceStrings.getVideoPresetText(preference)
            }

            Playlist -> stringResource(R.string.preset_format_selection_desc)
            Image -> stringResource(R.string.tidedl_image_preset_desc)
            else -> ""
        }

    SingleChoiceItem(
        modifier = modifier,
        title = stringResource(R.string.preset),
        desc = description,
        icon = {
            Crossfade(selected, animationSpec = spring(stiffness = Spring.StiffnessMedium)) {
                if (it) {
                    Icon(
                        imageVector = Icons.Filled.SettingsSuggest,
                        null,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.SettingsSuggest,
                        null,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        selected = selected,
        action = {
            Crossfade(showEditIcon, animationSpec = spring(stiffness = Spring.StiffnessMedium)) {
                if (it) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = stringResource(R.string.edit),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        onClick = {
            if (showEditIcon) {
                onEdit()
            } else {
                onClick()
            }
        },
    )
}

@Composable
private fun Custom(
    modifier: Modifier = Modifier,
    selected: Boolean,
    enabled: Boolean = true,
    downloadType: DownloadType? = null,
    onClick: () -> Unit,
) {
    SingleChoiceItem(
        modifier = modifier,
        title = stringResource(R.string.custom),
        desc = if (downloadType == Image) {
            stringResource(R.string.tidedl_image_custom_desc)
        } else {
            stringResource(R.string.custom_format_selection_desc)
        },
        icon = {
            Crossfade(selected, animationSpec = spring(stiffness = Spring.StiffnessMedium)) {
                if (it) {
                    Icon(
                        imageVector = Icons.Filled.VideoFile,
                        null,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.VideoFile,
                        null,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        selected = selected,
        enabled = enabled,
        onClick = onClick,
    )
}

private enum class ActionButton {
    FetchInfo,
    Download,
    StartTask,
}

@Composable
private fun ActionButton.Icon() {
    Icon(
        imageVector =
            when (this) {
                FetchInfo -> Icons.AutoMirrored.Filled.ArrowForward
                Download -> Icons.Outlined.FileDownload
                StartTask -> Icons.Filled.DownloadDone
            },
        contentDescription = null,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
private fun ActionButton.Label() {
    Text(
        stringResource(
            when (this) {
                FetchInfo -> R.string.proceed
                Download -> R.string.download
                StartTask -> R.string.start
            }
        ),
        modifier = Modifier.padding(start = 8.dp),
    )
}

@Composable
private fun ActionButtons(
    modifier: Modifier = Modifier,
    canProceed: Boolean,
    selectedType: DownloadType?,
    useFormatSelection: Boolean,
    onCancel: () -> Unit,
    onFetchInfo: () -> Unit,
    onDownload: () -> Unit,
    onTaskStart: () -> Unit,
) {
    val action =
        if (selectedType == Command) {
            StartTask
        } else if (selectedType == Playlist || useFormatSelection) {
            FetchInfo
        } else {
            Download
        }

    val state = rememberLazyListState()
    LazyRow(
        modifier = modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.End,
        state = state,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            OutlinedButtonWithIcon(
                modifier = Modifier.padding(horizontal = 12.dp),
                onClick = onCancel,
                icon = Icons.Outlined.Cancel,
                text = stringResource(R.string.cancel),
            )
        }
        item {
            Button(
                modifier = Modifier,
                onClick = {
                    when (action) {
                        FetchInfo -> onFetchInfo()
                        Download -> onDownload()
                        StartTask -> onTaskStart()
                    }
                },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                enabled = canProceed,
            ) {
                AnimatedContent(
                    targetState = action,
                    label = "",
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(220, delayMillis = 90))).togetherWith(
                            fadeOut(animationSpec = tween(90))
                        )
                    },
                ) { action ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        action.Icon()
                        action.Label()
                    }
                }
            }
        }
    }
}


/**
 * 第十轮定时选项 → 绝对时刻（本地时区）。今晚 23:00 已过则顺延明晚；
 * 明天 08:00 恒为次日。0 = 立即（返回 0）。
 */
private fun scheduleChoiceToMillis(choice: Int): Long {
    val now = System.currentTimeMillis()
    return when (choice) {
        1 -> now + 15 * 60_000L
        2 -> now + 60 * 60_000L
        3 -> {
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 23)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
                if (timeInMillis <= now) add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            cal.timeInMillis
        }
        4 -> {
            val cal = java.util.Calendar.getInstance().apply {
                add(java.util.Calendar.DAY_OF_YEAR, 1)
                set(java.util.Calendar.HOUR_OF_DAY, 8)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            cal.timeInMillis
        }
        else -> 0L
    }
}
