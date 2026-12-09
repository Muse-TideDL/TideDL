package com.tidedl.app.tidedl

import android.content.Context
import android.content.SharedPreferences
import com.tidedl.core.queue.BackupRestoreGate
import com.tidedl.core.queue.RestoreMode
import com.tidedl.core.queue.RestoreModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * [RestoreModeStore] 的 SharedPreferences 实现。
 *
 * 约定：首次运行（无键）返回 [RestoreMode.LEGACY_RESTORE]，与
 * [BackupRestoreGate] 的默认值一致；接管后写 [RestoreMode.SCHEDULER_OWNS_RESTORE]。
 */
class SharedPrefsRestoreModeStore(context: Context) : RestoreModeStore {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): RestoreMode {
        val raw = prefs.getString(KEY_RESTORE_MODE, null) ?: return RestoreMode.LEGACY_RESTORE
        return runCatching { RestoreMode.valueOf(raw) }.getOrElse { RestoreMode.LEGACY_RESTORE }
    }

    override fun save(mode: RestoreMode) {
        prefs.edit().putString(KEY_RESTORE_MODE, mode.name).apply()
    }

    companion object {
        const val PREFS_NAME = "tidedl_stage1"
        const val KEY_RESTORE_MODE = "tidedl_restore_mode"

        /** MMKV 迁移已完成标记（一次性迁移的幂等键；回滚时会清掉）。 */
        const val KEY_MMKV_MIGRATED = "tidedl_mmkv_migrated"
    }
}

/** 阶段 1 启动与回滚的共享作用域/日志 tag。 */
object TideDlStage1 {
    const val TAG = "TideDlStage1"
    val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

/**
 * 阶段 1 启动：一次性 MMKV 迁移 + 接管 + 断点恢复。
 *
 * 流程（App.onCreate 里在 Koin 之后、IO 线程上跑）：
 * 1. 读 MMKV TASK_LIST（若未迁移过）：把未完成旧任务按 [MigratedTask] 规则
 *    一次性写进 Room + legacy_id_map（Room 事务内原子写，幂等可重跑）；
 *    已完成任务跳过（历史已在 DownloadedVideoInfo），自定义命令任务失败。
 * 2. `BackupRestoreGate.takeoverByScheduler()`：接管后新启动不再读 MMKV。
 * 3. 调度器断点恢复 + 泵（DOWNLOADING→QUEUED 的任务自动续跑）。
 * 4. 无论哪一步失败，最终都 markReady（DownloaderV2 的 init 在等它，
 *    不能无限挂起）；失败时保留 LEGACY_RESTORE，V2 走 MMKV 恢复兜底。
 */
object TideDlStage1Startup {
    suspend fun run(
        context: Context,
        store: com.tidedl.core.queue.TaskStore,
        idMap: com.tidedl.core.queue.TaskIdMap,
        gate: BackupRestoreGate,
        adapter: TideDlSchedulerAdapter,
    ) {
        // 各阶段耗时（TideDlStage1 tag）：真机卡顿时凭 logcat 定位哪一步挂了。
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun elapsedMs() = android.os.SystemClock.elapsedRealtime() - t0
        android.util.Log.i(TideDlStage1.TAG, "阶段 1 启动开始")
        try {
            val prefs = context.getSharedPreferences(
                SharedPrefsRestoreModeStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            )
            val migrated = prefs.getBoolean(SharedPrefsRestoreModeStore.KEY_MMKV_MIGRATED, false)
            if (!migrated) {
                android.util.Log.i(TideDlStage1.TAG, "MMKV 迁移开始")
                val report = runMmkvMigration(context, store, idMap)
                TideDlBootstrap.migrationReport = report
                prefs.edit().putBoolean(SharedPrefsRestoreModeStore.KEY_MMKV_MIGRATED, true).apply()
                android.util.Log.i(
                    TideDlStage1.TAG,
                    "MMKV 迁移完成：成功 ${report.succeededCount}，失败 ${report.failedCount}，跳过 ${report.skippedCount}，共 ${report.totalCount}，耗时 ${elapsedMs()}ms",
                )
            } else {
                android.util.Log.i(TideDlStage1.TAG, "MMKV 已迁移过，跳过（${elapsedMs()}ms）")
            }
            val takeover = gate.takeoverByScheduler()
            if (takeover.isFailure) {
                android.util.Log.w(
                    TideDlStage1.TAG,
                    "接管失败（保留 LEGACY_RESTORE）：${takeover.exceptionOrNull()?.message}，耗时 ${elapsedMs()}ms",
                )
            } else {
                android.util.Log.i(TideDlStage1.TAG, "接管完成，耗时 ${elapsedMs()}ms")
            }
            adapter.recoverAfterRestart()
            android.util.Log.i(TideDlStage1.TAG, "断点恢复完成，耗时 ${elapsedMs()}ms")
        } catch (t: Throwable) {
            TideDlBootstrap.migrationError = t
            android.util.Log.e(TideDlStage1.TAG, "阶段 1 启动失败（保留 LEGACY_RESTORE 兜底），耗时 ${elapsedMs()}ms", t)
        } finally {
            android.util.Log.i(TideDlStage1.TAG, "阶段 1 启动结束，markReady，总耗时 ${elapsedMs()}ms")
            TideDlBootstrap.markReady()
        }
    }

    /**
     * MMKV TASK_LIST 一次性迁移（驱动层，不在 core）。
     * 步骤：读 MMKV 备份 → 按 `BackupMigration` 规则分类 → 逐条写 Room。
     * 写 Room 时任务 + id 映射必须原子：用 `TideDlDatabase.runInTransaction`，
     * 映射冲突（或 upsert 异常）时抛异常回滚整条，计为失败条目。
     */
    private suspend fun runMmkvMigration(
        context: Context,
        store: com.tidedl.core.queue.TaskStore,
        idMap: com.tidedl.core.queue.TaskIdMap,
    ): com.tidedl.core.queue.MigrationReport {
        val prefs = context.getSharedPreferences(
            SharedPrefsRestoreModeStore.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val hasBackup = com.tidedl.app.util.PreferenceUtil.containsKey(
            com.tidedl.app.util.TASK_LIST,
        )
        val backup = com.tidedl.app.util.PreferenceUtil.decodeTaskListBackup()
        if (!hasBackup) {
            return com.tidedl.core.queue.MigrationReport(emptyList(), emptyList(), emptyList(), 0)
        }
        if (backup.isEmpty()) {
            android.util.Log.w(
                TideDlStage1.TAG,
                "MMKV 里有 TASK_LIST 键但解码为空（可能是旧格式/已损坏），视为无可迁移任务",
            )
            return com.tidedl.core.queue.MigrationReport(emptyList(), emptyList(), emptyList(), 0)
        }
        val entries = backup.mapNotNull { (task, state) ->
            LegacyBackupEntryConverter.fromSealTask(task, state)?.let {
                // 幂等重跑：已绑定过的 sealId 复用原 taskId（不重建）。
                val existing = idMap.lookupTaskId(task.id)
                if (existing != null) it.copy(existingTaskId = existing) else it
            }
        }
        val outcome = com.tidedl.core.queue.BackupMigration.migrateAll(entries)
        // 写 Room：逐条原子写（任务 + 映射）；失败条目不阻断其余。
        val written = mutableListOf<com.tidedl.core.queue.MigratedTask>()
        val failed = mutableListOf<com.tidedl.core.queue.MigrationFailure>()
        val db = org.koin.core.context.GlobalContext.get()
            .get<com.tidedl.app.tidedl.db.TideDlDatabase>()
        for (migrated in outcome.succeeded) {
            val task = migrated.task
            runCatching {
                db.runInTransaction {
                    store.upsert(task)
                    val result = idMap.register(task.id, migrated.sealId)
                    if (result.isFailure) throw result.exceptionOrNull()!!
                }
            }.onSuccess {
                written.add(migrated)
            }.onFailure { e ->
                failed.add(
                    com.tidedl.core.queue.MigrationFailure(
                        sealId = migrated.sealId,
                        url = task.sourceUrl,
                        reason = "写入 Room 失败：${e.message}",
                    ),
                )
                android.util.Log.w(TideDlStage1.TAG, "迁移任务 ${task.id} 写入 Room 失败", e)
            }
        }
        prefs.edit().putBoolean(SharedPrefsRestoreModeStore.KEY_MMKV_MIGRATED, true).apply()
        return com.tidedl.core.queue.MigrationReport(
            succeeded = written,
            skipped = outcome.skipped,
            failed = outcome.failed + failed,
            totalCount = outcome.totalCount,
        )
    }
}
