package com.tidedl.app.ui.page.downloadv2.configure

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tidedl.app.App
import com.tidedl.app.R
import com.tidedl.app.database.objects.CommandTemplate
import com.tidedl.app.download.DownloaderV2
import com.tidedl.app.download.Task
import com.tidedl.app.tidedl.TideDlBridge
import com.tidedl.app.tidedl.TideDlSchedulerAdapter
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.PlaylistResult
import com.tidedl.app.util.VideoInfo
import com.tidedl.app.util.makeToast
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.SplitPlan
import com.tidedl.core.preview.PreviewModel
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.MediaKind
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "DownloadDialogViewModel"

class DownloadDialogViewModel(
    private val downloader: DownloaderV2,
    private val tideDlBridge: TideDlBridge,
    private val schedulerAdapter: TideDlSchedulerAdapter? = null,
) : ViewModel() {

    sealed interface SelectionState {
        data object Idle : SelectionState

        data class PlaylistSelection(val result: PlaylistResult) : SelectionState

        /**
         * Stage-0 TideDL 增强字段（全可选，默认缺省；旧调用方不受影响）：
         * previewModel = 标题/封面/作者/时长/图库；suggestedOutputPath = 按命名
         * 模板渲染的“将保存为”路径（仅展示，实际下载仍用 yt-dlp -o 模板）；
         * splitPlan = 混合帖/图集的拆分子任务计划（视频子任务走 yt-dlp，
         * 图片子任务走 OkHttp 图片下载器，见 TideDlImageExecutor）。
         */
        data class FormatSelection(
            val info: VideoInfo,
            val previewModel: PreviewModel? = null,
            val suggestedOutputPath: String? = null,
            val splitPlan: SplitPlan? = null,
        ) : SelectionState
    }

    sealed interface SheetState {
        data object InputUrl : SheetState

        data class Configure(val urlList: List<String>) : SheetState

        data class Loading(val taskKey: String, val job: Job) : SheetState

        data class Error(val action: Action, val throwable: Throwable) : SheetState
    }

    sealed interface SheetValue {
        data object Expanded : SheetValue

        data object Hidden : SheetValue
    }

    sealed interface Action {
        data object HideSheet : Action

        data class ShowSheet(val urlList: List<String>? = null) : Action

        data class ProceedWithURLs(val urlList: List<String>) : Action

        data object Reset : Action

        data class FetchPlaylist(
            val url: String,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class FetchFormats(
            val url: String,
            val audioOnly: Boolean,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class DownloadWithPreset(
            val urlList: List<String>,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data class RunCommand(
            val url: String,
            val template: CommandTemplate,
            val preferences: DownloadUtil.DownloadPreferences,
        ) : Action

        data object Cancel : Action

        /** 图片勾选（PreviewModel 已有设计，见 core/preview/PreviewModel）： */
        data class ToggleImageSelection(val index: Int) : Action

        data object SelectAllImages : Action

        data object DeselectAllImages : Action
    }

    private val mSelectionStateFlow: MutableStateFlow<SelectionState> =
        MutableStateFlow(SelectionState.Idle)
    private val mSheetStateFlow: MutableStateFlow<SheetState> =
        MutableStateFlow(SheetState.InputUrl)
    private val mSheetValueFlow: MutableStateFlow<SheetValue> = MutableStateFlow(SheetValue.Hidden)

    val selectionStateFlow = mSelectionStateFlow.asStateFlow()
    val sheetStateFlow = mSheetStateFlow.asStateFlow()
    val sheetValueFlow = mSheetValueFlow.asStateFlow()

    private val sheetState
        get() = sheetStateFlow.value

    fun postAction(action: Action) {
        with(action) {
            when (this) {
                is Action.ProceedWithURLs -> proceedWithUrls(this)
                is Action.FetchFormats -> fetchFormat(this)
                is Action.FetchPlaylist -> fetchPlaylist(this)
                is Action.DownloadWithPreset -> downloadWithPreset(urlList, preferences)
                is Action.RunCommand -> runCommand(url, template, preferences)
                is Action.ToggleImageSelection -> updatePreviewModel { it.toggleImage(index) }
                Action.SelectAllImages -> updatePreviewModel { it.selectAllImages() }
                Action.DeselectAllImages -> updatePreviewModel { it.deselectAllImages() }
                Action.HideSheet -> hideDialog()
                is Action.ShowSheet -> showDialog(this)
                Action.Cancel -> cancel()
                Action.Reset -> resetSelectionState()
            }
        }
    }

    /** 更新当前 FormatSelection 的 PreviewModel（图片勾选状态）。 */
    private fun updatePreviewModel(transform: (PreviewModel) -> PreviewModel) {
        val current = mSelectionStateFlow.value as? SelectionState.FormatSelection ?: return
        val preview = current.previewModel ?: return
        mSelectionStateFlow.update { current.copy(previewModel = transform(preview)) }
    }

    private fun proceedWithUrls(action: Action.ProceedWithURLs) {
        mSheetStateFlow.update { SheetState.Configure(action.urlList) }
    }

    /**
     * Stage-0 预览增强：probe 出的 VideoInfo → TideDL PreviewModel / SplitPlan。
     * - 路由不支持（UNSUPPORTED）时不增强，照常走 Seal 原流程（yt-dlp 通用解析
     *   可能仍能下，fallbackNote 已记日志）。
     * - 只有图库/混合帖才多跑一次 --dump-single-json 取原文抽图；普通视频
     *   只用 VideoInfo 做预览，避免重复大 dump。
     * - 任何一步失败都回落到纯 VideoInfo 的 FormatSelection，不阻塞下载。
     */
    private fun enrichFormatSelection(
        url: String,
        info: VideoInfo,
        preferences: DownloadUtil.DownloadPreferences,
        audioOnly: Boolean,
    ): SelectionState.FormatSelection {
        val route = tideDlBridge.route(url)
        if (route.kind == MediaKind.UNSUPPORTED) {
            Log.d(TAG, "路由不支持，跳过 TideDL 预览增强：$url reason=${route.reason}")
            return SelectionState.FormatSelection(info = info)
        }
        val rawJson =
            if (route.kind == MediaKind.GALLERY || route.kind == MediaKind.MIXED_POST) {
                DownloadUtil.fetchVideoInfoJsonFromUrl(url = url, preferences = preferences)
                    .getOrNull()
            } else {
                null
            }
        val (_, preview, splitPlan) =
            runCatching { tideDlBridge.buildPreview(route, info, rawJson) }
                .getOrElse {
                    Log.w(TAG, "TideDL 预览增强失败，回落纯 VideoInfo：$url", it)
                    return SelectionState.FormatSelection(info = info)
                }
        return SelectionState.FormatSelection(
            info = info,
            previewModel = preview,
            suggestedOutputPath = tideDlBridge.suggestedOutputPath(info, audioOnly),
            splitPlan = splitPlan,
        )
    }

    private fun fetchPlaylist(action: Action.FetchPlaylist) {
        val (url, preferences) = action

        val job =
            viewModelScope.launch(Dispatchers.IO) {
                DownloadUtil.getPlaylistOrVideoInfo(
                        playlistURL = url,
                        downloadPreferences = preferences,
                    )
                    .onSuccess { info ->
                        // 预览增强含阻塞 probe（图库/混合帖取原文 JSON），留在 IO 线程做。
                        val enriched =
                            if (info is VideoInfo) {
                                enrichFormatSelection(
                                    url = url,
                                    info = info,
                                    preferences = preferences,
                                    audioOnly = preferences.extractAudio,
                                )
                            } else {
                                null
                            }
                        withContext(Dispatchers.Main) {
                            when (info) {
                                is PlaylistResult -> {
                                    mSelectionStateFlow.update {
                                        SelectionState.PlaylistSelection(result = info)
                                    }
                                }

                                is VideoInfo -> {
                                    mSelectionStateFlow.update {
                                        enriched ?: SelectionState.FormatSelection(info = info)
                                    }
                                }
                            }
                            hideDialog()
                        }
                    }
                    .onFailure { th ->
                        mSheetStateFlow.update { SheetState.Error(action = action, throwable = th) }
                    }
            }
        mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchPlaylist_$url", job = job) }
    }

    private fun fetchFormat(action: Action.FetchFormats) {
        val (url, audioOnly, preferences) = action

        val job =
            viewModelScope.launch(Dispatchers.IO) {
                DownloadUtil.fetchVideoInfoFromUrl(
                        url = url,
                        preferences = preferences.copy(extractAudio = audioOnly),
                        taskKey = "FetchFormat_$url",
                    )
                    .onSuccess { info ->
                        // 预览增强含阻塞 probe（图库/混合帖取原文 JSON），留在 IO 线程做。
                        val enriched =
                            enrichFormatSelection(
                                url = url,
                                info = info,
                                preferences = preferences,
                                audioOnly = audioOnly,
                            )
                        withContext(Dispatchers.Main) {
                            mSelectionStateFlow.update { enriched }
                            hideDialog()
                        }
                    }
                    .onFailure { th ->
                        withContext(Dispatchers.Main) {
                            mSheetStateFlow.update { SheetState.Error(action, throwable = th) }
                        }
                    }
            }

        mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchFormat_$url", job = job) }
    }

    private fun downloadWithPreset(
        urlList: List<String>,
        preferences: DownloadUtil.DownloadPreferences,
    ) {
        // Stage-0 参数对照（仅对照，不执行）：入队前为每个链接生成 yt-dlp
        // 参数并做不变量校验、记日志；校验问题只记日志，不阻塞入队。
        // 命名建议同样只记日志（展示用）；实际下载仍用 yt-dlp -o 模板。
        // 执行、状态、进度、取消、落库仍全部走 Seal 的 DownloaderV2。
        val selection = mSelectionStateFlow.value as? SelectionState.FormatSelection
        viewModelScope.launch(Dispatchers.IO) {
            urlList.forEach { url ->
                val route = tideDlBridge.route(url)
                runCatching {
                    tideDlBridge.checkEnqueueArgs(
                        sourceUrl = route.normalizedUrl,
                        kind = route.kind,
                        preferences = preferences,
                        outputDir = App.videoDownloadDir,
                        outputTemplate = DownloadUtil.BASENAME,
                    )
                }.onFailure { Log.w(TAG, "TideDL 参数对照失败：$url", it) }
                selection?.info?.let { info ->
                    Log.d(
                        TAG,
                        "建议保存为：${tideDlBridge.suggestedOutputPath(info, preferences.extractAudio)}",
                    )
                }
                // 图片子任务：只认与当前链接匹配的拆分计划（多链接时防串）。
                val imageSubtask = selection?.splitPlan
                    ?.takeIf { it.parentUrl == route.normalizedUrl }
                    ?.subtasks?.firstOrNull { it.engine == EngineId.NATIVE_IMAGE }
                val adapter = schedulerAdapter
                // 纯图集：只下图片，不建 yt-dlp 视频任务（否则 yt-dlp 会把图帖当视频下）。
                if (route.kind == MediaKind.GALLERY && imageSubtask != null) {
                    if (adapter != null) {
                        enqueueImageSubtask(adapter, selection, imageSubtask)
                    } else {
                        Log.w(TAG, "图片子任务无调度器，跳过：$url")
                    }
                    return@forEach
                }
                // 阶段 1：经调度器入队（Room 为事实来源，去重命中返回既有任务）；
                // 适配器不可用/失败时回落 V2 直连，不阻塞下载。
                if (adapter != null) {
                    var enqueued = false
                    val task = adapter.buildDownloadTask(
                        route = route,
                        extractAudio = preferences.extractAudio,
                        selectedFormatId = preferences.formatIdString.ifBlank { null },
                        title = selection?.info?.title,
                        author = selection?.info?.uploader,
                        thumbnailUrl = selection?.info?.thumbnail,
                        postId = selection?.info?.id,
                        hasInfo = selection?.info != null,
                    )
                    val sealTask = Task(url = url, preferences = preferences)
                    val sealState = com.tidedl.app.download.Task.State(
                        com.tidedl.app.download.Task.DownloadState.Idle,
                        null,
                        com.tidedl.app.download.Task.ViewState(
                            url = url,
                            title = selection?.info?.title ?: url,
                        ),
                    )
                    adapter.enqueuePair(
                        task,
                        com.tidedl.app.download.TaskFactory.TaskWithState(sealTask, sealState),
                    ).onSuccess {
                        enqueued = true
                    }.onFailure {
                        Log.w(TAG, "调度器入队失败，回落 V2 直连：$url", it)
                        runCatching { downloader.enqueue(sealTask) }
                            .onSuccess { enqueued = true }
                            .onFailure { e ->
                                Log.e(TAG, "V2 直连入队也失败：$url", e)
                            }
                    }
                    // 2026-12-10 修复：两路入队都失败时给用户可见提示，
                    // 不要静默失败（之前只记日志，用户以为点了下载没反应）。
                    if (!enqueued) {
                        withContext(Dispatchers.Main) {
                            App.context.makeToast(R.string.tidedl_enqueue_failed)
                        }
                    }
                    // 混合帖：视频任务入队后，再入队图片子任务（同一组，失败单项可单独重试）。
                    if (imageSubtask != null) {
                        enqueueImageSubtask(adapter, selection, imageSubtask)
                    }
                } else {
                    downloader.enqueue(Task(url = url, preferences = preferences))
                }
            }
        }
        hideDialog()
    }

    /**
     * 图片子任务入队：按预览模型的当前勾选生成下载请求（未勾选的不下）。
     * 预览模型缺失（未做预览增强）或一张都没选时跳过，只记日志、不阻塞视频任务。
     */
    private suspend fun enqueueImageSubtask(
        adapter: TideDlSchedulerAdapter,
        selection: SelectionState.FormatSelection?,
        imageSubtask: DownloadTask,
    ) {
        val preview = selection?.previewModel
        if (preview == null) {
            Log.w(TAG, "图片子任务无预览模型，跳过：${imageSubtask.normalizedUrl}")
            return
        }
        val requests = tideDlBridge.buildImageRequests(
            preview,
            imageSubtask.postId,
            imageSubtask.siteId,
        )
        if (requests.isEmpty()) {
            Log.i(TAG, "图片子任务无已选图片，跳过：${imageSubtask.normalizedUrl}")
            return
        }
        adapter.enqueueImageTask(imageSubtask, requests).onFailure {
            Log.w(TAG, "图片子任务入队失败：${imageSubtask.normalizedUrl}", it)
        }
    }

    private fun runCommand(
        url: String,
        template: CommandTemplate,
        preferences: DownloadUtil.DownloadPreferences,
    ) {
        val task =
            Task(
                url = url,
                type = Task.TypeInfo.CustomCommand(template = template),
                preferences = preferences,
            )
        downloader.enqueue(task)
    }

    private fun hideDialog() {
        mSheetValueFlow.update { SheetValue.Hidden }
        when (sheetState) {
            is SheetState.Loading -> {
                cancel()
            }

            // Reset Configure when the sheet goes away (preset download or
            // dismissal); leaving it set made AppEntry bounce all later
            // navigation back to HOME. showDialog() sets the next state.
            is SheetState.Configure -> {
                mSheetStateFlow.update { SheetState.InputUrl }
            }

            else -> {}
        }
    }

    private fun showDialog(action: Action.ShowSheet) {
        val urlList = action.urlList
        if (!urlList.isNullOrEmpty()) {
            // Stage-0 入口路由：每个进弹窗的链接先过 LinkRouter，记 kind/site，
            // 供后续预览增强与参数对照使用；不支持的链接不拦截（yt-dlp 通用
            // 解析可能仍能下），只记日志。
            urlList.forEach { url ->
                val route = tideDlBridge.route(url)
                Log.d(
                    TAG,
                    "入口路由：$url -> kind=${route.kind} site=${route.site?.id} " +
                        "normalized=${route.normalizedUrl} reason=${route.reason}",
                )
            }
            mSheetStateFlow.update { SheetState.Configure(urlList) }
        } else {
            mSheetStateFlow.update { SheetState.InputUrl }
        }
        mSheetValueFlow.update { SheetValue.Expanded }
    }

    private fun cancel(): Boolean {
        return when (val state = sheetState) {
            is SheetState.Loading -> {
                val res = YoutubeDL.destroyProcessById(id = state.taskKey)
                if (res) {
                    state.job.cancel()
                }
                return res
            }
            else -> false
        }
    }

    private fun resetSelectionState() {
        mSelectionStateFlow.update { SelectionState.Idle }
    }
}
