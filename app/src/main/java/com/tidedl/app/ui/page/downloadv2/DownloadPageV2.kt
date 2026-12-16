package com.tidedl.app.ui.page.downloadv2

import android.content.Intent
import android.content.res.Configuration
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.R
import com.tidedl.app.download.DownloaderV2
import com.tidedl.app.download.Task
import com.tidedl.app.download.Task.DownloadState.Canceled
import com.tidedl.app.download.Task.DownloadState.Completed
import com.tidedl.app.download.Task.DownloadState.Error
import com.tidedl.app.download.Task.DownloadState.FetchingInfo
import com.tidedl.app.download.Task.DownloadState.Idle
import com.tidedl.app.download.Task.DownloadState.ReadyWithInfo
import com.tidedl.app.download.Task.DownloadState.Running
import com.tidedl.app.tidedl.FailedLinkStore
import com.tidedl.app.tidedl.TideDlSchedulerAdapter
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.FailedLinkRecord
import com.tidedl.core.queue.QueueActionPolicy
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.engine.EngineId
import com.tidedl.app.ui.common.HapticFeedback.slightHapticFeedback
import com.tidedl.app.ui.common.LocalDarkTheme
import com.tidedl.app.ui.common.LocalFixedColorRoles
import com.tidedl.app.ui.common.LocalWindowWidthState
import com.tidedl.app.ui.component.FrameExportSheet
import com.tidedl.app.ui.component.TideDLModalBottomSheet
import com.tidedl.app.ui.component.SelectionGroupDefaults
import com.tidedl.app.ui.component.SelectionGroupItem
import com.tidedl.app.ui.component.SelectionGroupRow
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel.Action
import com.tidedl.app.ui.page.downloadv2.configure.Config
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialog
import com.tidedl.app.ui.page.downloadv2.configure.DuplicatePromptDialog
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel
import com.tidedl.app.ui.page.downloadv2.configure.FormatPage
import com.tidedl.app.ui.page.downloadv2.configure.PlaylistSelectionPage
import com.tidedl.app.ui.page.downloadv2.configure.PreferencesMock
import com.tidedl.app.ui.svg.DynamicColorImageVectors
import com.tidedl.app.ui.svg.drawablevectors.download
import com.tidedl.app.ui.theme.TideDLTheme
import com.tidedl.app.ui.theme.TideSpacing
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.FileUtil
import com.tidedl.app.util.getErrorReport
import com.tidedl.app.util.makeToast
import kotlinx.coroutines.CoroutineScope
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private const val TAG = "DownloadPageV2"

enum class Filter {
    All,
    Downloading,
    Canceled,
    Finished;

    @Composable
    @ReadOnlyComposable
    fun label(): String =
        when (this) {
            All -> stringResource(R.string.all)
            Downloading -> stringResource(R.string.status_downloading)
            Canceled -> stringResource(R.string.status_canceled)
            Finished -> stringResource(R.string.status_completed)
        }

    fun predict(entry: Pair<Task, Task.State>): Boolean {
        if (this == All) return true
        val state = entry.second.downloadState
        return when (this) {
            Downloading -> {
                when (state) {
                    is FetchingInfo,
                    Idle,
                    ReadyWithInfo,
                    is Running -> true
                    else -> false
                }
            }
            Canceled -> {
                state is Error || state is Task.DownloadState.Canceled
            }
            Finished -> {
                state is Completed
            }
            else -> {
                true
            }
        }
    }
}

sealed interface UiAction {
    data class OpenFile(val filePath: String?) : UiAction

    data class ShareFile(val filePath: String?) : UiAction

    data class OpenThumbnailURL(val url: String) : UiAction

    data object CopyVideoURL : UiAction

    data class OpenVideoURL(val url: String) : UiAction

    data object Cancel : UiAction

    data object Pause : UiAction

    data object Delete : UiAction

    data object Resume : UiAction

    data class CopyErrorReport(val throwable: Throwable) : UiAction

    data class ExportFrame(val filePath: String, val title: String) : UiAction
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadPageV2(
    modifier: Modifier = Modifier,
    onMenuOpen: (() -> Unit) = {},
    dialogViewModel: DownloadDialogViewModel,
    downloader: DownloaderV2 = koinInject(),
    schedulerAdapter: TideDlSchedulerAdapter? = koinInject(),
) {
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current

    val failedLinks by FailedLinkStore.linksFlow.collectAsStateWithLifecycle()
    // 第九轮队列快照（Room 投影）：排队/图片任务区 + 卡片暂停状态。
    val queueSnapshot by (schedulerAdapter?.queueSnapshot
        ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()))
        .collectAsStateWithLifecycle()
    val roomStatusBySealId = queueSnapshot
        .mapNotNull { item -> item.sealId?.let { it to item.task.status } }
        .toMap()
    var preferencesForRetry by remember {
        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
    }
    var frameExportTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    DownloadPageImplV2(
        modifier = modifier,
        taskDownloadStateMap = downloader.getTaskStateMap(),
        failedLinks = failedLinks,
        onFailedRetry = { record ->
            dialogViewModel.postAction(
                Action.DownloadWithPreset(
                    urlList = listOf(record.url),
                    preferences = preferencesForRetry,
                )
            )
        },
        onFailedConfigure = { record ->
            dialogViewModel.postAction(Action.ShowSheet(listOf(record.url)))
        },
        onFailedDelete = { record -> FailedLinkStore.remove(record.normalizedUrl) },
        queueSnapshot = queueSnapshot,
        roomStatusBySealId = roomStatusBySealId,
        onQueueAction = { task, action ->
            val adapter = schedulerAdapter
            if (adapter != null) {
                scope.launch(Dispatchers.IO) {
                    val ok = runCatching {
                        when (action) {
                            QueueActionPolicy.SwipeAction.PAUSE ->
                                adapter.pauseTask(task.id).isSuccess
                            QueueActionPolicy.SwipeAction.RESUME ->
                                adapter.resumeTask(task.id).isSuccess
                            QueueActionPolicy.SwipeAction.RETRY ->
                                adapter.retryTask(task.id).isSuccess
                            QueueActionPolicy.SwipeAction.DELETE ->
                                adapter.removeTask(task.id)
                            QueueActionPolicy.SwipeAction.NONE -> false
                        }
                    }.getOrDefault(false)
                    if (!ok) {
                        withContext(Dispatchers.Main) {
                            context.makeToast(R.string.tidedl_task_action_failed)
                        }
                    }
                }
            }
        },
        onScheduleAction = { task, atMillis ->
            val adapter = schedulerAdapter
            if (adapter != null) {
                scope.launch(Dispatchers.IO) {
                    val ok = runCatching {
                        if (atMillis == null) {
                            adapter.startScheduledNow(task.id).isSuccess
                        } else {
                            adapter.scheduleTask(task.id, atMillis).isSuccess
                        }
                    }.getOrDefault(false)
                    if (!ok) {
                        withContext(Dispatchers.Main) {
                            context.makeToast(R.string.tidedl_task_action_failed)
                        }
                    }
                }
            }
        },
        downloadCallback = {
            view.slightHapticFeedback()
            dialogViewModel.postAction(Action.ShowSheet())
        },
        onMenuOpen = onMenuOpen,
    ) { task, action ->
        view.slightHapticFeedback()
        when (action) {
            // 阶段 1：取消/删除/恢复先走调度器（Room 为事实来源，进度保留在
            // Room）；适配器不可用或未映射时回落 V2 直连。
            UiAction.Cancel -> {
                val adapter = schedulerAdapter
                if (adapter != null) {
                    // 2026-12-10 修复：必须在 IO 上调。之前用
                    // rememberCoroutineScope（= Main）直接调 cancelSealTask，
                    // 同步 Room DAO 在主线程抛 IllegalStateException，
                    // 取消无声失败。
                    scope.launch(Dispatchers.IO) {
                        val ok = runCatching { adapter.cancelSealTask(task) }.getOrDefault(false) ||
                            runCatching { downloader.cancel(task) }.getOrDefault(false)
                        if (!ok) {
                            withContext(Dispatchers.Main) {
                                context.makeToast(R.string.tidedl_task_action_failed)
                            }
                        }
                    }
                } else {
                    downloader.cancel(task)
                }
            }
            UiAction.Pause -> {
                val adapter = schedulerAdapter
                if (adapter != null) {
                    scope.launch(Dispatchers.IO) {
                        val ok = runCatching { adapter.pauseSealTask(task) }
                            .getOrDefault(false)
                        if (!ok) {
                            withContext(Dispatchers.Main) {
                                context.makeToast(R.string.tidedl_task_action_failed)
                            }
                        }
                    }
                } else {
                    context.makeToast(R.string.tidedl_task_action_failed)
                }
            }
            UiAction.Delete -> {
                val adapter = schedulerAdapter
                if (adapter != null) {
                    scope.launch(Dispatchers.IO) {
                        val ok = runCatching { adapter.removeSealTask(task) }.getOrDefault(false) ||
                            runCatching { downloader.remove(task) }.getOrDefault(false)
                        if (!ok) {
                            withContext(Dispatchers.Main) {
                                context.makeToast(R.string.tidedl_task_action_failed)
                            }
                        }
                    }
                } else {
                    downloader.remove(task)
                }
            }
            UiAction.Resume -> {
                val adapter = schedulerAdapter
                if (adapter != null) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { adapter.resumeSealTask(task) }
                            .onFailure {
                                Log.w(TAG, "恢复失败，回落 V2 restart：${task.id}", it)
                                runCatching { downloader.restart(task) }
                            }
                    }
                } else {
                    downloader.restart(task)
                }
            }
            is UiAction.CopyErrorReport -> {
                clipboardManager.setText(
                    AnnotatedString(getErrorReport(action.throwable, task.url))
                )
                context.makeToast(R.string.error_copied)
            }
            UiAction.CopyVideoURL -> {
                clipboardManager.setText(AnnotatedString(task.url))
                context.makeToast(R.string.link_copied)
            }
            is UiAction.OpenFile -> {
                action.filePath?.let {
                    FileUtil.openFile(path = it) { context.makeToast(R.string.file_unavailable) }
                }
            }
            is UiAction.OpenThumbnailURL -> {
                uriHandler.openUri(action.url)
            }
            is UiAction.OpenVideoURL -> {
                uriHandler.openUri(action.url)
            }
            is UiAction.ShareFile -> {
                val shareTitle = context.getString(R.string.share)
                FileUtil.createIntentForSharingFile(action.filePath)?.let {
                    context.startActivity(Intent.createChooser(it, shareTitle))
                }
            }
            is UiAction.ExportFrame -> {
                frameExportTarget = action.filePath to action.title
            }
        }
    }

    frameExportTarget?.let { (path, title) ->
        FrameExportSheet(
            videoPath = path,
            videoTitle = title,
            onDismissRequest = { frameExportTarget = null },
        )
    }

    var preferences by remember {
        mutableStateOf(DownloadUtil.DownloadPreferences.createFromPreferences())
    }
    val sheetValue by dialogViewModel.sheetValueFlow.collectAsStateWithLifecycle()
    val state by dialogViewModel.sheetStateFlow.collectAsStateWithLifecycle()

    val selectionState = dialogViewModel.selectionStateFlow.collectAsStateWithLifecycle().value

    var showDialog by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(sheetValue) {
        if (sheetValue == DownloadDialogViewModel.SheetValue.Expanded) {
            showDialog = true
        } else {
            launch { sheetState.hide() }.invokeOnCompletion { showDialog = false }
        }
    }

    if (showDialog) {

        DownloadDialog(
            state = state,
            sheetState = sheetState,
            config = Config(),
            preferences = preferences,
            onPreferencesUpdate = { preferences = it },
            onActionPost = { dialogViewModel.postAction(it) },
        )
    }
    val duplicatePrompt by dialogViewModel.duplicatePromptFlow.collectAsStateWithLifecycle()
    if (duplicatePrompt != null) {
        DuplicatePromptDialog(duplicatePrompt!!) { dialogViewModel.postAction(it) }
    }
    when (selectionState) {
        is DownloadDialogViewModel.SelectionState.FormatSelection ->
            FormatPage(
                state = selectionState,
                onDismissRequest = { dialogViewModel.postAction(Action.Reset) },
                onActionPost = { dialogViewModel.postAction(it) },
            )

        is DownloadDialogViewModel.SelectionState.PlaylistSelection -> {
            PlaylistSelectionPage(
                state = selectionState,
                onDismissRequest = { dialogViewModel.postAction(Action.Reset) },
            )
        }

        DownloadDialogViewModel.SelectionState.Idle -> {}
    }
}

@Composable
private operator fun PaddingValues.plus(other: PaddingValues): PaddingValues {
    val layoutDirection = LocalLayoutDirection.current
    return PaddingValues(
        top = calculateTopPadding() + other.calculateTopPadding(),
        bottom = calculateBottomPadding() + other.calculateBottomPadding(),
        start =
            calculateStartPadding(layoutDirection) + other.calculateStartPadding(layoutDirection),
        end = calculateEndPadding(layoutDirection) + other.calculateEndPadding(layoutDirection),
    )
}

private const val HeaderSpacingDp = 28

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadPageImplV2(
    modifier: Modifier = Modifier,
    taskDownloadStateMap: SnapshotStateMap<Task, Task.State>,
    downloadCallback: () -> Unit = {},
    onMenuOpen: (() -> Unit) = {},
    failedLinks: List<FailedLinkRecord> = emptyList(),
    onFailedRetry: (FailedLinkRecord) -> Unit = {},
    onFailedConfigure: (FailedLinkRecord) -> Unit = {},
    onFailedDelete: (FailedLinkRecord) -> Unit = {},
    queueSnapshot: List<TideDlSchedulerAdapter.QueueSnapshotItem> = emptyList(),
    roomStatusBySealId: Map<String, TaskStatus> = emptyMap(),
    onQueueAction: (DownloadTask, QueueActionPolicy.SwipeAction) -> Unit = { _, _ -> },
    onScheduleAction: (DownloadTask, Long?) -> Unit = { _, _ -> },
    onActionPost: (Task, UiAction) -> Unit,
) {
    var activeFilter by remember { mutableStateOf(Filter.All) }
    val filteredMap by
        remember(activeFilter) {
            derivedStateOf { taskDownloadStateMap.filter { activeFilter.predict(it.toPair()) } }
        }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var selectedTask by remember { mutableStateOf<Task?>(null) }
    // 第九轮：暂停/继续撤销 Snackbar + 删除确认（防滑动误触）。
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDeleteTitle by remember { mutableStateOf<String?>(null) }
    var pendingDeleteActive by remember { mutableStateOf(false) }
    var pendingDeleteAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val pausedText = stringResource(R.string.tidedl_task_paused)
    val resumedText = stringResource(R.string.tidedl_task_resumed)
    val undoText = stringResource(R.string.tidedl_undo)
    fun showUndoSnackbar(message: String, undo: () -> Unit) {
        scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = undoText,
                withDismissAction = true,
            )
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }
    fun requestDelete(title: String, active: Boolean, action: () -> Unit) {
        pendingDeleteTitle = title
        pendingDeleteActive = active
        pendingDeleteAction = action
    }
    val view = LocalView.current

    fun showActionSheet(task: Task) {
        view.slightHapticFeedback()
        scope.launch {
            selectedTask = task
            delay(50)
            sheetState.show()
        }
    }

    LaunchedEffect(selectedTask, taskDownloadStateMap.size) {
        if (!taskDownloadStateMap.contains(selectedTask)) {
            selectedTask == null
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize().statusBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = { FABs(modifier = Modifier, downloadCallback = downloadCallback) },
    ) { windowInsetsPadding ->
        val lazyListState = rememberLazyGridState()
        val windowWidthSizeClass = LocalWindowWidthState.current
        val spacerHeight =
            with(LocalDensity.current) {
                if (windowWidthSizeClass != WindowWidthSizeClass.Compact) 0f
                else HeaderSpacingDp.dp.toPx()
            }
        var headerOffset by remember { mutableFloatStateOf(spacerHeight) }
        var isGridView by rememberSaveable { mutableStateOf(true) }

        // 第十三轮：队列区条目上提作用域，空状态判定要避开它与失败区。
        val queueItems = queueSnapshot.filter { item ->
            item.task.status in listOf(
                TaskStatus.QUEUED, TaskStatus.PAUSED,
                TaskStatus.FAILED, TaskStatus.DOWNLOADING,
            ) && (item.task.engine == EngineId.NATIVE_IMAGE ||
                item.sealId == null ||
                taskDownloadStateMap.keys.none { it.id == item.sealId })
        }

        Column(
            modifier =
                Modifier.fillMaxSize()
                    .then(
                        if (windowWidthSizeClass != WindowWidthSizeClass.Compact) Modifier
                        else
                            Modifier.nestedScroll(
                                connection =
                                    TopBarNestedScrollConnection(
                                        maxOffset = spacerHeight,
                                        flingAnimationSpec = rememberSplineBasedDecay(),
                                        offset = { headerOffset },
                                        onOffsetUpdate = { headerOffset = it },
                                    )
                            )
                    )
        ) {
            CompositionLocalProvider(LocalOverscrollFactory provides null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(with(LocalDensity.current) { headerOffset.toDp() }))
                    Header(onMenuOpen = onMenuOpen, modifier = Modifier.padding(horizontal = 16.dp))
                    SelectionGroupRow(
                        modifier =
                            Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp)
                    ) {
                        Filter.entries.forEach { filter ->
                            SelectionGroupItem(
                                colors =
                                    SelectionGroupDefaults.colors(
                                        activeContainerColor =
                                            LocalFixedColorRoles.current.tertiaryFixed,
                                        activeContentColor =
                                            LocalFixedColorRoles.current.onTertiaryFixed,
                                    ),
                                selected = activeFilter == filter,
                                onClick = {
                                    if (activeFilter == filter) {
                                        scope.launch { lazyListState.animateScrollToItem(0) }
                                        scope.launch {
                                            val initialValue = headerOffset
                                            AnimationState(initialValue = initialValue).animateTo(
                                                spacerHeight
                                            ) {
                                                headerOffset = value
                                            }
                                        }
                                    } else {
                                        activeFilter = filter
                                    }
                                },
                            ) {
                                Text(filter.label())
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (headerOffset <= 0.1f && spacerHeight > 0f) {
                        HorizontalDivider(thickness = Dp.Hairline)
                    }
                }

                LazyVerticalGrid(
                    modifier = Modifier,
                    state = lazyListState,
                    columns = GridCells.Adaptive(240.dp),
                    contentPadding =
                        windowInsetsPadding +
                            PaddingValues(start = 20.dp, end = 20.dp, bottom = 80.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    if (failedLinks.isNotEmpty() && activeFilter == Filter.All) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            FailedLinksSection(
                                failedLinks = failedLinks,
                                onRetry = onFailedRetry,
                                onConfigure = onFailedConfigure,
                                onDelete = onFailedDelete,
                            )
                        }
                    }
                    // 第九轮排队/图片任务区：V2 列表里没有卡片的任务
                    // （排队未启动、图片任务）在这里暂停/继续/删除，
                    // 与卡片同一套状态口径（QueueActionPolicy）。
                    if (queueItems.isNotEmpty() && activeFilter == Filter.All) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            QueueTasksSection(
                                items = queueItems,
                                onScheduleAction = onScheduleAction,
                                onAction = { task, action ->
                                    when (action) {
                                        QueueActionPolicy.SwipeAction.PAUSE -> {
                                            onQueueAction(task, action)
                                            showUndoSnackbar(pausedText) {
                                                onQueueAction(
                                                    task,
                                                    QueueActionPolicy.SwipeAction.RESUME,
                                                )
                                            }
                                        }
                                        QueueActionPolicy.SwipeAction.RESUME,
                                        QueueActionPolicy.SwipeAction.RETRY -> {
                                            onQueueAction(task, action)
                                            showUndoSnackbar(resumedText) {
                                                onQueueAction(
                                                    task,
                                                    QueueActionPolicy.SwipeAction.PAUSE,
                                                )
                                            }
                                        }
                                        QueueActionPolicy.SwipeAction.DELETE ->
                                            requestDelete(
                                                task.title ?: task.normalizedUrl,
                                                QueueActionPolicy.deleteNeedsConfirm(task.status),
                                            ) { onQueueAction(task, action) }
                                        QueueActionPolicy.SwipeAction.NONE -> {}
                                    }
                                },
                            )
                        }
                    }
                    if (filteredMap.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val videoCount =
                                filteredMap.count {
                                    !it.value.viewState.videoFormats.isNullOrEmpty()
                                }
                            SubHeader(
                                modifier = Modifier,
                                videoCount = videoCount,
                                audioCount = filteredMap.size - videoCount,
                                isGridView = isGridView,
                                onToggleView = { isGridView = !isGridView },
                            )
                        }
                    }

                    if (isGridView) {
                        items(
                            items =
                                filteredMap.toList().sortedBy { (_, state) -> state.downloadState },
                            key = { (task, _) -> task.id },
                        ) { (task, state) ->
                            val roomStatus = roomStatusBySealId[task.id]
                            QueueSwipeBox(
                                modifier = Modifier.padding(bottom = 20.dp),
                                status = roomStatus,
                                onStartAction = {
                                    when (roomStatus?.let {
                                        QueueActionPolicy.startToEndAction(it)
                                    }) {
                                        QueueActionPolicy.SwipeAction.PAUSE -> {
                                            onActionPost(task, UiAction.Pause)
                                            showUndoSnackbar(pausedText) {
                                                onActionPost(task, UiAction.Resume)
                                            }
                                        }
                                        QueueActionPolicy.SwipeAction.RESUME,
                                        QueueActionPolicy.SwipeAction.RETRY -> {
                                            onActionPost(task, UiAction.Resume)
                                            showUndoSnackbar(resumedText) {
                                                onActionPost(task, UiAction.Pause)
                                            }
                                        }
                                        else -> {}
                                    }
                                },
                                onDeleteRequest = {
                                    requestDelete(
                                        state.viewState.title,
                                        roomStatus?.let {
                                            QueueActionPolicy.deleteNeedsConfirm(it)
                                        } ?: (state.downloadState is Running ||
                                            state.downloadState is FetchingInfo),
                                    ) { onActionPost(task, UiAction.Delete) }
                                },
                            ) {
                                with(state.viewState) {
                                    VideoCardV2(
                                        modifier = Modifier,
                                        viewState = this,
                                        actionButton = {
                                            ActionButton(
                                                modifier = Modifier,
                                                downloadState = state.downloadState,
                                                roomStatus = roomStatus,
                                            ) {
                                                onActionPost(task, it)
                                            }
                                        },
                                        stateIndicator = {
                                            CardStateIndicator(
                                                modifier = Modifier,
                                                downloadState = state.downloadState,
                                                roomStatus = roomStatus,
                                            )
                                        },
                                        onButtonClick = { showActionSheet(task) },
                                    )
                                }
                            }
                        }
                    } else {
                        items(
                            items =
                                filteredMap.toList().sortedBy { (_, state) -> state.downloadState },
                            key = { (task, _) -> task.id },
                            span = { GridItemSpan(maxLineSpan) },
                        ) { (task, state) ->
                            val roomStatus = roomStatusBySealId[task.id]
                            QueueSwipeBox(
                                modifier = Modifier.padding(bottom = 16.dp),
                                status = roomStatus,
                                onStartAction = {
                                    when (roomStatus?.let {
                                        QueueActionPolicy.startToEndAction(it)
                                    }) {
                                        QueueActionPolicy.SwipeAction.PAUSE -> {
                                            onActionPost(task, UiAction.Pause)
                                            showUndoSnackbar(pausedText) {
                                                onActionPost(task, UiAction.Resume)
                                            }
                                        }
                                        QueueActionPolicy.SwipeAction.RESUME,
                                        QueueActionPolicy.SwipeAction.RETRY -> {
                                            onActionPost(task, UiAction.Resume)
                                            showUndoSnackbar(resumedText) {
                                                onActionPost(task, UiAction.Pause)
                                            }
                                        }
                                        else -> {}
                                    }
                                },
                                onDeleteRequest = {
                                    requestDelete(
                                        state.viewState.title,
                                        roomStatus?.let {
                                            QueueActionPolicy.deleteNeedsConfirm(it)
                                        } ?: (state.downloadState is Running ||
                                            state.downloadState is FetchingInfo),
                                    ) { onActionPost(task, UiAction.Delete) }
                                },
                            ) {
                                VideoListItem(
                                    modifier = Modifier,
                                    viewState = state.viewState,
                                    stateIndicator = {
                                        ListItemStateText(
                                            modifier = Modifier.padding(top = 3.dp),
                                            downloadState = state.downloadState,
                                            roomStatus = roomStatus,
                                        )
                                    },
                                    onButtonClick = { showActionSheet(task) },
                                )
                            }
                        }
                    }
                }
            }
        }
        // 非 All 筛选时失败链接/队列区不渲染，筛选结果为空也要给文案，
        // 不能整页空白（失败/队列非空时旧条件会把空状态一起挡掉）。
        if (filteredMap.isEmpty() &&
            (activeFilter != Filter.All || (failedLinks.isEmpty() && queueItems.isEmpty()))
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (activeFilter == Filter.All) {
                    DownloadQueuePlaceholder(
                        modifier =
                            Modifier.fillMaxHeight(0.4f).widthIn(max = 360.dp)
                                .align(Alignment.Center)
                    )
                } else {
                    Text(
                        text = stringResource(R.string.tidedl_filter_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                    )
                }
            }
        }
    }
    if (pendingDeleteAction != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteAction = null },
            title = { Text(stringResource(R.string.tidedl_delete_task_title)) },
            text = {
                Text(
                    stringResource(
                        if (pendingDeleteActive) R.string.tidedl_delete_active_desc
                        else R.string.tidedl_delete_task_desc
                    ) + "\n\n" + (pendingDeleteTitle ?: "")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteAction?.invoke()
                    pendingDeleteAction = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAction = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    if (selectedTask != null) {
        val task = selectedTask!!
        val (downloadState, _, viewState) = taskDownloadStateMap[task] ?: return
        TideDLModalBottomSheet(
            sheetState = sheetState,
            contentPadding = PaddingValues(),
            onDismissRequest = {
                scope.launch { sheetState.hide() }.invokeOnCompletion { selectedTask = null }
            },
        ) {
            SheetContent(
                task = task,
                downloadState = downloadState,
                viewState = viewState,
                onDismissRequest = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion { selectedTask = null }
                },
                onActionPost = onActionPost,
            )
        }
    }
}


/**
 * 第九轮队列滑动包装：右滑暂停/继续（按 Room 状态切换）、
 * 左滑删除（弹确认，不直接删）。滑动后卡片回弹，状态变化
 * 由 Room 快照/V2 镜像刷新呈现，不靠滑动把卡片划走。
 * 未映射任务（status=null，自定义命令等）右滑禁用，左滑删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSwipeBox(
    modifier: Modifier = Modifier,
    status: TaskStatus?,
    onStartAction: () -> Unit,
    onDeleteRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    val startAction = status?.let { QueueActionPolicy.startToEndAction(it) }
        ?: QueueActionPolicy.SwipeAction.NONE
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> onStartAction()
                SwipeToDismissBoxValue.EndToStart -> onDeleteRequest()
                SwipeToDismissBoxValue.Settled -> {}
            }
            false // 永远回弹：动作已执行/确认框已弹，卡片不划走
        }
    )
    SwipeToDismissBox(
        modifier = modifier,
        state = dismissState,
        enableDismissFromStartToEnd = startAction != QueueActionPolicy.SwipeAction.NONE,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val isStart = dismissState.dismissDirection ==
                SwipeToDismissBoxValue.StartToEnd
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(MaterialTheme.shapes.medium)
                    .background(
                        if (isStart) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.errorContainer
                    )
                    .padding(horizontal = 20.dp),
                contentAlignment = if (isStart) Alignment.CenterStart
                else Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = when {
                        !isStart -> Icons.Outlined.Delete
                        startAction == QueueActionPolicy.SwipeAction.PAUSE ->
                            Icons.Outlined.Pause
                        else -> Icons.Outlined.PlayArrow
                    },
                    contentDescription = null,
                    tint = if (isStart) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
    ) {
        content()
    }
}

/**
 * 第九轮排队/图片任务区：排队未启动与图片任务在 V2 列表没有
 * 卡片，在这里展示并可暂停/继续/重试/删除（按钮与滑动同口径）。
 */
@Composable
private fun QueueTasksSection(
    items: List<TideDlSchedulerAdapter.QueueSnapshotItem>,
    onScheduleAction: (DownloadTask, Long?) -> Unit = { _, _ -> },
    onAction: (DownloadTask, QueueActionPolicy.SwipeAction) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Text(
            text = stringResource(R.string.tidedl_queue_section),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.tidedl_queue_section_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        items.forEach { item ->
            val task = item.task
            QueueSwipeBox(
                modifier = Modifier.padding(bottom = 10.dp),
                status = task.status,
                onStartAction = {
                    onAction(task, QueueActionPolicy.startToEndAction(task.status))
                },
                onDeleteRequest = {
                    onAction(task, QueueActionPolicy.SwipeAction.DELETE)
                },
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (task.engine == EngineId.NATIVE_IMAGE) {
                                Icon(
                                    Icons.Outlined.Image,
                                    contentDescription = stringResource(R.string.tidedl_image_task),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                text = task.title?.takeIf { it.isNotBlank() }
                                    ?: task.normalizedUrl,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            val startAction =
                                QueueActionPolicy.startToEndAction(task.status)
                            if (startAction != QueueActionPolicy.SwipeAction.NONE) {
                                IconButton(onClick = { onAction(task, startAction) }) {
                                    Icon(
                                        imageVector = if (
                                            startAction == QueueActionPolicy.SwipeAction.PAUSE
                                        ) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                        contentDescription = stringResource(
                                            if (startAction ==
                                                QueueActionPolicy.SwipeAction.PAUSE
                                            ) R.string.tidedl_pause else R.string.resume
                                        ),
                                    )
                                }
                            }
                            IconButton(onClick = {
                                onAction(task, QueueActionPolicy.SwipeAction.DELETE)
                            }) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    stringResource(R.string.delete),
                                )
                            }
                        }
                        Text(
                            text = stringResource(
                                when (task.status) {
                                    TaskStatus.QUEUED -> R.string.tidedl_queued
                                    TaskStatus.PAUSED -> R.string.tidedl_paused
                                    TaskStatus.DOWNLOADING -> R.string.status_downloading
                                    TaskStatus.FAILED -> R.string.status_error
                                    else -> R.string.tidedl_queued
                                }
                            ) + if (task.progress > 0f && task.status != TaskStatus.FAILED) {
                                " · ${(task.progress * 100).toInt()}%"
                            } else {
                                ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        val scheduledAt = task.scheduledAtMillis
                        if (scheduledAt != null &&
                            scheduledAt > System.currentTimeMillis() &&
                            (task.status == TaskStatus.QUEUED ||
                                task.status == TaskStatus.PAUSED)
                        ) {
                            val timeText = java.text.SimpleDateFormat(
                                "MM-dd HH:mm", java.util.Locale.getDefault(),
                            ).format(java.util.Date(scheduledAt))
                            Text(
                                text = stringResource(R.string.tidedl_scheduled_at, timeText),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            Row(modifier = Modifier.padding(top = 4.dp)) {
                                androidx.compose.material3.TextButton(
                                    onClick = { onScheduleAction(task, null) },
                                ) {
                                    Text(stringResource(R.string.tidedl_schedule_start_now))
                                }
                                androidx.compose.material3.TextButton(
                                    onClick = {
                                        onScheduleAction(
                                            task,
                                            System.currentTimeMillis() + 60 * 60_000L,
                                        )
                                    },
                                ) {
                                    Text(
                                        stringResource(R.string.tidedl_schedule_change) +
                                            " · " + stringResource(R.string.tidedl_schedule_1h)
                                    )
                                }
                            }
                        }
                        if (task.errorMessage != null && task.status == TaskStatus.FAILED) {
                            Text(
                                text = task.errorMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (task.status == TaskStatus.DOWNLOADING ||
                            task.status == TaskStatus.PAUSED
                        ) {
                            LinearProgressIndicator(
                                progress = { task.progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 失败链接区（第七轮）：解析/下载失败的链接保留在这里，可一键重试、
 * 打开配置、复制或删除。只存链接与原因摘要，不含 Cookie 等敏感信息。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailedLinksSection(
    failedLinks: List<FailedLinkRecord>,
    onRetry: (FailedLinkRecord) -> Unit,
    onConfigure: (FailedLinkRecord) -> Unit,
    onDelete: (FailedLinkRecord) -> Unit,
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.tidedl_failed_links),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Text(
            text = stringResource(R.string.tidedl_failed_links_desc, failedLinks.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        failedLinks.forEach { record ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(bottom = TideSpacing.md),
            ) {
                Column(modifier = Modifier.padding(TideSpacing.cardPadding)) {
                    Text(
                        text = record.title?.takeIf { it.isNotBlank() } ?: record.url,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    if (record.reason.isNotBlank()) {
                        Text(
                            text = record.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    // 第十二轮：YouTube 失败按分类给定向提示（由保存的
                    // 原因摘要再分类，不另存分类字段）；非 YouTube 或
                    // 未知分类时回落原有 Cookie 失效提示。
                    val ytHintRes = com.tidedl.core.engine.YoutubeFailureClassifier
                        .classifyForUrl(record.url, record.reason)
                        ?.let { com.tidedl.app.tidedl.youtubeFailureHintRes(it) }
                    if (ytHintRes != null) {
                        Text(
                            text = stringResource(ytHintRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    } else if (com.tidedl.core.cookie.CookieHealth.looksLikeLoginFailure(
                            record.reason
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.tidedl_cookie_relogin_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    // 窄屏/大字号时按钮行换行，不挤出卡片。
                    FlowRow(
                        modifier = Modifier.padding(top = TideSpacing.md),
                        horizontalArrangement = Arrangement.spacedBy(TideSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(TideSpacing.sm),
                    ) {
                        Button(onClick = { onRetry(record) }) {
                            Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.tidedl_failed_retry))
                        }
                        OutlinedButton(onClick = { onConfigure(record) }) {
                            Text(stringResource(R.string.tidedl_open_configure))
                        }
                        IconButton(onClick = {
                            clipboardManager.setText(AnnotatedString(record.url))
                            context.makeToast(R.string.link_copied)
                        }) {
                            Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_link))
                        }
                        IconButton(onClick = { onDelete(record) }) {
                            Icon(Icons.Outlined.Delete, stringResource(R.string.delete))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Header(modifier: Modifier = Modifier, onMenuOpen: () -> Unit = {}) {
    val windowWidthSizeClass = LocalWindowWidthState.current
    when (windowWidthSizeClass) {
        WindowWidthSizeClass.Expanded -> {
            HeaderExpanded(modifier = modifier)
        }
        else -> {
            HeaderCompact(modifier = modifier, onMenuOpen = onMenuOpen)
        }
    }
}

@Composable
private fun HeaderCompact(modifier: Modifier = Modifier, onMenuOpen: () -> Unit) {

    Row(modifier = modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenuOpen, modifier = Modifier) {
            Icon(
                imageVector = Icons.Outlined.Menu,
                contentDescription = stringResource(R.string.show_navigation_drawer),
                modifier = Modifier,
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Waves,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                stringResource(R.string.download_queue),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                stringResource(R.string.tidedl_home_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HeaderExpanded(modifier: Modifier = Modifier) {
    Row(modifier = modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            stringResource(R.string.download_queue),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium),
        )
    }
    Spacer(Modifier.height(4.dp))
}

@Composable
fun FABs(modifier: Modifier = Modifier, downloadCallback: () -> Unit = {}) {
    val expanded = LocalWindowWidthState.current != WindowWidthSizeClass.Compact
    Column(modifier = modifier.padding(6.dp), horizontalAlignment = Alignment.End) {
        FloatingActionButton(
            onClick = downloadCallback,
            content = {
                if (expanded) {
                    Row(
                        modifier = Modifier.widthIn(min = 80.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.FileDownload, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.download))
                    }
                } else {
                    Icon(
                        Icons.Outlined.FileDownload,
                        contentDescription = stringResource(R.string.download),
                    )
                }
            },
            modifier = Modifier.padding(vertical = 12.dp),
        )
    }
}

@Composable
@Preview
private fun DownloadQueuePlaceholder(modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier = modifier) {
        ConstraintLayout {
            val (image, text) = createRefs()
            val showImage =
                with(LocalDensity.current) {
                    this@BoxWithConstraints.constraints.maxHeight >= 240.dp.toPx()
                }
            if (showImage) {
                Image(
                    painter = rememberVectorPainter(image = DynamicColorImageVectors.download()),
                    contentDescription = null,
                    modifier =
                        Modifier.fillMaxHeight(0.5f).widthIn(max = 240.dp).constrainAs(image) {
                            top.linkTo(parent.top)
                            bottom.linkTo(parent.bottom)
                            start.linkTo(parent.start)
                            end.linkTo(parent.end)
                        },
                )
            } else {
                Spacer(Modifier.height(72.dp).constrainAs(image) { top.linkTo(parent.top) })
            }
            Column(
                modifier = Modifier.constrainAs(text) { top.linkTo(image.bottom, margin = 36.dp) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.you_ll_find_your_downloads_here),
                    modifier = Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.tidedl_empty_hint),
                    modifier = Modifier.padding(top = 4.dp).padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Row(
                    modifier = Modifier.padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        Icons.Outlined.FileDownload to R.string.video,
                        Icons.Outlined.Image to R.string.tidedl_image,
                    ).forEach { (icon, labelRes) ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(icon, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SubHeader(
    modifier: Modifier = Modifier,
    containerColor: Color =
        MaterialTheme.colorScheme.run {
            if (LocalDarkTheme.current.isDarkTheme()) surfaceContainer else surfaceContainerLowest
        },
    videoCount: Int = 0,
    audioCount: Int = 0,
    isGridView: Boolean = true,
    onToggleView: () -> Unit,
) {
    val text = buildString {
        if (videoCount > 0) {
            append(pluralStringResource(R.plurals.video_count, videoCount).format(videoCount))
            if (audioCount > 0) {
                append(", ")
            }
        }
        if (audioCount > 0) {
            append(pluralStringResource(R.plurals.audio_count, audioCount).format(audioCount))
        }
    }

    Row(
        modifier = modifier.padding(top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = text, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(4.dp))
        }

        Spacer(modifier = Modifier.weight(1f))

        FilledIconButton(
            onClick = onToggleView,
            modifier = Modifier.size(40.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = containerColor),
        ) {
            Icon(
                imageVector =
                    if (isGridView) Icons.AutoMirrored.Outlined.List else Icons.Outlined.GridView,
                contentDescription = stringResource(R.string.tidedl_toggle_view),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

internal class DownloadPageV2Test {
    private val mockDownloader =
        object : DownloaderV2 {
            private val map = mutableStateMapOf<Task, Task.State>()

            init {
                val viewState =
                    Task.ViewState(title = "Sample title", uploader = "dummy video uploader")
                val list =
                    listOf(
                        Task.State(Idle, null, viewState),
                        Task.State(Canceled(Task.RestartableAction.Download), null, viewState),
                        Task.State(Completed(null), null, viewState),
                    )
                map.run {
                    repeat(9) {
                        put(Task(url = "$it", preferences = PreferencesMock), list[it % 3])
                    }
                }
                val scope = CoroutineScope(SupervisorJob())

                scope.launch(Dispatchers.Default) {
                    while (true) {
                        delay(1000)
                        val newEntries =
                            map.toMap().map { (task, state) ->
                                val newDownloadState =
                                    when (state.downloadState) {
                                        is Canceled -> Idle
                                        is Completed -> Idle
                                        is Error -> Idle
                                        is FetchingInfo -> ReadyWithInfo
                                        Idle -> FetchingInfo(Job(), task.id)
                                        ReadyWithInfo -> Running(Job(), task.id)
                                        is Running -> {
                                            val preState: Running = state.downloadState
                                            if (preState.progress >= 1f) Completed(null)
                                            else preState.copy(progress = preState.progress + 0.1f)
                                        }
                                    }
                                task to state.copy(downloadState = newDownloadState)
                            }
                        Snapshot.withMutableSnapshot {
                            newEntries.forEach { (task, state) ->
                                delay(100)
                                map[task] = state
                            }
                        }
                    }
                }
            }

            override fun getTaskStateMap(): SnapshotStateMap<Task, Task.State> {
                return map
            }

            override fun cancel(task: Task): Boolean {
                return false
            }

            override fun restart(task: Task) {}

            override fun enqueue(task: Task) {}

            override fun enqueue(task: Task, state: Task.State) {}

            override fun remove(task: Task): Boolean {
                return true
            }
        }

    @Composable
    @Preview(name = "Light", uiMode = Configuration.UI_MODE_NIGHT_NO)
    @Preview(name = "Tablet", device = "spec:width=600dp,height=800dp,dpi=240")
    private fun Preview() {

        val downloader: DownloaderV2 = mockDownloader
        TideDLTheme {
            Column() {
                DownloadPageImplV2(
                    taskDownloadStateMap = downloader.getTaskStateMap(),
                    onActionPost = { task, state -> },
                    onMenuOpen = {},
                )
            }
        }
    }
}
