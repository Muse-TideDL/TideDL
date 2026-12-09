package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.EngineId
import com.tidedl.core.engine.ErrorCode
import com.tidedl.core.router.MediaKind

/**
 * MMKV `TASK_LIST` → Room 迁移纯函数测试（M1_INTEGRATION.md §5）：
 * - 各旧态映射：ReadyWithInfo → QUEUED + hasInfo；Running → CANCELLED（进度保留，
 *   `-1f` 归一化为 0f）；Idle / FetchingInfo / Canceled → CANCELLED；
 *   Error → FAILED（通用文案 + UNKNOWN，不伪造原文）；Completed → 跳过；
 * - CustomCommand 拒绝进 Room；空链接/非法 sealId 拒绝；幂等重跑复用既有 taskId；
 * - migrateAll 单条失败不阻塞整表，已成功的保留。
 */
object BackupMigrationTest {

    private const val SEAL_1 = "https://example.com/v/1__123456789"
    private const val SEAL_2 = "https://example.com/v/2__987654321"
    private const val SEAL_3 = "https://example.com/v/3__555555555"
    private const val TASK_OLD = "task_1790000000000_0_123456"

    private fun entry(
        sealId: String = SEAL_1,
        state: SealDownloadState = SealDownloadState.ReadyWithInfo,
        kind: LegacyTaskKind = LegacyTaskKind.URL,
        audioOnly: Boolean = false,
        url: String = "https://example.com/v/1",
        normalizedUrl: String = "https://example.com/v/1",
        existingTaskId: String? = null,
    ) = LegacyBackupEntry(
        sealId = sealId,
        url = url,
        normalizedUrl = normalizedUrl,
        kind = kind,
        audioOnly = audioOnly,
        downloadState = state,
        timeCreatedMillis = 1790000000000L,
        siteId = "example",
        selectedFormatId = "137+140",
        title = "标题",
        author = "作者",
        thumbnailUrl = "https://example.com/thumb.jpg",
        postId = "v1",
        hasVideoInfo = true,
        existingTaskId = existingTaskId,
        nowMillis = 1790000001000L,
    )

    fun runAll(): TestReport {
        val h = TestHarness("BackupMigrationTest")

        // ---- ReadyWithInfo → QUEUED + hasInfo（不经过 downgrade） ----
        run {
            val outcome = BackupMigration.migrateEntry(entry())
            h.check("ReadyWithInfo 迁移成功", outcome is MigrationOutcome.Success)
            val migrated = (outcome as MigrationOutcome.Success).migrated
            h.eq("ReadyWithInfo → QUEUED", TaskStatus.QUEUED, migrated.task.status)
            h.check("ReadyWithInfo hasInfo 为 true", migrated.hasInfo)
            h.check("任务 hasInfo 字段为 true", migrated.task.hasInfo)
            h.eq("sealId 写入绑定", SEAL_1, migrated.sealId)
            h.eq("engine 为 YTDLP", EngineId.YTDLP, migrated.task.engine)
            h.eq("类型为 VIDEO", MediaKind.VIDEO, migrated.task.type)
            h.eq("createdAtMillis 取旧 timeCreated", 1790000000000L, migrated.task.createdAtMillis)
            h.eq("标题取自输入", "标题", migrated.task.title)
            h.eq("selectedFormatId 保留", "137+140", migrated.task.selectedFormatId)
            h.check("新 id 以 task_ 开头", migrated.task.id.startsWith("task_"))
        }

        // ---- PLAYLIST 迁移：playlistIndex 透传（恢复时重建 Seal Task 用） ----
        run {
            val ok = BackupMigration.migrateEntry(
                entry(kind = LegacyTaskKind.PLAYLIST).copy(playlistIndex = 5),
            )
            val migrated = (ok as MigrationOutcome.Success).migrated
            h.eq("PLAYLIST 类型保留", MediaKind.PLAYLIST, migrated.task.type)
            h.eq("playlistIndex 透传为 5", 5, migrated.task.playlistIndex)
        }
        run {
            val ok = BackupMigration.migrateEntry(entry(kind = LegacyTaskKind.URL))
            val migrated = (ok as MigrationOutcome.Success).migrated
            h.check("非 PLAYLIST 的 playlistIndex 为 null", migrated.task.playlistIndex == null)
        }

        // ---- Running → CANCELLED，进度保留；-1f 归一化为 0f ----
        run {
            val ok = BackupMigration.migrateEntry(
                entry(state = SealDownloadState.Running("x", 0.42f, "")),
            )
            val migrated = (ok as MigrationOutcome.Success).migrated
            h.eq("Running → CANCELLED", TaskStatus.CANCELLED, migrated.task.status)
            h.eq("Running 进度 0.42 保留", 0.42f, migrated.task.progress)
            h.check("Running hasInfo 为 false", !migrated.hasInfo)
        }
        run {
            val ok = BackupMigration.migrateEntry(
                entry(state = SealDownloadState.Running("x", -1f, "")),
            )
            val migrated = (ok as MigrationOutcome.Success).migrated
            h.eq("Running 进度 -1f 归一化为 0f", 0f, migrated.task.progress)
        }
        run {
            val ok = BackupMigration.migrateEntry(
                entry(state = SealDownloadState.Running("x", 1.5f, "")),
            )
            val migrated = (ok as MigrationOutcome.Success).migrated
            h.eq("Running 进度 >1 钳制为 1f", 1f, migrated.task.progress)
        }

        // ---- Idle / FetchingInfo / Canceled → CANCELLED ----
        for (state in listOf<SealDownloadState>(
            SealDownloadState.Idle,
            SealDownloadState.FetchingInfo("x"),
            SealDownloadState.Canceled(SealRestartableAction.Download, 0.3f),
            SealDownloadState.Canceled(SealRestartableAction.FetchInfo),
        )) {
            val outcome = BackupMigration.migrateEntry(entry(state = state))
            val migrated = (outcome as MigrationOutcome.Success).migrated
            h.eq("$state → CANCELLED", TaskStatus.CANCELLED, migrated.task.status)
        }

        // ---- Error → FAILED，通用文案 + UNKNOWN，不伪造原文 ----
        run {
            val outcome = BackupMigration.migrateEntry(
                entry(state = SealDownloadState.Error(SealRestartableAction.Download)),
            )
            val migrated = (outcome as MigrationOutcome.Success).migrated
            h.eq("Error → FAILED", TaskStatus.FAILED, migrated.task.status)
            h.eq("Error 的 errorCode 为 UNKNOWN", ErrorCode.UNKNOWN.name, migrated.task.errorCode)
            h.check("Error 有通用失败文案", !migrated.task.errorMessage.isNullOrBlank())
        }

        // ---- Completed → 跳过（不是失败） ----
        run {
            val outcome = BackupMigration.migrateEntry(
                entry(state = SealDownloadState.Completed("/sdcard/x.mp4")),
            )
            h.check("Completed 迁移结果为跳过", outcome is MigrationOutcome.Skipped)
        }

        // ---- CustomCommand 拒绝进 Room ----
        run {
            val outcome = BackupMigration.migrateEntry(entry(kind = LegacyTaskKind.CUSTOM_COMMAND))
            h.check("CustomCommand 迁移失败", outcome is MigrationOutcome.Failed)
            val reason = (outcome as MigrationOutcome.Failed).failure.reason
            h.check("失败原因提到自定义命令", reason.contains("自定义命令"))
        }

        // ---- 非法输入拒绝 ----
        run {
            h.check("空 sealId 失败", BackupMigration.migrateEntry(entry(sealId = "  ")) is MigrationOutcome.Failed)
            h.check("task_ 开头的 sealId 失败", BackupMigration.migrateEntry(entry(sealId = "task_abc")) is MigrationOutcome.Failed)
            h.check("空链接失败", BackupMigration.migrateEntry(entry(url = "", normalizedUrl = "")) is MigrationOutcome.Failed)
            h.check("空归一化链接失败", BackupMigration.migrateEntry(entry(normalizedUrl = "  ")) is MigrationOutcome.Failed)
            h.check(
                "非法的既有 taskId 失败",
                BackupMigration.migrateEntry(entry(existingTaskId = "not-a-task-id")) is MigrationOutcome.Failed,
            )
        }

        // ---- 幂等重跑复用既有 taskId；音频/播放列表类型 ----
        run {
            val outcome = BackupMigration.migrateEntry(entry(existingTaskId = TASK_OLD))
            val migrated = (outcome as MigrationOutcome.Success).migrated
            h.eq("重跑复用既有 taskId", TASK_OLD, migrated.task.id)
        }
        run {
            val outcome = BackupMigration.migrateEntry(entry(audioOnly = true))
            val migrated = (outcome as MigrationOutcome.Success).migrated
            h.eq("audioOnly → AUDIO", MediaKind.AUDIO, migrated.task.type)
        }
        run {
            val outcome = BackupMigration.migrateEntry(entry(kind = LegacyTaskKind.PLAYLIST))
            val migrated = (outcome as MigrationOutcome.Success).migrated
            h.eq("PLAYLIST 类型", MediaKind.PLAYLIST, migrated.task.type)
        }

        // ---- migrateAll：单条失败不阻塞整表 ----
        run {
            val report = BackupMigration.migrateAll(
                listOf(
                    entry(sealId = SEAL_1),
                    entry(sealId = SEAL_2, kind = LegacyTaskKind.CUSTOM_COMMAND),
                    entry(sealId = SEAL_3, state = SealDownloadState.Completed(null)),
                    entry(sealId = "  "),
                ),
            )
            h.eq("整表总数 4", 4, report.totalCount)
            h.eq("成功 1 条", 1, report.succeededCount)
            h.eq("跳过 1 条", 1, report.skippedCount)
            h.eq("失败 2 条", 2, report.failedCount)
            h.eq("成功的是第一条", SEAL_1, report.succeeded.single().sealId)
            h.check("失败原因可读", report.failed.all { it.reason.isNotBlank() })
        }
        run {
            val report = BackupMigration.migrateAll(emptyList())
            h.eq("空表迁移：总数 0", 0, report.totalCount)
            h.eq("空表迁移：成功 0", 0, report.succeededCount)
        }

        return h.report()
    }
}
