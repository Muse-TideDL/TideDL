package com.tidedl.core.queue

/**
 * 阶段 1 条件 4：`enqueueFromBackup()` 开关（M1_INTEGRATION.md §3 准入条件 4、§3 回退段）。
 *
 * 背景：Seal `DownloaderV2` 启动时调 `enqueueFromBackup()`，从 MMKV `TASK_LIST` 备份
 * 恢复未完成任务（见 `upstream-seal/.../download/DownloaderV2.kt` 第 100–160 行，
 * 只读上游，本文件不改上游）。阶段 1 调度器接管后，恢复源必须从 MMKV 换成 Room，
 * 否则重启后 MMKV 与 Room 各恢复一份，同一任务出现两次。
 *
 * 模式（同一时刻只能有一种）：
 * - [RestoreMode.LEGACY_RESTORE]（阶段 0 现状）：V2 启动时从 MMKV `TASK_LIST` 恢复；
 *   恢复时用 [BackupRestoreDowngrade.downgrade] 把进行中状态降级为可手动 restart 的
 *   `Canceled`（见下）。
 * - [RestoreMode.SCHEDULER_OWNS_RESTORE]（阶段 1）：V2 启动时为空，**不得再读 MMKV**；
 *   恢复只走 Room（`QueueScheduler.recoverAfterRestart`）。
 *
 * MMKV 备份写入在阶段 1 可暂时保留（V2 内部仍在写），只作为“Room 损坏时的最后人工
 * 恢复源”，**任何代码不得在阶段 1 读取它**——[BackupRestoreGate.shouldRestoreFromBackup]
 * 在阶段 1 返回 false，就是这条禁令的执行点。
 *
 * 回退（M1_INTEGRATION §3 回退段）：关掉接管开关、恢复阶段 0 时，Room 表保留但不再被读；
 * 已入 Room 的未完成任务须一次性导出回 MMKV 格式，或明确告知用户“升级后未完成任务需重下”
 * （二选一，写进发布说明，**不得静默丢任务**）。[BackupRestoreGate.rollbackToStage0]
 * 就是这条回退的守卫：Room 里还有未完成任务时拒绝回滚，调用方须先导出或拿到用户确认。
 *
 * 恢复来源唯一性：同一启动内只能有一个恢复源（MMKV 或 Room），双源恢复是非法状态。
 * 模式是单个 enum，双源在 gate 的状态里无法表示；[checkRestoreSource] 是给调用方
 * （Seal 侧启动路径，手里是两个独立布尔开关时）与测试用的显式守卫，两个源同时启用
 * 即返回 failure。零源是允许的（全新安装、无任务可恢复），不是错误。
 *
 * 模式的持久化落地点：DataStore / 偏好设置（Seal 侧 Android 实现，建议键名
 * `tidedl_restore_mode`，值 `legacy_restore` / `scheduler_owns_restore`——本文件不
 * 引入 Android 依赖，故只留接口 [RestoreModeStore]；生产实现由 Seal 侧提供，
 * 本文件只给内存实现 [InMemoryRestoreModeStore] 供测试）。生产代码必须用
 * [BackupRestoreGate.load] 从 store 读回已持久化的模式再建 gate，不得每次都
 * `BackupRestoreGate()` 默认构造，否则重启后会丢了阶段 1 的接管状态、V2 又从 MMKV
 * 恢复，造成双源恢复。
 *
 * 本文件是纯 Kotlin 标准库，零依赖；Seal 侧的改动（在 `DownloaderV2Impl` 里按
 * [BackupRestoreGate.shouldRestoreFromBackup] 决定是否调 `enqueueFromBackup()`）
 * 留待构建恢复后做。
 */
enum class RestoreMode {
    /** 阶段 0：V2 从 MMKV `TASK_LIST` 恢复。 */
    LEGACY_RESTORE,

    /** 阶段 1：V2 启动为空，Room 拥有恢复。 */
    SCHEDULER_OWNS_RESTORE,
}

/**
 * 恢复模式的持久化接口。纯 Kotlin 层只定读写形状，不定存储介质：
 * 生产实现落在 Seal 侧（DataStore / 偏好设置），见文件头“模式的持久化落地点”。
 */
interface RestoreModeStore {
    /** 读回已保存的模式；从未保存过返回 null（调用方按 [RestoreMode.LEGACY_RESTORE] 处理）。 */
    fun load(): RestoreMode?

    /** 保存模式；保存失败应抛异常，调用方（[BackupRestoreGate]）会把它转成失败的 Result。 */
    fun save(mode: RestoreMode)
}

/** [RestoreModeStore] 的内存实现，仅供测试；生产不得用它（进程退出即丢模式）。 */
class InMemoryRestoreModeStore(initial: RestoreMode? = null) : RestoreModeStore {
    private var stored: RestoreMode? = initial

    override fun load(): RestoreMode? = stored

    override fun save(mode: RestoreMode) {
        stored = mode
    }
}

/**
 * `enqueueFromBackup()` 的开关（阶段 1 条件 4）。
 *
 * 两条不变量，由本类的方法保证、由测试锁定：
 * 1. 同一启动内只能有一个恢复源（见 [checkRestoreSource]）。
 * 2. 回滚不得静默丢任务（见 [rollbackToStage0]）。
 *
 * 注意：接管（[takeoverByScheduler]）本身不做 MMKV → Room 的数据迁移
 * （M1_INTEGRATION §5 的一次性迁移是独立步骤，在阶段 1 首次启动时做）；
 * 它只翻“谁负责恢复”这个开关。调用接管前，调用方须先确认阶段 1 的其余准入条件
 * （Room 已建表、id 映射表已落地等）已满足——本 gate 不检查 Room 是否就绪。
 */
class BackupRestoreGate(
    initialMode: RestoreMode = RestoreMode.LEGACY_RESTORE,
    private val store: RestoreModeStore = InMemoryRestoreModeStore(initialMode),
) {
    /** 当前模式。只能经 [takeoverByScheduler] / [rollbackToStage0] 改变，不得直接改。 */
    var mode: RestoreMode = initialMode
        private set

    /** 阶段 1 是否已接管恢复（与 [shouldRestoreFromBackup] 互斥，二者必有一真一假）。 */
    val schedulerOwnsRestore: Boolean get() = mode == RestoreMode.SCHEDULER_OWNS_RESTORE

    /**
     * Seal 侧在 V2 启动时问的唯一问题：这次启动要不要从 MMKV 备份恢复？
     * 仅 [RestoreMode.LEGACY_RESTORE] 为 true；阶段 1 为 false，V2 启动为空。
     */
    fun shouldRestoreFromBackup(): Boolean = mode == RestoreMode.LEGACY_RESTORE

    /**
     * 阶段 0 → 1：调度器接管恢复。
     *
     * 成功后 V2 不得再读 MMKV（[shouldRestoreFromBackup] 变 false）。
     * 重复调用幂等：已接管时直接成功，不重复写 store。
     * 先持久化新模式、再翻内存里的 mode：持久化失败时返回 failure 且 mode 保持
     * LEGACY_RESTORE——若先翻内存后持久化失败，重启后会回到阶段 0 而本次启动却
     * 按阶段 1 跑，MMKV 与 Room 会双源恢复。
     */
    fun takeoverByScheduler(): Result<Unit> {
        if (mode == RestoreMode.SCHEDULER_OWNS_RESTORE) return Result.success(Unit)
        val saved = runCatching { store.save(RestoreMode.SCHEDULER_OWNS_RESTORE) }
        if (saved.isFailure) {
            return Result.failure(
                IllegalStateException(
                    "接管失败：恢复模式未能持久化，仍保持 LEGACY_RESTORE；" +
                        "V2 继续从 MMKV 恢复，不得按阶段 1 启动。",
                    saved.exceptionOrNull(),
                ),
            )
        }
        mode = RestoreMode.SCHEDULER_OWNS_RESTORE
        return Result.success(Unit)
    }

    /**
     * 阶段 1 → 0：回滚守卫（M1_INTEGRATION §3 回退段）。
     *
     * @param nonTerminalRoomTasks Room 里未完成任务的数量（非终态，即非
     *   COMPLETED / CANCELLED 的任务数；由调用方从 Room 数来，本函数只校验不猜）。
     *
     * 检查顺序是刻意的，先守卫、后幂等：
     * 1. 数量为负 → failure（非法入参，mode 不变）。
     * 2. 数量 > 0 → failure，mode 不变。调用方须先执行二选一：把这些任务导出回
     *   MMKV（`TASK_LIST` 格式），或拿到用户确认丢弃后重下（写进发布说明）；
     *   **不得静默丢任务**。这一步在已是 LEGACY_RESTORE 时也执行——否则调用方
     *   换一个新 gate 再调回滚就能绕过守卫。
     * 3. 数量为 0 且已是 LEGACY_RESTORE → 成功（幂等，无事可做）。
     * 4. 数量为 0 且为 SCHEDULER_OWNS_RESTORE → 先持久化 LEGACY_RESTORE 再翻
     *   mode；持久化失败则返回 failure 且 mode 不变（同 [takeoverByScheduler]）。
     */
    fun rollbackToStage0(nonTerminalRoomTasks: Int): Result<Unit> {
        if (nonTerminalRoomTasks < 0) {
            return Result.failure(
                IllegalArgumentException("回滚被拒绝：未完成任务数不能为负（收到 $nonTerminalRoomTasks）。"),
            )
        }
        if (nonTerminalRoomTasks > 0) {
            return Result.failure(
                IllegalStateException(
                    "回滚被拒绝：Room 里还有 $nonTerminalRoomTasks 个未完成任务。" +
                        "须先把它们导出回 MMKV（TASK_LIST），或由用户确认丢弃后重下" +
                        "（二选一，写进发布说明）；不得静默丢任务。",
                ),
            )
        }
        if (mode == RestoreMode.LEGACY_RESTORE) return Result.success(Unit)
        val saved = runCatching { store.save(RestoreMode.LEGACY_RESTORE) }
        if (saved.isFailure) {
            return Result.failure(
                IllegalStateException(
                    "回滚失败：恢复模式未能持久化，仍保持 SCHEDULER_OWNS_RESTORE；Room 继续拥有恢复。",
                    saved.exceptionOrNull(),
                ),
            )
        }
        mode = RestoreMode.LEGACY_RESTORE
        return Result.success(Unit)
    }

    /**
     * 本 gate 当前模式的恢复来源唯一性检查：把 mode 拆成两个布尔开关再过
     * [checkRestoreSource]。mode 是单个 enum，正常情况下恒为单源、本函数恒成功；
     * 它存在的意义是让 Seal 侧启动路径在恢复前显式断言一次不变量，而不是默许。
     */
    fun checkRestoreSource(): Result<Unit> =
        checkRestoreSource(
            legacyRestoreEnabled = shouldRestoreFromBackup(),
            schedulerRestoreEnabled = schedulerOwnsRestore,
        )

    companion object {
        /**
         * 生产建 gate 的唯一入口：从 store 读回已持久化的模式；从未保存过则为
         * LEGACY_RESTORE（阶段 0 现状）。直接 `BackupRestoreGate()` 默认构造只
         * 用于测试与首次启动。
         */
        fun load(store: RestoreModeStore): BackupRestoreGate {
            val persisted = store.load() ?: RestoreMode.LEGACY_RESTORE
            return BackupRestoreGate(persisted, store)
        }
    }
}

/**
 * 恢复来源唯一性守卫。
 *
 * 同一启动内只能有一个恢复源（MMKV 或 Room）：两个开关同时为 true 是非法状态，
 * 返回 failure（失败原因里写明是双源恢复）；其余组合均成功——恰好一个源是正常情况，
 * 零个源也允许（全新安装、无任务可恢复，不是错误）。
 * 本函数是纯函数，不读、不改任何 gate 状态。
 */
fun checkRestoreSource(
    legacyRestoreEnabled: Boolean,
    schedulerRestoreEnabled: Boolean,
): Result<Unit> =
    if (legacyRestoreEnabled && schedulerRestoreEnabled) {
        Result.failure(
            IllegalStateException(
                "非法恢复源：同一启动内不得同时启用 MMKV 恢复与 Room 恢复（双源恢复）；只能有一个恢复源。",
            ),
        )
    } else {
        Result.success(Unit)
    }

/**
 * `DownloaderV2.enqueueFromBackup()` 的降级规则，逐条镜像为纯函数。
 *
 * 镜像来源（只读上游）：`upstream-seal/.../download/DownloaderV2.kt` 第 100–160 行，
 * `enqueueFromBackup()` 内的 `when (preState)`：
 * - `FetchingInfo` / `Idle` → `Canceled(action = FetchInfo)`；
 * - `Running` → `Canceled(action = Download, progress = preState.progress)`（进度保留）；
 * - `ReadyWithInfo` → `Canceled(action = Download, progress = null)`；
 * - 其余（`Canceled` / `Error` / `Completed`）→ 保持原态。
 * 上游在降级前已把 `Completed` 过滤掉（decode 后 `.filter { !is Completed }`），
 * 所以 `Completed` 走到这里只是防御性原样返回，不复活、不降级终态。
 *
 * 调用约定（必读）：**本函数只在 [RestoreMode.LEGACY_RESTORE] 模式下由 Seal 侧调用**，
 * 即只在 V2 从 MMKV 恢复的那条路上用；**阶段 1 不调用它**——阶段 1 的 V2 启动为空，
 * 恢复只走 Room（`QueueScheduler.recoverAfterRestart`），MMKV 备份不再被读。
 * 阶段 1 的调用方若误调本函数，会把 Room 恢复的路与 MMKV 降级的路混起来；
 * 防呆办法是调用前先问 `gate.shouldRestoreFromBackup()`，为 false 时直接跳过恢复。
 *
 * 纯函数：不读 MMKV、不读 Room、无副作用；`FetchingInfo` / `Running` 自带的
 * `sealTaskId` 是执行期键（供 `destroyProcessById` 用），重启后失效，降级时不保留。
 */
object BackupRestoreDowngrade {

    fun downgrade(state: SealDownloadState): SealDownloadState =
        when (state) {
            SealDownloadState.Idle ->
                SealDownloadState.Canceled(action = SealRestartableAction.FetchInfo)
            is SealDownloadState.FetchingInfo ->
                SealDownloadState.Canceled(action = SealRestartableAction.FetchInfo)
            is SealDownloadState.Running ->
                SealDownloadState.Canceled(
                    action = SealRestartableAction.Download,
                    progress = state.progress,
                )
            SealDownloadState.ReadyWithInfo ->
                SealDownloadState.Canceled(
                    action = SealRestartableAction.Download,
                    progress = null,
                )
            is SealDownloadState.Canceled -> state
            is SealDownloadState.Error -> state
            is SealDownloadState.Completed -> state
        }
}
