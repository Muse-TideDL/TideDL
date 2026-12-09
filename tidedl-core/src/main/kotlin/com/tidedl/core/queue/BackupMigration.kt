package com.tidedl.core.queue

import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.ErrorCode
import com.tidedl.core.router.MediaKind

/**
 * MMKV `TASK_LIST` → Room 一次性迁移（纯函数层，M1_INTEGRATION.md §5）。
 *
 * 背景：阶段 1 首次启动时，旧模型（Seal `DownloaderV2` + MMKV 整表备份）
 * 里未完成的任务要一次性迁进 Room，之后恢复只走 Room，V2 启动为空。
 * 本文件只做“算”——把一条旧备份条目翻译成新任务或失败原因；MMKV 解码
 * （`PreferenceUtil.decodeTaskListBackup()`）与 Room 写入由 Seal 侧
 * 驱动器做，不进本文件（本模块不依赖 Seal 类型、不读 MMKV、不写 Room）。
 *
 * 规则（已裁决，见 S1 侦察报告 §四；与 `BackupRestoreDowngrade` 的关系）：
 * - `ReadyWithInfo` → QUEUED（`hasInfo = true`），**不经过 downgrade**：
 *   downgrade 会把它变成 `Canceled(Download)`，再读回就是 CANCELLED，
 *   丢掉 M1 §5 “QUEUED（有探查信息则带标记）”的分支。
 * - 其余进行中态走 downgrade → CANCELLED：`Running`（进度保留，`-1f`
 *   不定进度归一化为 `0f`）、`FetchingInfo` / `Idle` → CANCELLED；
 *   已是 `Canceled` 保持 CANCELLED。
 * - `Error` → FAILED（错误原文 `throwable` 在序列化时已丢，只能写通用
 *   文案 + `errorCode = UNKNOWN`，不得伪造原文）。
 * - `Completed` → 跳过（已完成历史在 `DownloadedVideoInfo`，不在
 *   `download_tasks` 里；上游 `enqueueFromBackup` 同样先过滤 Completed）。
 * - `CustomCommand` → 失败，不进 Room（M1 §6：自定义命令归属 Seal 侧
 *   专管；调度器的 `enqueue` 遇到自定义命令类型应拒绝）。
 * - 单条失败不得阻塞整表：[migrateAll] 按条目独立处理，失败只记入报告。
 * - 幂等重跑：驱动器在调本函数前先查 `legacy_id_map`，已迁移过的 sealId
 *   把既有 taskId 经 [LegacyBackupEntry.existingTaskId] 传进来，本函数
 *   复用该 id 而不是新生成；`TaskIdMap.register` 的幂等成功兜底重放。
 */
enum class LegacyTaskKind {
    /** 普通链接任务（Seal `TypeInfo.URL`）。 */
    URL,

    /** 播放列表项（Seal `TypeInfo.Playlist`）。 */
    PLAYLIST,

    /** 自定义命令任务（Seal `TypeInfo.CustomCommand`）——不进 Room。 */
    CUSTOM_COMMAND,
}

/**
 * 一条旧备份条目的纯函数输入。Seal 侧驱动器从 `Map<Task, Task.State>`
 * 与 `LinkRouter` 归一化结果拼出本输入；纯函数内不调路由、不读偏好。
 */
data class LegacyBackupEntry(
    /** 旧 Seal 任务 id（确定性 id，写入 `legacy_id_map` 的 seal_id）。 */
    val sealId: String,
    /** 用户粘贴的原始链接。 */
    val url: String,
    /** 归一化后的链接（LinkRouter 输出）；空白则迁移失败。 */
    val normalizedUrl: String,
    val kind: LegacyTaskKind,
    /** 仅 URL 任务有效：是否仅音频（`preferences.extractAudio`）。 */
    val audioOnly: Boolean = false,
    /** 旧任务的下载状态（Seal 7 态的纯 Kotlin 镜像）。 */
    val downloadState: SealDownloadState,
    /** 旧任务创建时间（`Task.timeCreated`），用作新任务的 `createdAtMillis`。 */
    val timeCreatedMillis: Long,
    /** 站点 id（路由结果），未知站为 null。 */
    val siteId: String? = null,
    /** 选中的格式 ID（`preferences.formatIdString`，空白由驱动器先转 null）。 */
    val selectedFormatId: String? = null,
    /** 标题：优先 `videoInfo.title`，无则 `viewState.title`。 */
    val title: String? = null,
    /** 作者：优先 `videoInfo.uploader/channel`，无则 `viewState.uploader`。 */
    val author: String? = null,
    /** 封面 URL。 */
    val thumbnailUrl: String? = null,
    /** 帖子/视频 id（`videoInfo.id`）。 */
    val postId: String? = null,
    /** 播放列表条目在原列表中的索引（`TypeInfo.Playlist` 的 index）；仅 PLAYLIST 任务有值。 */
    val playlistIndex: Int? = null,
    /** 旧任务是否已有探查信息（`videoInfo != null`）。仅 ReadyWithInfo 分支用。 */
    val hasVideoInfo: Boolean = false,
    /** 幂等重跑时复用的既有 taskId（查 `legacy_id_map` 得到）；首次迁移为 null。 */
    val existingTaskId: String? = null,
    /** 本次迁移的“现在”（供 `updatedAtMillis`）。 */
    val nowMillis: Long = System.currentTimeMillis(),
)

/** 迁移成功的一条：新任务 + 写入 `legacy_id_map` 的绑定。 */
data class MigratedTask(
    val task: DownloadTask,
    /** 旧 Seal id（绑定键）。 */
    val sealId: String,
    /** 是否已有探查信息（仅 ReadyWithInfo → QUEUED 时为 true）。 */
    val hasInfo: Boolean,
)

/** 迁移失败的一条：原因须是可读字符串，供启动日志与任务页展示。 */
data class MigrationFailure(
    val sealId: String,
    val url: String,
    val reason: String,
)

/** 迁移跳过的一条（不是失败）：如已完成任务，历史已在别处。 */
data class MigrationSkipped(
    val sealId: String,
    val url: String,
    val reason: String,
)

/** 单条迁移结果：成功 / 跳过 / 失败，三者互斥。 */
sealed interface MigrationOutcome {
    data class Success(val migrated: MigratedTask) : MigrationOutcome
    data class Skipped(val skipped: MigrationSkipped) : MigrationOutcome
    data class Failed(val failure: MigrationFailure) : MigrationOutcome
}

/** 整表迁移报告：供启动日志与任务页提示（“已恢复 N 个未完成任务”）用。 */
data class MigrationReport(
    val succeeded: List<MigratedTask>,
    val skipped: List<MigrationSkipped>,
    val failed: List<MigrationFailure>,
    val totalCount: Int,
) {
    val succeededCount: Int get() = succeeded.size
    val skippedCount: Int get() = skipped.size
    val failedCount: Int get() = failed.size
}

/** MMKV `TASK_LIST` → Room 迁移纯函数。 */
object BackupMigration {

    /**
     * 迁移一条旧备份条目。绝不抛异常：所有拒绝都以 [MigrationOutcome.Failed]
     * 或 [MigrationOutcome.Skipped] 返回，调用方（[migrateAll]）继续处理下一条。
     */
    fun migrateEntry(entry: LegacyBackupEntry): MigrationOutcome {
        if (entry.sealId.isBlank()) {
            return MigrationOutcome.Failed(
                MigrationFailure(entry.sealId, entry.url, "旧任务 id 为空，无法建立映射"),
            )
        }
        if (entry.sealId.startsWith("task_")) {
            return MigrationOutcome.Failed(
                MigrationFailure(entry.sealId, entry.url, "旧 Seal id 不得以 \"task_\" 开头，无法写入映射表"),
            )
        }
        if (entry.url.isBlank() || entry.normalizedUrl.isBlank()) {
            return MigrationOutcome.Failed(
                MigrationFailure(entry.sealId, entry.url, "链接为空，无法迁移"),
            )
        }
        if (entry.kind == LegacyTaskKind.CUSTOM_COMMAND) {
            return MigrationOutcome.Failed(
                MigrationFailure(entry.sealId, entry.url, "自定义命令任务不进 Room，仍由 Seal 侧专管"),
            )
        }
        val existingTaskId = entry.existingTaskId
        if (existingTaskId != null && !InMemoryTaskIdMap.isValidTaskId(existingTaskId)) {
            return MigrationOutcome.Failed(
                MigrationFailure(entry.sealId, entry.url, "复用的既有 taskId 非法：\"$existingTaskId\""),
            )
        }
        // Completed 先过滤（上游 enqueueFromBackup 同样先过滤）：历史已在别处。
        if (entry.downloadState is SealDownloadState.Completed) {
            return MigrationOutcome.Skipped(
                MigrationSkipped(entry.sealId, entry.url, "已完成任务不迁移，历史已在下载历史里"),
            )
        }
        val mediaKind = when (entry.kind) {
            LegacyTaskKind.URL -> if (entry.audioOnly) MediaKind.AUDIO else MediaKind.VIDEO
            LegacyTaskKind.PLAYLIST -> MediaKind.PLAYLIST
            LegacyTaskKind.CUSTOM_COMMAND -> error("unreachable") // 上面已拒绝
        }
        // 状态映射：ReadyWithInfo 单独走 QUEUED + hasInfo；其余走 downgrade。
        val (status, progress, hasInfo, errorCode, errorMessage) = when (val state = entry.downloadState) {
            SealDownloadState.ReadyWithInfo ->
                Quint(TaskStatus.QUEUED, 0f, true, null, null)
            is SealDownloadState.Running ->
                Quint(
                    TaskStatus.CANCELLED,
                    normalizeProgress(state.progress),
                    false, null, null,
                )
            SealDownloadState.Idle, is SealDownloadState.FetchingInfo,
            is SealDownloadState.Canceled ->
                Quint(TaskStatus.CANCELLED, 0f, false, null, null)
            is SealDownloadState.Error ->
                Quint(
                    TaskStatus.FAILED, 0f, false,
                    ErrorCode.UNKNOWN.name,
                    "下载失败（恢复时错误原文已丢失，可手动重试）",
                )
            is SealDownloadState.Completed -> error("unreachable") // 上面已跳过
        }
        val taskId = existingTaskId ?: DownloadTask.generateId()
        val task = DownloadTask(
            id = taskId,
            sourceUrl = entry.url,
            normalizedUrl = entry.normalizedUrl,
            engine = EngineId.YTDLP,
            type = mediaKind,
            siteId = entry.siteId,
            title = entry.title,
            author = entry.author,
            thumbnailUrl = entry.thumbnailUrl,
            postId = entry.postId,
            selectedFormatId = entry.selectedFormatId,
            status = status,
            progress = progress,
            errorCode = errorCode,
            errorMessage = errorMessage,
            hasInfo = hasInfo,
            playlistIndex = entry.playlistIndex,
            createdAtMillis = entry.timeCreatedMillis,
            updatedAtMillis = entry.nowMillis,
        )
        return MigrationOutcome.Success(MigratedTask(task, entry.sealId, hasInfo))
    }

    /**
     * 迁移整表：逐条独立处理，单条失败/跳过不阻塞其余条目，已成功的保留。
     * 本函数本身不抛异常（防御性 runCatching 兜底未知异常转单条失败）。
     */
    fun migrateAll(entries: List<LegacyBackupEntry>): MigrationReport {
        val succeeded = mutableListOf<MigratedTask>()
        val skipped = mutableListOf<MigrationSkipped>()
        val failed = mutableListOf<MigrationFailure>()
        for (entry in entries) {
            when (val outcome = runCatching { migrateEntry(entry) }.getOrElse {
                MigrationOutcome.Failed(
                    MigrationFailure(entry.sealId, entry.url, "迁移异常：${it.message ?: it.javaClass.simpleName}"),
                )
            }) {
                is MigrationOutcome.Success -> succeeded += outcome.migrated
                is MigrationOutcome.Skipped -> skipped += outcome.skipped
                is MigrationOutcome.Failed -> failed += outcome.failure
            }
        }
        return MigrationReport(succeeded, skipped, failed, entries.size)
    }

    /** `-1f`（不定进度）归一化为 `0f`；其余钳制到 0..1。 */
    private fun normalizeProgress(progress: Float): Float =
        if (progress < 0f) 0f else progress.coerceIn(0f, 1f)

    private data class Quint(
        val status: TaskStatus,
        val progress: Float,
        val hasInfo: Boolean,
        val errorCode: String?,
        val errorMessage: String?,
    )
}
