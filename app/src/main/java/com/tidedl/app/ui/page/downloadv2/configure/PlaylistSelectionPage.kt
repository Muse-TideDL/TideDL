package com.tidedl.app.ui.page.downloadv2.configure

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.ModalBottomSheetValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidedl.app.R
import com.tidedl.app.download.DownloaderV2
import com.tidedl.app.download.TaskFactory
import com.tidedl.app.ui.common.HapticFeedback.slightHapticFeedback
import com.tidedl.app.ui.component.PlaylistItem
import com.tidedl.app.ui.component.TideDLModalBottomSheet
import com.tidedl.app.ui.component.TideDLModalBottomSheetM2Variant
import com.tidedl.app.ui.page.download.PlaylistSelectionDialog
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.SelectionState
import com.tidedl.app.ui.page.settings.format.AudioQuickSettingsDialog
import com.tidedl.app.ui.page.settings.format.VideoQuickSettingsDialog
import com.tidedl.app.util.AUDIO_CONVERSION_FORMAT
import com.tidedl.app.util.AUDIO_CONVERT
import com.tidedl.app.util.AUDIO_FORMAT
import com.tidedl.app.util.AUDIO_QUALITY
import com.tidedl.app.util.DownloadType.Audio
import com.tidedl.app.util.DownloadType.Video
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.PlaylistResult
import com.tidedl.app.tidedl.TideDlSchedulerAdapter
import com.tidedl.app.util.PreferenceUtil.updateBoolean
import com.tidedl.app.util.PreferenceUtil.updateInt
import com.tidedl.app.util.USE_CUSTOM_AUDIO_PRESET
import com.tidedl.app.util.VIDEO_FORMAT
import com.tidedl.app.util.VIDEO_QUALITY
import com.tidedl.app.util.makeToast
import com.tidedl.core.playlist.PlaylistBatchPolicy
import com.tidedl.core.playlist.PlaylistBatchPolicy.BatchOptions
import com.tidedl.core.playlist.PlaylistBatchPolicy.EntryInfo
import com.tidedl.core.playlist.PlaylistBatchPolicy.SortField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSelectionPage(
    state: SelectionState.PlaylistSelection,
    downloader: DownloaderV2 = koinInject(),
    schedulerAdapter: TideDlSchedulerAdapter? = koinInject(),
    onDismissRequest: () -> Unit = {},
) {
    var preferences by remember {
        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
    }
    var showVideoPresetDialog by remember { mutableStateOf(false) }
    var showAudioPresetDialog by remember { mutableStateOf(false) }

    var taskList by remember { mutableStateOf(emptyList<TaskFactory.TaskWithState>()) }
    // 第九轮批量选项（只影响本次入队选中项，不写全局偏好）。
    var batchOptions by remember { mutableStateOf(BatchOptions()) }

    val sheetState =
        androidx.compose.material.rememberModalBottomSheetState(
            initialValue = ModalBottomSheetValue.Hidden,
            skipHalfExpanded = true,
        )

    LaunchedEffect(state) { sheetState.show() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val onBack: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() }
    }

    BackHandler(onBack = onBack)

    var showConfigurationSheet by remember { mutableStateOf(false) }

    val configureSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    TideDLModalBottomSheetM2Variant(sheetState = sheetState, sheetGesturesEnabled = false) {
        PlaylistSelectionPageImpl(result = state.result, onDismissRequest = onBack) { list, batch ->
            taskList = list
            batchOptions = batch
            showConfigurationSheet = true
        }
    }

    val onDismissConfigurationSheet: () -> Unit = {
        scope
            .launch { configureSheetState.hide() }
            .invokeOnCompletion { showConfigurationSheet = false }
    }

    if (showConfigurationSheet) {

        TideDLModalBottomSheet(
            sheetState = configureSheetState,
            contentPadding = PaddingValues(),
            onDismissRequest = onDismissConfigurationSheet,
        ) {
            ConfigurePagePlaylistVariant(
                modifier = Modifier,
                initialDownloadType = if (batchOptions.extractAudio == true) Audio else Video,
                preferences = preferences,
                onPreferencesUpdate = { preferences = it },
                onPresetEdit = { type ->
                    when (type) {
                        Audio -> showAudioPresetDialog = true

                        Video -> showVideoPresetDialog = true

                        else -> {}
                    }
                },
                onDismissRequest = onDismissConfigurationSheet,
                onDownload = {
                    // 第九轮批量应用：类型/高度/码率/子目录/序号只写
                    // 每任务偏好副本与任务字段，不写全局设置。
                    val batchTemplate = PlaylistBatchPolicy.outputTemplateFor(
                        preferences.outputTemplate,
                        batchOptions.copy(playlistSubdir = false),
                    )
                    val preferences = preferences.copy(
                        extractAudio = it == Audio,
                        videoResolution = batchOptions.videoResolutionCode
                            ?: preferences.videoResolution,
                        audioQuality = batchOptions.audioQualityCode
                            ?: preferences.audioQuality,
                        useCustomAudioPreset = if (batchOptions.audioQualityCode != null) {
                            true
                        } else {
                            preferences.useCustomAudioPreset
                        },
                        subdirectoryPlaylistTitle = batchOptions.playlistSubdir ||
                            preferences.subdirectoryPlaylistTitle,
                        outputTemplate = batchTemplate,
                    )
                    val updatedList =
                        taskList.map { it.copy(task = it.task.copy(preferences = preferences)) }
                    // 阶段 1：经调度器入队（Room 为事实来源，播放列表索引进 Room
                    // 以便恢复）；失败时回落 V2 直连。
                    val adapter = schedulerAdapter
                    if (adapter != null) {
                        // 2026-12-10 修复：必须在 IO 上调（适配器内部也会切
                        // IO，这里显式写明）。之前用 rememberCoroutineScope
                        // （= Main）直接调 enqueuePair，同步 Room DAO 在主
                        // 线程抛 IllegalStateException，异常不是
                        // Result.failure，.onFailure 回落跑不到、下载无声无息
                        // 不开始。
                        scope.launch(Dispatchers.IO) {
                            for (withState in updatedList) {
                                val sealTask = withState.task
                                val playlistIndex =
                                    (sealTask.type as? com.tidedl.app.download.Task.TypeInfo.Playlist)?.index
                                val task = com.tidedl.core.queue.DownloadTask(
                                    id = com.tidedl.core.queue.DownloadTask.generateId(),
                                    sourceUrl = sealTask.url,
                                    normalizedUrl = sealTask.url,
                                    engine = com.tidedl.core.engine.EngineId.YTDLP,
                                    type = com.tidedl.core.router.MediaKind.PLAYLIST,
                                    groupId = sealTask.url,
                                    playlistIndex = playlistIndex,
                                    selectedFormatId = sealTask.preferences.formatIdString.ifBlank { null },
                                    title = withState.state.viewState.title.ifBlank { null },
                                    hasInfo = withState.state.videoInfo != null,
                                    outputTemplateOverride = batchTemplate.takeIf {
                                        batchOptions.indexPrefix
                                    },
                                    videoResolutionCode = batchOptions.videoResolutionCode,
                                    audioQualityCode = batchOptions.audioQualityCode,
                                    extractAudioOverride = sealTask.preferences.extractAudio,
                                    playlistSubdirOverride = batchOptions.playlistSubdir
                                        .takeIf { it },
                                )
                                var enqueued = false
                                adapter.enqueuePair(task, withState).onSuccess {
                                    enqueued = true
                                }.onFailure { e ->
                                    android.util.Log.w(
                                        "PlaylistSelectionPage",
                                        "调度器入队失败，回落 V2 直连：${sealTask.url}",
                                        e,
                                    )
                                    runCatching { downloader.enqueue(withState) }
                                        .onSuccess { enqueued = true }
                                        .onFailure { err ->
                                            android.util.Log.e(
                                                "PlaylistSelectionPage",
                                                "V2 直连入队也失败：${sealTask.url}",
                                                err,
                                            )
                                        }
                                }
                                if (!enqueued) {
                                    withContext(Dispatchers.Main) {
                                        context.makeToast(R.string.tidedl_enqueue_failed)
                                    }
                                }
                            }
                        }
                    } else {
                        updatedList.forEach(downloader::enqueue)
                    }
                    onDismissConfigurationSheet()
                    onBack()
                },
            )
        }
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
                preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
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
                preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSelectionPageImpl(
    result: PlaylistResult,
    onDismissRequest: () -> Unit = {},
    onConfirmSelection: (List<TaskFactory.TaskWithState>, BatchOptions) -> Unit,
) {
    val view = LocalView.current

    val selectedItems =
        rememberSaveable(
            saver =
                listSaver<MutableList<Int>, Int>(
                    save = {
                        if (it.isNotEmpty()) {
                            it.toList()
                        } else {
                            emptyList()
                        }
                    },
                    restore = { it.toMutableStateList() },
                )
        ) {
            mutableStateListOf()
        }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var showDialog by remember { mutableStateOf(false) }
    val playlistCount = result.entries?.size ?: 0
    // 第九轮排序与批量选项：排序只改展示顺序，选中仍按原始序号；
    // 日期排序仅当 entries 实际带日期时展示。
    var sortField by remember { mutableStateOf(SortField.ORIGINAL) }
    var sortAscending by remember { mutableStateOf(true) }
    var batchOptions by remember { mutableStateOf(BatchOptions()) }
    val entryInfos = remember(result) {
        (result.entries ?: emptyList()).mapIndexed { i, entry ->
            EntryInfo(
                index = i + 1,
                title = entry.title,
                author = entry.channel ?: entry.uploader
                    ?: result.channel ?: result.uploader,
                durationSec = entry.duration?.takeIf { it > 0 },
                dateEpochSec = entry.timestamp ?: entry.releaseTimestamp
                    ?: entry.uploadDate?.let { parseUploadDate(it) },
            )
        }
    }
    val sortedInfos = remember(entryInfos, sortField, sortAscending) {
        PlaylistBatchPolicy.sorted(entryInfos, sortField, sortAscending)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text =
                            if (selectedItems.isEmpty())
                                stringResource(id = R.string.download_playlist)
                            else
                                stringResource(id = R.string.selected_item_count)
                                    .format(selectedItems.size),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onDismissRequest) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.close))
                    }
                },
                actions = {
                    TextButton(
                        modifier = Modifier.padding(end = 8.dp),
                        onClick = {
                            view.slightHapticFeedback()
                            onConfirmSelection(
                                TaskFactory.createWithPlaylistResult(
                                    playlistUrl =
                                        result.originalUrl ?: result.webpageUrl.toString(),
                                    indexList = selectedItems,
                                    playlistResult = result,
                                    preferences = DownloadUtil.DownloadPreferences.EMPTY,
                                ),
                                batchOptions,
                            )
                        },
                        enabled = selectedItems.isNotEmpty(),
                    ) {
                        Text(text = stringResource(R.string.start_download))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.Center,
            ) {
                HorizontalDivider(modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier =
                            Modifier.selectable(
                                selected =
                                    selectedItems.size == playlistCount && selectedItems.size != 0,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                                onClick = {
                                    view.slightHapticFeedback()
                                    if (selectedItems.size == playlistCount) selectedItems.clear()
                                    else {
                                        selectedItems.clear()
                                        selectedItems.addAll(1..playlistCount)
                                    }
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            modifier = Modifier.padding(16.dp),
                            checked =
                                selectedItems.size == playlistCount && selectedItems.size != 0,
                            onCheckedChange = null,
                        )
                        Text(
                            text = stringResource(R.string.select_all),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(
                        modifier = Modifier.padding(end = 4.dp),
                        onClick = {
                            view.slightHapticFeedback()

                            showDialog = true
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                            contentDescription = stringResource(R.string.download_range_selection),
                        )
                    }
                }
            }
        },
    ) { paddings ->
        Column(modifier = Modifier.padding(paddings)) {
            LazyColumn {
                item {
                    Text(
                        modifier = Modifier.padding(16.dp),
                        text =
                            stringResource(R.string.download_selection_desc).format(result.title),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (sortedInfos.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp),
                            )
                            Text(
                                text = stringResource(R.string.tidedl_playlist_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.tidedl_playlist_empty_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                }
                if (sortedInfos.isNotEmpty()) item {
                    PlaylistSortAndBatchBar(
                        sortField = sortField,
                        sortAscending = sortAscending,
                        hasDate = PlaylistBatchPolicy.hasAnyDate(entryInfos),
                        batchOptions = batchOptions,
                        onSortField = { sortField = it },
                        onSortAscending = { sortAscending = it },
                        onBatchOptions = { batchOptions = it },
                    )
                }

                items(items = sortedInfos, key = { it.index }) { info ->
                    val index = info.index
                    val entry = result.entries?.getOrNull(index - 1)
                        ?: return@items
                    TooltipBox(
                        state = rememberTooltipState(),
                        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
                        tooltip = { PlainTooltip { Text(text = entry.title ?: index.toString()) } },
                    ) {
                        PlaylistItem(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            imageModel = entry.thumbnails?.lastOrNull()?.url ?: "",
                            title = entry.title ?: index.toString(),
                            author =
                                entry.channel
                                    ?: entry.uploader
                                    ?: result.channel
                                    ?: result.uploader,
                            selected = selectedItems.contains(index),
                            onClick = {
                                if (selectedItems.contains(index)) selectedItems.remove(index)
                                else selectedItems.add(index)
                            },
                        )
                    }
                }
            }
        }
    }
    if (showDialog) {
        PlaylistSelectionDialog(
            playlistInfo = result,
            onDismissRequest = { showDialog = false },
            onConfirm = {
                selectedItems.clear()
                selectedItems.addAll(it)
            },
        )
    }
}

/** upload_date（yyyyMMdd）→ epoch 秒；解析失败返回 null（不假装有日期）。 */
private fun parseUploadDate(value: String): Long? = runCatching {
    val format = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
    format.parse(value)?.time?.div(1000)
}.getOrNull()

/**
 * 第九轮播放列表排序 + 批量选项栏：排序（原顺序/标题/时长/作者，
 * 有日期才显示日期）与批量设置（类型/高度偏好/音频码率/子目录/
 * 序号前缀）。批量只影响本次入队选中项，不写全局偏好。
 */
@Composable
private fun PlaylistSortAndBatchBar(
    sortField: SortField,
    sortAscending: Boolean,
    hasDate: Boolean,
    batchOptions: BatchOptions,
    onSortField: (SortField) -> Unit,
    onSortAscending: (Boolean) -> Unit,
    onBatchOptions: (BatchOptions) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val fields = listOf(
                SortField.ORIGINAL to R.string.tidedl_sort_original,
                SortField.TITLE to R.string.tidedl_sort_title,
                SortField.DURATION to R.string.tidedl_sort_duration,
                SortField.AUTHOR to R.string.tidedl_sort_author,
            ) + if (hasDate) listOf(SortField.DATE to R.string.tidedl_sort_date)
            else emptyList()
            fields.forEach { (field, labelRes) ->
                FilterChip(
                    selected = sortField == field,
                    onClick = { onSortField(field) },
                    label = { Text(stringResource(labelRes)) },
                )
            }
            if (sortField != SortField.ORIGINAL) {
                FilterChip(
                    selected = sortAscending,
                    onClick = { onSortAscending(true) },
                    label = { Text(stringResource(R.string.tidedl_sort_asc)) },
                )
                FilterChip(
                    selected = !sortAscending,
                    onClick = { onSortAscending(false) },
                    label = { Text(stringResource(R.string.tidedl_sort_desc)) },
                )
            }
        }
        Text(
            text = stringResource(R.string.tidedl_batch_edit),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = stringResource(R.string.tidedl_batch_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 批量下载类型
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState())
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = batchOptions.extractAudio == null,
                onClick = { onBatchOptions(batchOptions.copy(extractAudio = null)) },
                label = { Text(stringResource(R.string.tidedl_batch_follow)) },
            )
            FilterChip(
                selected = batchOptions.extractAudio == false,
                onClick = { onBatchOptions(batchOptions.copy(extractAudio = false)) },
                label = { Text(stringResource(R.string.video)) },
            )
            FilterChip(
                selected = batchOptions.extractAudio == true,
                onClick = { onBatchOptions(batchOptions.copy(extractAudio = true)) },
                label = { Text(stringResource(R.string.audio)) },
            )
        }
        // 视频高度偏好（现有偏好代码：0 最佳 3=1080p 4=720p 5=480p 6=360p）
        Text(
            text = stringResource(R.string.tidedl_batch_height),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 10.dp),
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState())
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val heights: List<Pair<Int?, String>> = listOf(
                null to stringResource(R.string.tidedl_batch_follow),
                0 to stringResource(R.string.tidedl_batch_best),
                3 to "1080p",
                4 to "720p",
                5 to "480p",
                6 to "360p",
            )
            heights.forEach { (code, label) ->
                FilterChip(
                    selected = batchOptions.videoResolutionCode == code,
                    onClick = {
                        onBatchOptions(batchOptions.copy(videoResolutionCode = code))
                    },
                    label = { Text(label) },
                )
            }
        }
        // 音频码率偏好（现有偏好代码：0 最佳 1=192K 2=128K 3=64K）
        Text(
            text = stringResource(R.string.tidedl_batch_audio_quality),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 10.dp),
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState())
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val qualities: List<Pair<Int?, String>> = listOf(
                null to stringResource(R.string.tidedl_batch_follow),
                0 to stringResource(R.string.tidedl_batch_best),
                1 to "192 Kbps",
                2 to "128 Kbps",
                3 to "64 Kbps",
            )
            qualities.forEach { (code, label) ->
                FilterChip(
                    selected = batchOptions.audioQualityCode == code,
                    onClick = {
                        onBatchOptions(batchOptions.copy(audioQualityCode = code))
                    },
                    label = { Text(label) },
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.tidedl_batch_playlist_subdir),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = batchOptions.playlistSubdir,
                onCheckedChange = {
                    onBatchOptions(batchOptions.copy(playlistSubdir = it))
                },
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.tidedl_batch_index_prefix),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = batchOptions.indexPrefix,
                onCheckedChange = {
                    onBatchOptions(batchOptions.copy(indexPrefix = it))
                },
            )
        }
        HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
    }
}
