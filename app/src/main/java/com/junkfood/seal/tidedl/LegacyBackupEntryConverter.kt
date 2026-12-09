package com.junkfood.seal.tidedl

import com.junkfood.seal.download.Task
import com.tidedl.core.queue.LegacyBackupEntry
import com.tidedl.core.queue.LegacyTaskKind
import com.tidedl.core.queue.SealDownloadState
import com.tidedl.core.queue.SealRestartableAction
import com.tidedl.core.router.LinkRouter

/**
 * Seal 的 MMKV 备份条目（`Task` + `Task.State`）→ core 的
 * [LegacyBackupEntry]，供 [com.tidedl.core.queue.BackupMigration] 分类。
 *
 * 字段映射（M1_INTEGRATION.md §3 条件 4）：
 * - `sealId` = Seal Task.id（备份的 map key，即下载任务 id）。
 * - `normalizedUrl` / `siteId`：`LinkRouter.route(task.url)`，路由失败时
 *   normalizedUrl 回落为原 url（任务本身仍要迁移，不能因路由失败丢弃）。
 * - `kind`：`Task.TypeInfo.Playlist` → PLAYLIST；`CustomCommand` →
 *   CUSTOM_COMMAND（迁移时拒绝，不进 Room）；其余 → URL。
 * - `audioOnly` = `task.preferences.extractAudio`（仅 URL 任务有效）。
 * - `playlistIndex` = `TypeInfo.Playlist` 的 index；非播放列表为 null。
 * - `downloadState`：Seal `DownloadState` → core `SealDownloadState`
 *   纯映射（`Error`/`Canceled` 的 action 按 FetchInfo/Download 折叠；
 *   `Error` 的 throwable 原文在序列化里已丢，迁移时用通用文案）。
 * - `selectedFormatId`：`task.preferences.formatIdString`，空白转 null。
 * - `title` / `author` / `thumbnailUrl`：优先 `state.videoInfo`
 *   （title/uploader 或 channel/thumbnail），缺失时回落到 viewState 的
 *   title/uploader；`postId` = videoInfo?.id。
 * - `hasVideoInfo` = `state.videoInfo != null`。
 * - `timeCreatedMillis` = `task.timeCreated`。
 */
object LegacyBackupEntryConverter {
    fun fromSealTask(task: Task, state: Task.State): LegacyBackupEntry? {
        val url = task.url
        if (url.isBlank()) return null
        val route = runCatching { LinkRouter.route(url) }.getOrNull()
        val videoInfo = state.videoInfo
        val kind = when (task.type) {
            is Task.TypeInfo.Playlist -> LegacyTaskKind.PLAYLIST
            is Task.TypeInfo.CustomCommand -> LegacyTaskKind.CUSTOM_COMMAND
            else -> LegacyTaskKind.URL
        }
        val playlistIndex = (task.type as? Task.TypeInfo.Playlist)?.index
        return LegacyBackupEntry(
            sealId = task.id,
            url = url,
            normalizedUrl = route?.normalizedUrl ?: url,
            kind = kind,
            audioOnly = task.preferences.extractAudio,
            downloadState = toSealDownloadState(state.downloadState),
            timeCreatedMillis = task.timeCreated,
            siteId = route?.site?.id,
            selectedFormatId = task.preferences.formatIdString.ifBlank { null },
            title = videoInfo?.title ?: state.viewState.title.ifBlank { null },
            author = videoInfo?.uploader ?: videoInfo?.channel
                ?: state.viewState.uploader.ifBlank { null },
            thumbnailUrl = videoInfo?.thumbnail,
            postId = videoInfo?.id,
            playlistIndex = playlistIndex,
            hasVideoInfo = videoInfo != null,
        )
    }

    /** Seal `DownloadState` → core `SealDownloadState`（纯映射，与适配器同向）。 */
    private fun toSealDownloadState(state: Task.DownloadState): SealDownloadState =
        when (state) {
            is Task.DownloadState.Idle -> SealDownloadState.Idle
            is Task.DownloadState.FetchingInfo ->
                SealDownloadState.FetchingInfo(state.taskId)
            is Task.DownloadState.ReadyWithInfo -> SealDownloadState.ReadyWithInfo
            is Task.DownloadState.Running -> SealDownloadState.Running(
                sealTaskId = state.taskId,
                progress = state.progress,
                progressText = state.progressText,
            )
            is Task.DownloadState.Canceled -> SealDownloadState.Canceled(
                action = toRestartableAction(state.action),
                progress = state.progress,
            )
            is Task.DownloadState.Error -> SealDownloadState.Error(
                action = toRestartableAction(state.action),
            )
            is Task.DownloadState.Completed ->
                SealDownloadState.Completed(state.filePath)
        }

    private fun toRestartableAction(action: Task.RestartableAction): SealRestartableAction =
        when (action) {
            Task.RestartableAction.FetchInfo -> SealRestartableAction.FetchInfo
            Task.RestartableAction.Download -> SealRestartableAction.Download
        }
}
