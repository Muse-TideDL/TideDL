package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * 阶段 1 条件 4 开关测试（M1_INTEGRATION.md §3 准入条件 4、§3 回退段）：
 * - 默认模式为 LEGACY_RESTORE（阶段 0 现状），且模式可经 store 跨“重启”读回；
 * - 接管后 V2 不再从 MMKV 恢复，重复接管幂等；
 * - 回滚守卫：Room 还有未完成任务时 failure 且模式不变，无未完成任务时才成功；
 * - 降级函数 7 态全覆盖，期望值按上游 DownloaderV2.enqueueFromBackup() 逐条手写
 *   （不是用被测代码反推），Running 的 progress 必须保留、ReadyWithInfo 的 progress 为 null；
 * - 双源恢复非法：同一启动内 LEGACY 与 SCHEDULER 恢复不得同时启用，用 gate 状态表达。
 */
object BackupRestoreGateTest {

    fun runAll(): TestReport {
        val h = TestHarness("BackupRestoreGateTest")

        // ---- 默认模式：阶段 0 现状 ----
        val fresh = BackupRestoreGate()
        h.eq("默认模式为 LEGACY_RESTORE", RestoreMode.LEGACY_RESTORE, fresh.mode)
        h.check("默认应从 MMKV 备份恢复", fresh.shouldRestoreFromBackup())
        h.check("默认调度器未接管恢复", !fresh.schedulerOwnsRestore)

        // 模式经 store 跨“重启”读回：空 store → 阶段 0；已保存 SCHEDULER → 阶段 1。
        val emptyStore = InMemoryRestoreModeStore()
        h.eq("空 store 读回默认 LEGACY_RESTORE", RestoreMode.LEGACY_RESTORE, BackupRestoreGate.load(emptyStore).mode)
        val savedSchedulerStore = InMemoryRestoreModeStore(RestoreMode.SCHEDULER_OWNS_RESTORE)
        val reloaded = BackupRestoreGate.load(savedSchedulerStore)
        h.eq("已保存 SCHEDULER 的 store 读回 SCHEDULER_OWNS_RESTORE", RestoreMode.SCHEDULER_OWNS_RESTORE, reloaded.mode)
        h.check("读回的阶段 1 gate 不应从 MMKV 恢复", !reloaded.shouldRestoreFromBackup())

        // ---- 接管：阶段 0 → 1 ----
        val gate = BackupRestoreGate()
        h.check("接管应成功", gate.takeoverByScheduler().isSuccess)
        h.eq("接管后模式为 SCHEDULER_OWNS_RESTORE", RestoreMode.SCHEDULER_OWNS_RESTORE, gate.mode)
        h.check("接管后不应再从 MMKV 备份恢复", !gate.shouldRestoreFromBackup())
        h.check("接管后调度器拥有恢复", gate.schedulerOwnsRestore)
        h.check("接管后本 gate 的恢复来源唯一性检查应通过", gate.checkRestoreSource().isSuccess)

        // 接管须持久化：换一个从同一 store 读回的 gate，仍是阶段 1（模拟重启）。
        val store = InMemoryRestoreModeStore()
        val persistentGate = BackupRestoreGate(RestoreMode.LEGACY_RESTORE, store)
        h.check("持久化用接管应成功", persistentGate.takeoverByScheduler().isSuccess)
        h.eq("接管应写进 store", RestoreMode.SCHEDULER_OWNS_RESTORE, store.load())
        h.eq("重启后从 store 读回仍为阶段 1", RestoreMode.SCHEDULER_OWNS_RESTORE, BackupRestoreGate.load(store).mode)

        // ---- 重复接管幂等 ----
        h.check("重复接管应成功（幂等）", gate.takeoverByScheduler().isSuccess)
        h.eq("重复接管后模式仍为 SCHEDULER_OWNS_RESTORE", RestoreMode.SCHEDULER_OWNS_RESTORE, gate.mode)
        h.check("重复接管后仍不应从 MMKV 恢复", !gate.shouldRestoreFromBackup())

        // ---- 回滚守卫：有未完成任务时拒绝 ----
        val rollbackGate = BackupRestoreGate()
        h.check("回滚前接管应成功", rollbackGate.takeoverByScheduler().isSuccess)
        val blocked = rollbackGate.rollbackToStage0(nonTerminalRoomTasks = 3)
        h.check("Room 有 3 个未完成任务时回滚应失败", blocked.isFailure)
        h.eq("回滚被拒后模式不变（仍为阶段 1）", RestoreMode.SCHEDULER_OWNS_RESTORE, rollbackGate.mode)
        h.check("回滚被拒后仍不应从 MMKV 恢复", !rollbackGate.shouldRestoreFromBackup())
        h.check(
            "回滚失败原因须提到 MMKV（导出方向）",
            blocked.exceptionOrNull()?.message?.contains("MMKV") == true,
        )
        h.check(
            "回滚失败原因须提到导出或丢弃（二选一，不得静默丢任务）",
            blocked.exceptionOrNull()?.message?.contains("导出") == true ||
                blocked.exceptionOrNull()?.message?.contains("丢弃") == true,
        )
        // 边界：哪怕只剩 1 个未完成任务，也照样拦下。
        h.check("Room 有 1 个未完成任务时回滚仍应失败", rollbackGate.rollbackToStage0(nonTerminalRoomTasks = 1).isFailure)
        h.eq("1 个任务拦下后模式仍不变", RestoreMode.SCHEDULER_OWNS_RESTORE, rollbackGate.mode)
        // 守卫先于幂等：即使 gate 本就是阶段 0，有未完成任务也照样失败（防换 gate 绕过）。
        val freshGate = BackupRestoreGate()
        h.check("阶段 0 的 gate 回滚 2 个未完成任务仍应失败", freshGate.rollbackToStage0(nonTerminalRoomTasks = 2).isFailure)
        h.eq("阶段 0 的 gate 被拒后模式仍为 LEGACY_RESTORE", RestoreMode.LEGACY_RESTORE, freshGate.mode)
        // 非法入参：负数拒绝。
        h.check("未完成任务数为负时回滚应失败", rollbackGate.rollbackToStage0(nonTerminalRoomTasks = -1).isFailure)
        h.eq("负数入参被拒后模式仍不变", RestoreMode.SCHEDULER_OWNS_RESTORE, rollbackGate.mode)

        // ---- 回滚守卫：无未完成任务时放行 ----
        h.check("Room 无未完成任务时回滚应成功", rollbackGate.rollbackToStage0(nonTerminalRoomTasks = 0).isSuccess)
        h.eq("回滚成功后模式为 LEGACY_RESTORE", RestoreMode.LEGACY_RESTORE, rollbackGate.mode)
        h.check("回滚成功后恢复从 MMKV 备份恢复", rollbackGate.shouldRestoreFromBackup())
        h.check("已是阶段 0 时重复回滚应成功（幂等）", rollbackGate.rollbackToStage0(nonTerminalRoomTasks = 0).isSuccess)
        h.eq("重复回滚后模式仍为 LEGACY_RESTORE", RestoreMode.LEGACY_RESTORE, rollbackGate.mode)

        // ---- 降级函数：Seal 7 态全覆盖（期望值按 DownloaderV2.enqueueFromBackup() 手写） ----
        h.eq(
            "Idle → Canceled(FetchInfo)",
            SealDownloadState.Canceled(SealRestartableAction.FetchInfo),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Idle),
        )
        h.eq(
            "FetchingInfo → Canceled(FetchInfo)",
            SealDownloadState.Canceled(SealRestartableAction.FetchInfo),
            BackupRestoreDowngrade.downgrade(SealDownloadState.FetchingInfo("seal-1")),
        )
        h.eq(
            "Running(progress=0.42) → Canceled(Download, progress=0.42) 进度必须保留",
            SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.42f),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Running("seal-1", progress = 0.42f, progressText = "42%")),
        )
        h.eq(
            "Running(默认进度 -1) → Canceled(Download, progress=-1) 哨兵值也保留",
            SealDownloadState.Canceled(SealRestartableAction.Download, progress = -1f),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Running("seal-1")),
        )
        h.eq(
            "ReadyWithInfo → Canceled(Download, progress=null)",
            SealDownloadState.Canceled(SealRestartableAction.Download, progress = null),
            BackupRestoreDowngrade.downgrade(SealDownloadState.ReadyWithInfo),
        )
        h.eq(
            "Canceled(Download, 0.5) 原样返回",
            SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.5f),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.5f)),
        )
        h.eq(
            "Canceled(FetchInfo) 原样返回",
            SealDownloadState.Canceled(SealRestartableAction.FetchInfo),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Canceled(SealRestartableAction.FetchInfo)),
        )
        h.eq(
            "Error(Download) 原样返回",
            SealDownloadState.Error(SealRestartableAction.Download),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Error(SealRestartableAction.Download)),
        )
        h.eq(
            "Error(FetchInfo) 原样返回",
            SealDownloadState.Error(SealRestartableAction.FetchInfo),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Error(SealRestartableAction.FetchInfo)),
        )
        h.eq(
            "Completed(有路径) 原样返回（上游已先过滤，走到这里只是防御）",
            SealDownloadState.Completed("/storage/video.mp4"),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Completed("/storage/video.mp4")),
        )
        h.eq(
            "Completed(null) 原样返回",
            SealDownloadState.Completed(null),
            BackupRestoreDowngrade.downgrade(SealDownloadState.Completed(null)),
        )

        // ---- 双源恢复非法：用 gate 状态表达 ----
        // gate 状态本身：模式是单个 enum，接管后 legacy 恢复即关闭，不存在两者同开的状态。
        val dualGate = BackupRestoreGate()
        h.check("阶段 0 的 gate：legacy 恢复开、调度器恢复关", dualGate.shouldRestoreFromBackup() && !dualGate.schedulerOwnsRestore)
        h.check("阶段 0 的 gate 恢复来源检查应通过", dualGate.checkRestoreSource().isSuccess)
        dualGate.takeoverByScheduler()
        h.check("阶段 1 的 gate：legacy 恢复关、调度器恢复开", !dualGate.shouldRestoreFromBackup() && dualGate.schedulerOwnsRestore)
        h.check("阶段 1 的 gate 恢复来源检查应通过", dualGate.checkRestoreSource().isSuccess)
        // 调用方手里的两个独立布尔开关同时为 true，就是双源恢复：守卫必须拦下。
        val dual = checkRestoreSource(legacyRestoreEnabled = true, schedulerRestoreEnabled = true)
        h.check("MMKV 与 Room 恢复同时启用应失败（双源非法）", dual.isFailure)
        h.check(
            "双源失败原因非空",
            dual.exceptionOrNull()?.message?.isNotBlank() == true,
        )
        h.check("仅 MMKV 恢复应通过", checkRestoreSource(legacyRestoreEnabled = true, schedulerRestoreEnabled = false).isSuccess)
        h.check("仅 Room 恢复应通过", checkRestoreSource(legacyRestoreEnabled = false, schedulerRestoreEnabled = true).isSuccess)
        h.check("零恢复源应通过（全新安装、无任务可恢复）", checkRestoreSource(legacyRestoreEnabled = false, schedulerRestoreEnabled = false).isSuccess)

        return h.report()
    }
}
