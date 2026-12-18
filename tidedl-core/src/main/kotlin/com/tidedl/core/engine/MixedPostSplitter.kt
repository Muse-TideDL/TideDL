package com.tidedl.core.engine

import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.router.MediaKind

/**
 * 混合帖子拆分（计划书第 3 章“混合帖子怎么处理”，M1 按方案 B 执行：
 * M0_GALLERYDL.md §5.1/§5.3——视频子任务→yt-dlp、图片子任务→原生图片提取器，
 * 不再默认走 gallery-dl；gallery-dl 延期到 M2）。
 *
 * 一条 X / Instagram / 微博 / 小红书帖子可能同时含图片与视频。
 * 路由层先把它判为 MIXED_POST，预览解析出媒体清单后，由这里拆分：
 *
 * - 图片项 → 1 个原生图片提取器子任务；视频/音频项 → 1 个 yt-dlp 子任务。
 * - 任务页仍显示为一组：子任务共享同一个 [DownloadTask.groupId]，
 *   组标题取原帖标题；失败的单项可单独重试，不拖垮整组。
 * - 只有一种引擎的媒体时不拆分（直接返回单个子任务，split=false）。
 * - 预览没有媒体项时返回空计划 + 警告，调用方按 probe 失败处理。
 *
 * 子任务的命名：视频子任务标题后缀“（视频）”，图片子任务后缀“（图片）”，
 * 文件归档仍按各自模板走（视频模板 / 图集模板），互不干扰。
 */
data class SplitPlan(
    /** 组 ID：所有子任务共用，UI 用它把子任务折叠成一组显示。 */
    val groupId: String,
    val parentUrl: String,
    val subtasks: List<DownloadTask>,
    /** 是否真的拆成了多个子任务。 */
    val split: Boolean,
    /** 拆分过程中的提醒，如“其中 1 项无原图，已跳过”。 */
    val warnings: List<String> = emptyList(),
)

object MixedPostSplitter {

    /**
     * 把一次混合帖子预览拆成子任务。
     *
     * @param probe 已完成的预览结果（mediaItems 为空时返回空计划）。
     * @param parentTask 调用方为原链接建的“父任务”占位（只取其 id/标题/
     *   作者/站点等元数据，不直接入队；入队的是返回的子任务）。
     * @param newId 由调用方提供的 ID 生成器（默认用 [DownloadTask.generateId]），
     *   便于测试注入固定 ID。
     */
    fun split(
        probe: ProbeResult,
        parentTask: DownloadTask,
        newId: () -> String = DownloadTask::generateId,
    ): SplitPlan {
        val groupId = parentTask.groupId ?: parentTask.id
        if (probe.mediaItems.isEmpty()) {
            return SplitPlan(
                groupId = groupId,
                parentUrl = parentTask.sourceUrl,
                subtasks = emptyList(),
                split = false,
                warnings = listOf("预览未解析出任何媒体项，无法创建下载任务。"),
            )
        }

        // 按“建议引擎”分组：图片 → 原生图片提取器；视频/音频 → yt-dlp。
        // 兼容旧调用方：M1 之前图片项标 GALLERYDL，一律改走原生图片提取器
        //（gallery-dl 延期到 M2，见 M0_GALLERYDL.md §0）。
        // 未知 kind 的项默认跟视频走 yt-dlp（通用兜底），并记一条警告。
        val warnings = mutableListOf<String>()
        val grouped: Map<EngineId, List<MediaItem>> = probe.mediaItems.groupBy { item ->
            when (item.preferredEngine) {
                EngineId.YTDLP -> EngineId.YTDLP
                EngineId.NATIVE_IMAGE -> EngineId.NATIVE_IMAGE
                EngineId.GALLERYDL -> EngineId.NATIVE_IMAGE
            }
        }
        val subtasks = grouped.entries
            .sortedBy { (engine, _) -> if (engine == EngineId.YTDLP) 0 else 1 }
            .map { (engine, items) ->
                val isImageGroup = engine == EngineId.NATIVE_IMAGE
                parentTask.copy(
                    id = newId(),
                    groupId = groupId,
                    parentTaskId = parentTask.id,
                    engine = engine,
                    type = if (isImageGroup) MediaKind.GALLERY else MediaKind.VIDEO,
                    title = parentTask.title?.let {
                        it + if (isImageGroup) "（图片）" else "（视频）"
                    },
                    status = TaskStatus.QUEUED,
                    progress = 0f,
                    downloadedBytes = 0L,
                    totalBytes = items.sumOf { it.fileSizeBytes ?: 0L }
                        .takeIf { it > 0L },
                    // 子任务只下载自己分组内的媒体项，引擎用 mediaItemIds 过滤。
                    mediaItemIds = items.map { it.id },
                    mediaItemCount = items.size,
                    retryCount = 0,
                    errorMessage = null,
                )
            }

        if (probe.mediaItems.any { it.kind == MediaKind.UNSUPPORTED }) {
            warnings += "其中个别媒体项无法识别，已跳过。"
        }
        return SplitPlan(
            groupId = groupId,
            parentUrl = parentTask.sourceUrl,
            subtasks = subtasks,
            split = subtasks.size > 1,
            warnings = warnings,
        )
    }

    /**
     * 非混合内容的快捷路径：单引擎预览直接生成一个子任务（不分组、不改标题）。
     * 调用方在 kind != MIXED_POST 时用这个，避免为普通视频凭空建组。
     *
     * 延期图集（整站延期站点、Pixiv/Danbooru 批量链接等）的单任务
     * 不建任务：返回空计划 + 警告，调用方展示延期提示
     * （见 M1GallerySupport）；Pixiv 单作品/Danbooru 单帖正常建任务。
     */
    fun single(probe: ProbeResult, parentTask: DownloadTask): SplitPlan {
        if (parentTask.type == MediaKind.GALLERY) {
            // 按链接判定（单作品放行、批量延期），不能只看 siteId。
            val check = com.tidedl.core.image.M1GallerySupport.check(
                com.tidedl.core.router.LinkRouter.route(parentTask.normalizedUrl),
            )
            if (check is com.tidedl.core.image.M1GalleryCheck.Deferred) {
                val notice = check.notice
                return SplitPlan(
                    groupId = parentTask.groupId ?: parentTask.id,
                    parentUrl = parentTask.sourceUrl,
                    subtasks = emptyList(),
                    split = false,
                    warnings = listOf(notice.message),
                )
            }
        }
        val engine = when (parentTask.type) {
            MediaKind.GALLERY -> EngineId.NATIVE_IMAGE
            MediaKind.AUDIO, MediaKind.VIDEO, MediaKind.PLAYLIST -> EngineId.YTDLP
            MediaKind.MIXED_POST, MediaKind.UNSUPPORTED -> EngineId.YTDLP // 兜底
        }
        // 子任务只下载自己引擎的媒体项：图集任务不带 video-0（否则执行层会
        // 收到一个没有对应图片请求的项）；视频任务同理只带视频项。
        val ownItems = probe.mediaItems.filter { it.preferredEngine == engine }
        if (engine == EngineId.NATIVE_IMAGE && ownItems.isEmpty()) {
                return SplitPlan(
                    groupId = parentTask.groupId ?: parentTask.id,
                    parentUrl = parentTask.sourceUrl,
                    subtasks = emptyList(),
                    split = false,
                warnings = listOf("未从该内容解析出图片，无法创建图片下载任务。"),
            )
        }
        val task = parentTask.copy(
            engine = engine,
            mediaItemIds = ownItems.map { it.id },
            mediaItemCount = ownItems.size.coerceAtLeast(1),
            totalBytes = ownItems.sumOf { it.fileSizeBytes ?: 0L }.takeIf { it > 0L },
        )
        return SplitPlan(
            groupId = task.groupId ?: task.id,
            parentUrl = task.sourceUrl,
            subtasks = listOf(task),
            split = false,
        )
    }
}
