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
import com.tidedl.app.tidedl.FailedLinkStore
import com.tidedl.app.tidedl.SiteGalleryPreview
import com.tidedl.app.tidedl.TideDlBridge
import com.tidedl.app.tidedl.TideDlSchedulerAdapter
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.PlaylistResult
import com.tidedl.app.util.VideoInfo
import com.tidedl.app.util.makeToast
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.SplitPlan
import com.tidedl.core.image.GalleryErrorKind
import com.tidedl.core.image.ImageEntryPolicy
import com.tidedl.core.image.UnsupportedGalleryNotice
import com.tidedl.core.router.RouteResult
import com.tidedl.core.preview.PreviewModel
import com.tidedl.core.queue.DownloadCandidate
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.DuplicateDecision
import com.tidedl.core.queue.QuickDownloadPolicy
import com.tidedl.core.queue.QuickPlan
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
            /** 用户已在重复提示中确认「仍要下载」，跳过重复检查。 */
            val forceDuplicate: Boolean = false,
        ) : Action

        /**
         * 快速下载（第七轮，借鉴 YTDLnis 设计思路）：跳过 probe 立即入队。
         * 混合帖视频先入队、图片后台提取；纯图片/图集后台抽图后入队；
         * 播放列表回落预设解析。详见 core QuickDownloadPolicy。
         */
        data class DownloadQuick(
            val urlList: List<String>,
            val preferences: DownloadUtil.DownloadPreferences,
            val imageOnly: Boolean = false,
            val forceDuplicate: Boolean = false,
        ) : Action

        /** 重复提示：用户确认仍要下载 / 保留现有。 */
        data object ConfirmDuplicate : Action

        data object DismissDuplicate : Action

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

    /** 重复下载提示（第七轮）：pending 为确认后要执行的入队动作。 */
    data class DuplicatePrompt(
        val url: String,
        val title: String?,
        val active: Boolean,
        val pendingAction: Action,
    )

    private val mDuplicatePromptFlow = MutableStateFlow<DuplicatePrompt?>(null)
    val duplicatePromptFlow = mDuplicatePromptFlow.asStateFlow()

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
                is Action.DownloadWithPreset ->
                    downloadWithPreset(urlList, preferences, imageOnly, forceDuplicate)
                is Action.DownloadQuick ->
                    downloadQuick(urlList, preferences, imageOnly, forceDuplicate)
                Action.ConfirmDuplicate -> confirmDuplicate()
                Action.DismissDuplicate -> mDuplicatePromptFlow.update { null }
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
            notice = tideDlBridge.deferredNotice(route)?.let { deferredMessage(it) },
        )
    }

    /**
     * 延期提示文案（alpha.15）：Pixiv/Danbooru 单作品已支持，延期
     * 只剩作者页/标签/pool 等批量页，文案如实区分；整站延期站点
     * （DeviantArt 等）保留 M2 文案。
     */
    private fun deferredMessage(notice: UnsupportedGalleryNotice): String =
        App.context.getString(
            if (notice.siteId in setOf("pixiv", "danbooru")) {
                R.string.tidedl_gallery_batch_deferred
            } else {
                R.string.tidedl_detected_deferred
            },
            notice.siteDisplayName,
        )

    /** 原生图集失败文案：按 core GalleryErrorKind 映射字符串资源。 */
    private fun galleryFailureMessage(result: SiteGalleryPreview.Failure): String {
        val siteName = result.site.displayName
        return when (result.failure.kind) {
            GalleryErrorKind.LOGIN_REQUIRED ->
                App.context.getString(R.string.tidedl_gallery_login_required, siteName)
            GalleryErrorKind.NOT_FOUND_OR_DELETED ->
                App.context.getString(R.string.tidedl_gallery_not_found, siteName)
            GalleryErrorKind.UGOIRA_UNSUPPORTED ->
                App.context.getString(R.string.tidedl_gallery_ugoira_unsupported)
            GalleryErrorKind.UNSUPPORTED_MEDIA ->
                App.context.getString(R.string.tidedl_gallery_unsupported_media)
            GalleryErrorKind.API_CHANGED ->
                App.context.getString(R.string.tidedl_gallery_api_changed, siteName)
            GalleryErrorKind.NETWORK ->
                App.context.getString(R.string.tidedl_gallery_network_failed)
        }
    }

    /**
     * 原生图集选择（alpha.15）：Pixiv 单作品/Danbooru 单帖走站点
     * ajax，不经 yt-dlp。返回 (selection, failure)：非图集站点
     * 两者皆 null；失败时 selection 为 null、failure 带分类。
     * 必须在 IO 线程调用（含阻塞 ajax）。
     */
    private fun siteGallerySelection(
        route: RouteResult,
    ): Pair<SelectionState.FormatSelection?, SiteGalleryPreview.Failure?> =
        when (val result = tideDlBridge.fetchSiteGalleryPreview(route)) {
            is SiteGalleryPreview.Success -> SelectionState.FormatSelection(
                info = VideoInfo(
                    id = result.work.postId,
                    title = result.work.title,
                    formats = emptyList(),
                    thumbnail = result.preview.coverUrl,
                    uploader = result.work.author,
                    webpageUrl = result.preview.sourceUrl,
                    originalUrl = result.preview.sourceUrl,
                ),
                previewModel = result.preview,
                splitPlan = result.splitPlan,
                notice = App.context.getString(R.string.tidedl_image_only_note),
            ) to null
            is SiteGalleryPreview.Failure -> null to result
            SiteGalleryPreview.NotSiteGallery -> null to null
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
        // alpha.15 原生图集：先站点 ajax，不跑 yt-dlp dump；
        // ajax 失败返回 null，调用方展示原错误（分类记日志）。
        if (tideDlBridge.isSiteGallery(route)) {
            val (selection, failure) = siteGallerySelection(route)
            if (failure != null) {
                Log.w(
                    TAG,
                    "原生图集兜底失败：$url ${failure.failure.kind} " +
                        failure.failure.message,
                )
            }
            return selection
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
                deferredMessage(notice)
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
                        if (fallback == null) {
                            recordFailedLink(
                                url, tideDlBridge.route(url), th.message, "fetch-playlist",
                            )
                        }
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
        // alpha.15 原生图集：Pixiv 单作品/Danbooru 单帖排在 yt-dlp
        // 前短路，走站点 ajax；失败按分类文案报错并保存失败链接。
        if (tideDlBridge.isSiteGallery(route)) {
            val job = viewModelScope.launch(Dispatchers.IO) {
                val (selection, failure) = siteGallerySelection(route)
                if (selection == null && failure != null) {
                    recordFailedLink(
                        url, route,
                        "gallery ${failure.failure.kind}: ${failure.failure.message}",
                        "fetch-format-gallery",
                    )
                }
                withContext(Dispatchers.Main) {
                    if (selection != null) {
                        mSelectionStateFlow.update { selection }
                        hideDialog()
                    } else {
                        mSheetStateFlow.update {
                            SheetState.Error(
                                action,
                                IllegalStateException(
                                    failure?.let { galleryFailureMessage(it) }
                                        ?: App.context.getString(
                                            R.string.tidedl_no_images_found
                                        )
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
                        if (fallback == null) {
                            recordFailedLink(
                                url, tideDlBridge.route(url), th.message, "fetch-format",
                            )
                        }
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
        // alpha.15 原生图集：排在 yt-dlp probe 前短路走站点 ajax；
        // 失败保存失败链接并按分类 toast，返回 probeFailed=true
        // 让调用方走既有失败路径（不建注定失败的视频任务）。
        if (tideDlBridge.isSiteGallery(route)) {
            val (selection, failure) = siteGallerySelection(route)
            if (selection != null) return selection to false
            if (failure != null) {
                recordFailedLink(
                    url, route,
                    "gallery ${failure.failure.kind}: ${failure.failure.message}",
                    "preset-gallery",
                )
                viewModelScope.launch(Dispatchers.Main) {
                    App.context.makeToast(galleryFailureMessage(failure))
                }
            }
            return null to true
        }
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


    // ------------------------------------------------------------------
    // 第七轮：重复检查 / 失败保存 / 快速下载
    // ------------------------------------------------------------------

    private fun candidateFor(
        route: RouteResult,
        preferences: DownloadUtil.DownloadPreferences,
        imageOnly: Boolean,
    ): DownloadCandidate {
        val imageTask = imageOnly || route.kind == MediaKind.GALLERY
        return DownloadCandidate(
            normalizedUrl = route.normalizedUrl,
            siteId = route.site?.id,
            postId = route.postId,
            engine = if (imageTask) EngineId.NATIVE_IMAGE else EngineId.YTDLP,
            type = when {
                imageTask -> MediaKind.GALLERY
                preferences.extractAudio -> MediaKind.AUDIO
                else -> route.kind
            },
            selectedFormatId = preferences.formatIdString.ifBlank { null },
        )
    }

    /**
     * 入队前重复检查。命中时设置提示并返回 true（调用方跳过本链接，
     * 等用户确认）；无调度器/检查失败时放行（不因检查本身阻塞下载，
     * 适配器入队去重仍兜底）。
     */
    private suspend fun promptIfDuplicate(
        url: String,
        route: RouteResult,
        preferences: DownloadUtil.DownloadPreferences,
        imageOnly: Boolean,
        pendingAction: Action,
    ): Boolean {
        val adapter = schedulerAdapter ?: return false
        val (decision, match) = runCatching {
            adapter.duplicateCheck(candidateFor(route, preferences, imageOnly))
        }.getOrElse {
            Log.w(TAG, "重复检查失败，放行：$url", it)
            return false
        }
        if (decision == DuplicateDecision.ALLOW) return false
        mDuplicatePromptFlow.update {
            DuplicatePrompt(
                url = url,
                title = match?.title,
                active = decision == DuplicateDecision.PROMPT_ACTIVE,
                pendingAction = pendingAction,
            )
        }
        return true
    }

    private fun confirmDuplicate() {
        val prompt = mDuplicatePromptFlow.value ?: return
        mDuplicatePromptFlow.update { null }
        if (prompt.active) {
            // 已在队列：保留现有任务，不重复入队。
            viewModelScope.launch(Dispatchers.Main) {
                App.context.makeToast(R.string.tidedl_duplicate_keep_existing)
            }
            return
        }
        when (val pending = prompt.pendingAction) {
            is Action.DownloadWithPreset ->
                downloadWithPreset(
                    pending.urlList, pending.preferences, pending.imageOnly,
                    forceDuplicate = true,
                )
            is Action.DownloadQuick ->
                downloadQuick(
                    pending.urlList, pending.preferences, pending.imageOnly,
                    forceDuplicate = true,
                )
            else -> postAction(pending)
        }
    }

    /** 失败链接保存（清洗与去重在 FailedLinkStore/core 内完成）。 */
    private fun recordFailedLink(
        url: String,
        route: RouteResult,
        reason: String?,
        source: String,
        title: String? = null,
    ) {
        runCatching {
            FailedLinkStore.record(
                url = url,
                normalizedUrl = route.normalizedUrl,
                reason = reason,
                title = title,
                source = source,
            )
        }.onFailure { Log.w(TAG, "保存失败链接失败：$url", it) }
    }

    /**
     * 快速下载：不等 probe，点击即入队。
     * - 视频/音频/未知站：立即以 Idle 入队，fetchInfo 在任务内后台跑，
     *   失败会进失败链接列表并通知，错误可定位到任务卡与失败列表。
     * - 混合帖：视频立即入队，图片后台 probe 提取后同组入队，不静默丢图；
     *   后台提取失败则保存失败链接并 toast 明示。
     * - 纯图片/图集：后台抽图后入队（点击当下 toast 说明），不建注定
     *   失败的视频任务；直链图片直接下原图。
     * - 播放列表：回落预设解析（快速模式不猜播放列表结构）。
     * - 延期图集：如实提示并保存链接，不建任务。
     */
    private fun downloadQuick(
        urlList: List<String>,
        preferences: DownloadUtil.DownloadPreferences,
        imageOnly: Boolean = false,
        forceDuplicate: Boolean = false,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            urlList.forEach { url ->
                val route = tideDlBridge.route(url)
                val hint = tideDlBridge.imageHint(route).hint
                val deferred = tideDlBridge.deferredNotice(route) != null
                val plan = QuickDownloadPolicy.plan(
                    kind = route.kind,
                    imageOnly = imageOnly,
                    isDirectImage = hint == ImageEntryPolicy.Hint.DIRECT_IMAGE,
                    isDeferredGallery = deferred,
                )
                if (!forceDuplicate && promptIfDuplicate(
                        url, route, preferences, imageOnly,
                        Action.DownloadQuick(listOf(url), preferences, imageOnly),
                    )
                ) {
                    return@forEach
                }
                if (forceDuplicate) {
                    schedulerAdapter?.clearCompletedDuplicates(
                        candidateFor(route, preferences, imageOnly)
                    )
                }
                when (plan) {
                    QuickPlan.DEFERRED_NOTICE -> {
                        val notice = tideDlBridge.deferredNotice(route)
                        if (notice != null) {
                            toastOnMain(
                                deferredMessage(notice)
                            )
                        }
                        recordFailedLink(url, route, "deferred gallery (M2)", "quick")
                    }
                    QuickPlan.FALLBACK_PRESET -> {
                        downloadWithPreset(
                            listOf(url), preferences, imageOnly,
                            forceDuplicate = true,
                        )
                    }
                    QuickPlan.DIRECT_IMAGE -> {
                        val selection = imageFallbackSelection(url, preferences)
                        val subtask = selection?.splitPlan?.subtasks
                            ?.firstOrNull { it.engine == EngineId.NATIVE_IMAGE }
                        val adapter = schedulerAdapter
                        if (adapter != null && selection != null && subtask != null &&
                            enqueueImageSubtask(adapter, selection, subtask, preferences.scheduledAtMillis)
                        ) {
                            FailedLinkStore.clearFor(route.normalizedUrl)
                            toastOnMain(R.string.tidedl_quick_queued)
                        } else {
                            recordFailedLink(url, route, "no images found", "quick")
                            toastOnMain(R.string.tidedl_no_images_found)
                        }
                    }
                    QuickPlan.BACKGROUND_IMAGE_EXTRACTION -> {
                        toastOnMain(R.string.tidedl_quick_image_background)
                        launch(Dispatchers.IO) {
                            val (selection, probeFailed) = resolvePresetSelection(
                                url, route, preferences, null,
                            )
                            val subtask = selection?.splitPlan?.subtasks
                                ?.firstOrNull { it.engine == EngineId.NATIVE_IMAGE }
                            val adapter = schedulerAdapter
                            if (!probeFailed && adapter != null && selection != null &&
                                subtask != null &&
                                enqueueImageSubtask(adapter, selection, subtask, preferences.scheduledAtMillis)
                            ) {
                                FailedLinkStore.clearFor(route.normalizedUrl)
                            } else {
                                recordFailedLink(
                                    url, route, "image extraction failed", "quick-images",
                                )
                                toastOnMain(R.string.tidedl_failed_saved)
                            }
                        }
                    }
                    QuickPlan.ENQUEUE_VIDEO,
                    QuickPlan.ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES -> {
                        if (deferred && route.kind == MediaKind.MIXED_POST) {
                            // 延期混合帖：视频照下，图片延期明示。
                            val notice = tideDlBridge.deferredNotice(route)
                            if (notice != null) {
                                toastOnMain(
                                    deferredMessage(notice)
                                )
                            }
                        }
                        val enqueued = enqueueQuickVideo(url, route, preferences)
                        if (enqueued) {
                            FailedLinkStore.clearFor(route.normalizedUrl)
                            toastOnMain(
                                if (plan == QuickPlan.ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES) {
                                    R.string.tidedl_quick_images_background
                                } else {
                                    R.string.tidedl_quick_queued
                                }
                            )
                        } else {
                            recordFailedLink(url, route, "enqueue failed", "quick")
                            toastOnMain(R.string.tidedl_enqueue_failed)
                        }
                        if (enqueued &&
                            plan == QuickPlan.ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES
                        ) {
                            launch(Dispatchers.IO) {
                                val (selection, probeFailed) = resolvePresetSelection(
                                    url, route, preferences, null,
                                )
                                val subtask = selection?.splitPlan?.subtasks
                                    ?.firstOrNull { it.engine == EngineId.NATIVE_IMAGE }
                                val adapter = schedulerAdapter
                                val ok = !probeFailed && adapter != null &&
                                    selection != null && subtask != null &&
                                    enqueueImageSubtask(adapter, selection, subtask, preferences.scheduledAtMillis)
                                if (!ok) {
                                    recordFailedLink(
                                        url, route,
                                        "background image extraction failed",
                                        "quick-images",
                                    )
                                    toastOnMain(R.string.tidedl_images_probe_failed)
                                }
                            }
                        }
                    }
                }
            }
        }
        hideDialog()
    }

    /** 快速视频入队：Idle 状态进调度器，fetchInfo 在任务内后台完成。 */
    private suspend fun enqueueQuickVideo(
        url: String,
        route: RouteResult,
        preferences: DownloadUtil.DownloadPreferences,
    ): Boolean {
        val sealTask = Task(url = url, preferences = preferences)
        val sealState = com.tidedl.app.download.Task.State(
            com.tidedl.app.download.Task.DownloadState.Idle,
            null,
            com.tidedl.app.download.Task.ViewState(url = url, title = url),
        )
        val adapter = schedulerAdapter
        if (adapter == null) {
            return runCatching { downloader.enqueue(sealTask) }.isSuccess
        }
        val task = adapter.buildDownloadTask(
            route = route,
            extractAudio = preferences.extractAudio,
            selectedFormatId = preferences.formatIdString.ifBlank { null },
            title = preferences.newTitle.ifBlank { null },
            author = null,
            thumbnailUrl = null,
            postId = route.postId,
            hasInfo = false,
            customFileStem = preferences.newTitle.ifBlank { null },
        )
        var enqueued = false
        adapter.enqueuePair(
            task,
            com.tidedl.app.download.TaskFactory.TaskWithState(sealTask, sealState),
        ).onSuccess { enqueued = true }
            .onFailure {
                Log.w(TAG, "快速下载入队失败，回落 V2 直连：$url", it)
                enqueued = runCatching { downloader.enqueue(sealTask) }.isSuccess
            }
        return enqueued
    }

    private fun downloadWithPreset(
        urlList: List<String>,
        preferences: DownloadUtil.DownloadPreferences,
        imageOnly: Boolean = false,
        forceDuplicate: Boolean = false,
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
                // 第七轮重复检查：已下载/已在队列先提示，不无声重复下；
                // 不同格式/音频版/图片版不互拦（口径见 core DuplicatePolicy）。
                if (!forceDuplicate && promptIfDuplicate(
                        url, route, preferences, imageOnly,
                        Action.DownloadWithPreset(listOf(url), preferences, imageOnly),
                    )
                ) {
                    return@forEach
                }
                if (forceDuplicate) {
                    schedulerAdapter?.clearCompletedDuplicates(
                        candidateFor(route, preferences, imageOnly)
                    )
                }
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
                            deferredMessage(notice)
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
                        val ok = enqueueImageSubtask(
                            adapter, selection, imageSubtask, preferences.scheduledAtMillis,
                        )
                        if (ok) {
                            FailedLinkStore.clearFor(route.normalizedUrl)
                        } else {
                            recordFailedLink(url, route, "image enqueue failed", "preset")
                            toastOnMain(R.string.tidedl_no_images_found)
                        }
                    } else {
                        Log.w(TAG, "图片任务无调度器或无图片：$url plan=$plan")
                        recordFailedLink(url, route, "no images found", "preset")
                        toastOnMain(R.string.tidedl_no_images_found)
                    }
                    return@forEach
                }

                // 混合帖图片识别失败：视频照下，但明示图片没下、去哪重试。
                if (probeFailed && route.kind == MediaKind.MIXED_POST) {
                    recordFailedLink(url, route, "image probe failed", "preset-images")
                    toastOnMain(R.string.tidedl_images_probe_failed)
                }

                if (adapter != null) {
                    var enqueued = false
                    val task = adapter.buildDownloadTask(
                        route = route,
                        extractAudio = preferences.extractAudio,
                        selectedFormatId = preferences.formatIdString.ifBlank { null },
                        title = preferences.newTitle.ifBlank { selection?.info?.title },
                        author = selection?.info?.uploader,
                        thumbnailUrl = selection?.info?.thumbnail,
                        postId = selection?.info?.id,
                        hasInfo = selection?.info != null,
                        customFileStem = preferences.newTitle.ifBlank { null },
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
                    if (!enqueued) {
                        recordFailedLink(url, route, "enqueue failed", "preset")
                        toastOnMain(R.string.tidedl_enqueue_failed)
                    } else {
                        FailedLinkStore.clearFor(route.normalizedUrl)
                    }
                    Log.i(
                        DownloadUtil.PERF_TAG,
                        "preset click->enqueue url=$url took " +
                            "${SystemClock.elapsedRealtime() - clickedAt}ms",
                    )
                    // 混合帖：视频入队后图片子任务同组入队（预设已 probe，
                    // 不再因为没进格式页就丢图）。
                    if (imageSubtask != null && selection != null) {
                        enqueueImageSubtask(
                            adapter, selection, imageSubtask, preferences.scheduledAtMillis,
                        )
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
        scheduledAtMillis: Long = 0L,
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
        // mediaItemIds 同步为实际勾选集：重启重建按它过滤，
        // 不能把用户未勾选的图又下回来（alpha.15 图集同理）。
        val selectedTask = imageSubtask.copy(
            mediaItemIds = requests.map { "img-${it.image.index}" },
            mediaItemCount = requests.size,
        )
        val task = if (scheduledAtMillis > 0L) {
            selectedTask.copy(scheduledAtMillis = scheduledAtMillis)
        } else {
            selectedTask
        }
        return adapter.enqueueImageTask(task, requests)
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
