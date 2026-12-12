package com.tidedl.app.ui.page.downloadv2.configure

import android.os.SystemClock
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
import com.tidedl.core.image.ImageEntryPolicy
import com.tidedl.core.router.RouteResult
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
            /** 延期/纯图片等需明示的提示文案；null 不展示。 */
            val notice: String? = null,
        ) : SelectionState {
            /** 纯图片帖：无视频格式但有图片，格式页只展示图片勾选+下载按钮。 */
            val imageOnly: Boolean
                get() = info.formats.isNullOrEmpty() &&
                    (previewModel?.images?.isNotEmpty() == true)
        }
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
            /** 用户明确选了「图片」下载类型：只下图片，不建视频任务。 */
            val imageOnly: Boolean = false,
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

        data object InvertImages : Action

        /** 纯图片帖在勾选页点「下载已选图片」。 */
        data object DownloadSelectedImages : Action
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
                is Action.DownloadWithPreset -> downloadWithPreset(urlList, preferences, imageOnly)
                is Action.RunCommand -> runCommand(url, template, preferences)
                is Action.ToggleImageSelection -> updatePreviewModel { it.toggleImage(index) }
                Action.SelectAllImages -> updatePreviewModel { it.selectAllImages() }
                Action.DeselectAllImages -> updatePreviewModel { it.deselectAllImages() }
                Action.InvertImages -> updatePreviewModel { it.invertImages() }
                Action.DownloadSelectedImages -> downloadSelectedImages()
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
     * - 原始 JSON 与 VideoInfo 同源于同一次 probe（第六轮），抽图
     *   不再二次跑 --dump-single-json。
     * - 任何一步失败都回落到纯 VideoInfo 的 FormatSelection，不阻塞下载。
     */
    private fun enrichFormatSelection(
        url: String,
        info: VideoInfo,
        rawJson: String?,
        audioOnly: Boolean,
    ): SelectionState.FormatSelection {
        val route = tideDlBridge.route(url)
        if (route.kind == MediaKind.UNSUPPORTED) {
            Log.d(TAG, "路由不支持，跳过 TideDL 预览增强：$url reason=${route.reason}")
            return SelectionState.FormatSelection(info = info)
        }
        // 第六轮：rawJson 与 info 同源（同一次 probe），不再为抽图
        // 二次跑 --dump-single-json。普通视频也带着原文无妨，
        // buildPreview 只在图集/混合帖时用它抽图。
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
            notice = tideDlBridge.deferredNotice(route)?.let {
                App.context.getString(
                    R.string.tidedl_detected_deferred,
                    it.siteDisplayName,
                )
            },
        )
    }

    /**
     * probe 失败后的图片兜底（第五轮断头路修复）：直链图片直接成图；
     * 图集/混合帖再用 --dump-single-json 原文提取图片。提取到图片返回
     * 纯图片 FormatSelection，否则 null（调用方展示原错误/延期提示）。
     * 必须在 IO 线程调用（含阻塞 probe）。
     */
    private fun imageFallbackSelection(
        url: String,
        preferences: DownloadUtil.DownloadPreferences,
    ): SelectionState.FormatSelection? {
        val route = tideDlBridge.route(url)
        val hint = tideDlBridge.imageHint(route).hint
        if (hint == ImageEntryPolicy.Hint.DIRECT_IMAGE) {
            val (_, preview, splitPlan) = tideDlBridge.buildImageOnlyPreview(route, null)
            if (preview.images.isEmpty()) return null
            return SelectionState.FormatSelection(
                info = VideoInfo(
                    id = route.postId ?: "",
                    title = preview.title ?: "",
                    formats = emptyList(),
                    thumbnail = preview.images.firstOrNull()?.url,
                    webpageUrl = route.normalizedUrl,
                    originalUrl = route.normalizedUrl,
                ),
                previewModel = preview,
                splitPlan = splitPlan,
                notice = App.context.getString(R.string.tidedl_image_only_note),
            )
        }
        if (hint != ImageEntryPolicy.Hint.GALLERY && hint != ImageEntryPolicy.Hint.MIXED_POST) {
            return null
        }
        val rawJson = DownloadUtil.fetchVideoInfoJsonFromUrl(url = url, preferences = preferences)
            .getOrNull() ?: return null
        val (_, preview, splitPlan) = runCatching {
            tideDlBridge.buildImageOnlyPreview(route, rawJson)
        }.getOrElse {
            Log.w(TAG, "图片兜底提取失败：$url", it)
            return null
        }
        if (preview.images.isEmpty()) return null
        return SelectionState.FormatSelection(
            info = VideoInfo(
                id = route.postId ?: "",
                title = preview.title ?: "",
                formats = emptyList(),
                thumbnail = preview.coverUrl ?: preview.images.firstOrNull()?.url,
                uploader = preview.author,
                webpageUrl = route.normalizedUrl,
                originalUrl = route.normalizedUrl,
            ),
            previewModel = preview,
            splitPlan = splitPlan,
            notice = App.context.getString(R.string.tidedl_image_only_note),
        )
    }

    /** 延期站点错误：文案如实说明 M2 支持，而不是通用解析失败。 */
    private fun deferredError(route: RouteResult, action: Action): SheetState.Error? {
        val notice = tideDlBridge.deferredNotice(route) ?: return null
        if (route.kind != MediaKind.GALLERY) return null
        return SheetState.Error(
            action = action,
            throwable = IllegalStateException(
                App.context.getString(R.string.tidedl_detected_deferred, notice.siteDisplayName)
            ),
        )
    }

    private fun fetchPlaylist(action: Action.FetchPlaylist) {
        val (url, preferences) = action

        val job =
            viewModelScope.launch(Dispatchers.IO) {
                DownloadUtil.getPlaylistOrVideoInfoWithJson(
                        playlistURL = url,
                        downloadPreferences = preferences,
                    )
                    .onSuccess { (info, rawJson) ->
                        val enriched =
                            if (info is VideoInfo) {
                                enrichFormatSelection(
                                    url = url,
                                    info = info,
                                    rawJson = rawJson,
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
                        val fallback = imageFallbackSelection(url, preferences)
                        withContext(Dispatchers.Main) {
                            if (fallback != null) {
                                mSelectionStateFlow.update { fallback }
                                hideDialog()
                            } else {
                                mSheetStateFlow.update {
                                    deferredError(tideDlBridge.route(url), action)
                                        ?: SheetState.Error(action = action, throwable = th)
                                }
                            }
                        }
                    }
            }
        mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchPlaylist_$url", job = job) }
    }

    private fun fetchFormat(action: Action.FetchFormats) {
        val clickedAt = SystemClock.elapsedRealtime()
        val (url, audioOnly, preferences) = action
        // 直链图片不用 yt-dlp probe；延期图集直接如实提示，不假装解析。
        val route = tideDlBridge.route(url)
        if (tideDlBridge.imageHint(route).hint == ImageEntryPolicy.Hint.DIRECT_IMAGE) {
            val job = viewModelScope.launch(Dispatchers.IO) {
                val fallback = imageFallbackSelection(url, preferences)
                withContext(Dispatchers.Main) {
                    if (fallback != null) {
                        mSelectionStateFlow.update { fallback }
                        hideDialog()
                    } else {
                        mSheetStateFlow.update {
                            SheetState.Error(
                                action,
                                IllegalStateException(
                                    App.context.getString(R.string.tidedl_no_images_found)
                                ),
                            )
                        }
                    }
                }
            }
            mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchFormat_$url", job = job) }
            return
        }
        deferredError(route, action)?.let {
            mSheetStateFlow.update { it }
            return
        }

        val job =
            viewModelScope.launch(Dispatchers.IO) {
                DownloadUtil.probeVideoInfo(
                        url = url,
                        preferences = preferences.copy(extractAudio = audioOnly),
                        taskKey = "FetchFormat_$url",
                    )
                    .onSuccess { outcome ->
                        val enriched =
                            enrichFormatSelection(
                                url = url,
                                info = outcome.info,
                                rawJson = outcome.rawJson,
                                audioOnly = audioOnly,
                            )
                        Log.i(
                            DownloadUtil.PERF_TAG,
                            "fetchFormat click->formatPage url=$url took " +
                                "${SystemClock.elapsedRealtime() - clickedAt}ms",
                        )
                        withContext(Dispatchers.Main) {
                            mSelectionStateFlow.update { enriched }
                            hideDialog()
                        }
                    }
                    .onFailure { th ->
                        // 纯图片帖 probe 失败不再是断头路：先试图片提取兜底。
                        val fallback = imageFallbackSelection(url, preferences)
                        withContext(Dispatchers.Main) {
                            if (fallback != null) {
                                mSelectionStateFlow.update { fallback }
                                hideDialog()
                            } else {
                                mSheetStateFlow.update {
                                    deferredError(tideDlBridge.route(url), action)
                                        ?: SheetState.Error(action, throwable = th)
                                }
                            }
                        }
                    }
            }

        mSheetStateFlow.update { SheetState.Loading(taskKey = "FetchFormat_$url", job = job) }
    }

    private suspend fun toastOnMain(message: String) {
        withContext(Dispatchers.Main) { App.context.makeToast(message) }
    }

    private suspend fun toastOnMain(resId: Int) {
        withContext(Dispatchers.Main) { App.context.makeToast(resId) }
    }

    /**
     * 预设下载前解析预览（第五轮）：混合帖/图集/图片类型在没有现成预览时
     * 先 probe 提取图片，不再静默丢图。返回 (selection, probeFailed)。
     * 必须在 IO 线程调用。
     */
    private fun resolvePresetSelection(
        url: String,
        route: RouteResult,
        preferences: DownloadUtil.DownloadPreferences,
        existing: SelectionState.FormatSelection?,
    ): Pair<SelectionState.FormatSelection?, Boolean> {
        val matching = existing?.takeIf {
            it.splitPlan?.parentUrl == route.normalizedUrl ||
                it.previewModel?.sourceUrl == route.normalizedUrl
        }
        if (matching != null) return matching to false
        if (tideDlBridge.imageHint(route).hint == ImageEntryPolicy.Hint.DIRECT_IMAGE) {
            return imageFallbackSelection(url, preferences) to false
        }
        val outcome = DownloadUtil.probeVideoInfo(url = url, preferences = preferences)
            .getOrNull()
        if (outcome != null) {
            return enrichFormatSelection(
                url = url,
                info = outcome.info,
                rawJson = outcome.rawJson,
                audioOnly = preferences.extractAudio,
            ) to false
        }
        // probe 失败：图片兜底（纯图片帖常见）；兜底也无图才算 probeFailed。
        val fallback = imageFallbackSelection(url, preferences)
        return fallback to (fallback == null)
    }

    /** 纯图片勾选页的「下载已选图片」。 */
    private fun downloadSelectedImages() {
        val selection = mSelectionStateFlow.value as? SelectionState.FormatSelection ?: return
        val adapter = schedulerAdapter
        val imageSubtask = selection.splitPlan?.subtasks
            ?.firstOrNull { it.engine == EngineId.NATIVE_IMAGE }
        if (adapter == null || imageSubtask == null ||
            (selection.previewModel?.selectedImageCount ?: 0) == 0
        ) {
            viewModelScope.launch { toastOnMain(R.string.tidedl_no_images_found) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = enqueueImageSubtask(adapter, selection, imageSubtask)
            if (!ok) toastOnMain(R.string.tidedl_enqueue_failed)
        }
        resetSelectionState()
        hideDialog()
    }

    private fun downloadWithPreset(
        urlList: List<String>,
        preferences: DownloadUtil.DownloadPreferences,
        imageOnly: Boolean = false,
    ) {
        val existingSelection = mSelectionStateFlow.value as? SelectionState.FormatSelection
        val clickedAt = SystemClock.elapsedRealtime()
        // 第六轮即时反馈：混合帖/图集预设下载要先 probe 才能入队，
        // 旧流程点完弹窗消失、任务卡迟迟不出现，像没反应。需要
        // probe 时点击当下就 toast 明示正在解析；普通视频入队即时
        // 出现任务卡，不额外打扰。
        val needsProbe = urlList.any { url ->
            val route = tideDlBridge.route(url)
            ImageEntryPolicy.presetPlan(
                route = route,
                hasMatchingPreview = existingSelection?.let {
                    it.splitPlan?.parentUrl == route.normalizedUrl ||
                        it.previewModel?.sourceUrl == route.normalizedUrl
                } == true,
                imageOnly = imageOnly,
            ) == ImageEntryPolicy.PresetPlan.PROBE_THEN_DOWNLOAD
        }
        if (needsProbe) {
            viewModelScope.launch(Dispatchers.Main) {
                App.context.makeToast(R.string.tidedl_resolving_link)
            }
        }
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

                val plan = ImageEntryPolicy.presetPlan(
                    route = route,
                    hasMatchingPreview = existingSelection?.let {
                        it.splitPlan?.parentUrl == route.normalizedUrl ||
                            it.previewModel?.sourceUrl == route.normalizedUrl
                    } == true,
                    imageOnly = imageOnly,
                )

                // 延期站点：纯图集/图片类型只提示不建任务；混合帖视频照下、
                // 图片部分明示延期，不静默丢图也不假装支持。
                if (plan == ImageEntryPolicy.PresetPlan.DEFERRED_NOTICE) {
                    val notice = tideDlBridge.deferredNotice(route)
                    if (notice != null) {
                        toastOnMain(
                            App.context.getString(
                                R.string.tidedl_detected_deferred,
                                notice.siteDisplayName,
                            )
                        )
                    }
                    if (route.kind == MediaKind.GALLERY || imageOnly) return@forEach
                }

                val needsResolve = plan == ImageEntryPolicy.PresetPlan.PROBE_THEN_DOWNLOAD ||
                    plan == ImageEntryPolicy.PresetPlan.DIRECT_IMAGE_ONLY ||
                    plan == ImageEntryPolicy.PresetPlan.USE_PREVIEW
                val (selection, probeFailed) = if (needsResolve) {
                    resolvePresetSelection(url, route, preferences, existingSelection)
                } else {
                    existingSelection?.takeIf {
                        it.previewModel?.sourceUrl == route.normalizedUrl
                    } to false
                }
                val imageSubtask = selection?.splitPlan
                    ?.takeIf { it.parentUrl == route.normalizedUrl }
                    ?.subtasks?.firstOrNull { it.engine == EngineId.NATIVE_IMAGE }
                val adapter = schedulerAdapter

                // 纯图集 / 直链图片 / 用户选图片类型：只下图片。
                if (imageOnly || route.kind == MediaKind.GALLERY ||
                    plan == ImageEntryPolicy.PresetPlan.DIRECT_IMAGE_ONLY
                ) {
                    if (adapter != null && imageSubtask != null && selection != null) {
                        val ok = enqueueImageSubtask(adapter, selection, imageSubtask)
                        if (!ok) toastOnMain(R.string.tidedl_no_images_found)
                    } else {
                        Log.w(TAG, "图片任务无调度器或无图片：$url plan=$plan")
                        toastOnMain(R.string.tidedl_no_images_found)
                    }
                    return@forEach
                }

                // 混合帖图片识别失败：视频照下，但明示图片没下、去哪重试。
                if (probeFailed && route.kind == MediaKind.MIXED_POST) {
                    toastOnMain(R.string.tidedl_images_probe_failed)
                }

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
                    // 第六轮：预设 probe 已拿到 VideoInfo 时直接以
                    // ReadyWithInfo 入队，跳过入队后 fetchInfo 的
                    // 又一次 probe（旧流程同一链接跑三次 dump）。
                    // 无格式（纯图片兜底等）保持 Idle，语义不变。
                    val probedInfo = selection?.info
                        ?.takeIf { !it.formats.isNullOrEmpty() }
                    val sealState = if (probedInfo != null) {
                        com.tidedl.app.download.Task.State(
                            com.tidedl.app.download.Task.DownloadState.ReadyWithInfo,
                            probedInfo,
                            com.tidedl.app.download.Task.ViewState.fromVideoInfo(probedInfo),
                        )
                    } else {
                        com.tidedl.app.download.Task.State(
                            com.tidedl.app.download.Task.DownloadState.Idle,
                            null,
                            com.tidedl.app.download.Task.ViewState(
                                url = url,
                                title = selection?.info?.title ?: url,
                            ),
                        )
                    }
                    adapter.enqueuePair(
                        task,
                        com.tidedl.app.download.TaskFactory.TaskWithState(sealTask, sealState),
                    ).onSuccess {
                        enqueued = true
                    }.onFailure {
                        Log.w(TAG, "调度器入队失败，回落 V2 直连：$url", it)
                        runCatching { downloader.enqueue(sealTask) }
                            .onSuccess { enqueued = true }
                            .onFailure { e -> Log.e(TAG, "V2 直连入队也失败：$url", e) }
                    }
                    if (!enqueued) toastOnMain(R.string.tidedl_enqueue_failed)
                    Log.i(
                        DownloadUtil.PERF_TAG,
                        "preset click->enqueue url=$url took " +
                            "${SystemClock.elapsedRealtime() - clickedAt}ms",
                    )
                    // 混合帖：视频入队后图片子任务同组入队（预设已 probe，
                    // 不再因为没进格式页就丢图）。
                    if (imageSubtask != null && selection != null) {
                        enqueueImageSubtask(adapter, selection, imageSubtask)
                    }
                } else {
                    downloader.enqueue(Task(url = url, preferences = preferences))
                    if (imageSubtask != null) {
                        Log.w(TAG, "图片子任务无调度器，跳过：$url")
                    }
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
    ): Boolean {
        val preview = selection?.previewModel
        if (preview == null) {
            Log.w(TAG, "图片子任务无预览模型，跳过：${imageSubtask.normalizedUrl}")
            return false
        }
        val requests = tideDlBridge.buildImageRequests(
            preview,
            imageSubtask.postId,
            imageSubtask.siteId,
        )
        if (requests.isEmpty()) {
            Log.i(TAG, "图片子任务无已选图片，跳过：${imageSubtask.normalizedUrl}")
            return false
        }
        return adapter.enqueueImageTask(imageSubtask, requests)
            .onFailure { Log.w(TAG, "图片子任务入队失败：${imageSubtask.normalizedUrl}", it) }
            .isSuccess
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
