package com.junkfood.seal.ui.page.downloadv2.configure

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.junkfood.seal.App
import com.junkfood.seal.database.objects.CommandTemplate
import com.junkfood.seal.download.DownloaderV2
import com.junkfood.seal.download.Task
import com.junkfood.seal.tidedl.TideDlBridge
import com.junkfood.seal.tidedl.TideDlSchedulerAdapter
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.PlaylistResult
import com.junkfood.seal.util.VideoInfo
import com.tidedl.core.engine.SplitPlan
import com.tidedl.core.preview.PreviewModel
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
         * splitPlan = 混合帖的拆分子任务计划（仅视频子任务可在阶段 0 入队，
         * 图片子任务尚无执行路径，见 STAGE0_REPORT）。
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
                Action.HideSheet -> hideDialog()
                is Action.ShowSheet -> showDialog(this)
                Action.Cancel -> cancel()
                Action.Reset -> resetSelectionState()
            }
        }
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
                // 阶段 1：经调度器入队（Room 为事实来源，去重命中返回既有任务）；
                // 适配器不可用/失败时回落 V2 直连，不阻塞下载。
                val adapter = schedulerAdapter
                if (adapter != null) {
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
                    val sealState = com.junkfood.seal.download.Task.State(
                        com.junkfood.seal.download.Task.DownloadState.Idle,
                        null,
                        com.junkfood.seal.download.Task.ViewState(
                            url = url,
                            title = selection?.info?.title ?: url,
                        ),
                    )
                    adapter.enqueuePair(
                        task,
                        com.junkfood.seal.download.TaskFactory.TaskWithState(sealTask, sealState),
                    ).onFailure {
                        Log.w(TAG, "调度器入队失败，回落 V2 直连：$url", it)
                        downloader.enqueue(sealTask)
                    }
                } else {
                    downloader.enqueue(Task(url = url, preferences = preferences))
                }
            }
        }
        hideDialog()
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
