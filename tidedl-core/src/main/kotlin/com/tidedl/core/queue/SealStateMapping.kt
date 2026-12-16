package com.tidedl.core.queue

/**
 * 状态映射：tidedl-core 6 态 ↔ Seal 7 态（M1_INTEGRATION.md §3 准入条件 2、§4）。
 *
 * 方向：以 tidedl-core 6 态为**对外唯一口径**（UI、Room、通知文案都说 6 态），
 * Seal 7 态只在适配器内部出现。
 *
 * 本文件是纯 Kotlin 映射层，不依赖 Seal 源码：[SealDownloadState] 是对上游
 * `com.tidedl.app.download.Task.DownloadState`（`upstream-seal/.../download/Task.kt`
 * 第 58–113 行，7 个子类）的**镜像**，只保留映射需要的字段。Seal 原类型里
 * 的 `Job`（执行期取消句柄）与 `Throwable`（错误原文）留在适配器层，
 * 不进本模块——映射函数必须是纯函数（无执行期上下文、无副作用）。
 *
 * 三个函数，分工不同：
 * - [StateMapping.toTaskStatus]：7 态 → 6 态，全映射（每个 Seal 态都有对应行）。
 * - [StateMapping.toSealState]：6 态 → 7 态，全映射，但有两处需要调用方给上下文
 *   （QUEUED 有无探查信息、DOWNLOADING 处于探查还是下载阶段），见 [SealWriteContext]。
 * - [StateMapping.applySealState]：把 Seal 回调的状态**应用到已有任务上**，是唯一
 *   会失败的映射：先按映射表算出目标态，再用 [TaskStateMachine.canTransition]
 *   校验迁移是否合法；非法一律返回 `Result.failure`，不静默猜一个最接近的值。
 *   终态、QUEUED → COMPLETED、DOWNLOADING → QUEUED、PAUSED → DOWNLOADING、
 *   Error/Canceled → Running（DOWNLOADING）都在这里被拦下。
 *
 * 两个必须显式传上下文的缺口（M1_INTEGRATION §4，静默不得）：
 * 1. PAUSED 无对应态：暂停 = 取消执行（`destroyProcessById` + Job 取消，
 *    进度保留在 Room）+ Room 侧记 PAUSED。适配器读回 V2 的 `Canceled` 时，
 *    必须先查 Room 的 PAUSED 标记（[SealReadContext.pausedMarker]），再决定
 *    读成 PAUSED 还是 CANCELLED；**不得把 `Canceled` 无条件读成 CANCELLED**，
 *    否则暂停会被显示成取消。暂停标记为真时不论 `action` 是 Download 还是
 *    FetchInfo 都读 PAUSED：用户在解析（FetchInfo）阶段点暂停，执行同样以
 *    Canceled(FetchInfo) 收尾，按 action 区分会把这次暂停误读成取消。
 * 2. ReadyWithInfo 的“已有信息”标记：6 态里没有位置，映射为 QUEUED 时须附带
 *    标记（[SealReadContext.hasInfo]）。标记丢失的后果只是重跑一次 `fetchInfo`
 *    （多一次探查），不是错误，但不得因此把任务标成 FAILED。
 *
 * 恢复路径（`recoverAfterRestart`：DOWNLOADING → QUEUED）**不走**本模块：
 * 它是重启恢复，不是状态映射；[applySealState] 遇到 DOWNLOADING → QUEUED
 * 会按表失败，调用方不得绕过这一点去“顺手恢复”。
 */
enum class SealRestartableAction {
    FetchInfo,
    Download,
}

/** Seal `DownloadState` 的纯 Kotlin 镜像（见文件头注释）。 */
sealed interface SealDownloadState {
    data object Idle : SealDownloadState
    data class FetchingInfo(val sealTaskId: String? = null) : SealDownloadState
    data object ReadyWithInfo : SealDownloadState
    data class Running(
        val sealTaskId: String? = null,
        val progress: Float = -1f,
        val progressText: String = "",
    ) : SealDownloadState

    data class Canceled(
        val action: SealRestartableAction,
        val progress: Float? = null,
    ) : SealDownloadState

    data class Error(val action: SealRestartableAction) : SealDownloadState
    data class Completed(val filePath: String?) : SealDownloadState
}

/** 读方向（Seal → TideDL）的上下文：调用方从 Room / 适配器查来，不得猜。 */
data class SealReadContext(
    /** Room 侧该任务是否记了 PAUSED 标记（见文件头缺口 1）。 */
    val pausedMarker: Boolean = false,
    /** 该任务是否已有探查信息（ReadyWithInfo 的“已有信息”标记，缺口 2）。 */
    val hasInfo: Boolean = false,
)

/** 写方向（TideDL → Seal）的上下文：调用方从任务实体查来，不得猜。 */
data class SealWriteContext(
    /** QUEUED 任务是否已有探查信息：有 → ReadyWithInfo，无 → Idle。 */
    val hasInfo: Boolean = false,
    /** DOWNLOADING 任务当前处于探查还是下载阶段。 */
    val phase: DownloadPhase = DownloadPhase.RUNNING,
    /** PAUSED 任务保留的下载进度（写进 Canceled.progress，供继续时参考）。 */
    val retainedProgress: Float? = null,
    /** COMPLETED 任务的最终文件路径（写进 Completed.filePath）。 */
    val outputPath: String? = null,
    /** FAILED 任务上次失败时正在做的动作（写进 Error.action）。 */
    val errorAction: SealRestartableAction = SealRestartableAction.Download,
    /** Seal 侧任务 id（执行期键，供 destroyProcessById / 通知 id 用）。 */
    val sealTaskId: String? = null,
)

enum class DownloadPhase {
    FETCHING_INFO,
    RUNNING,
}

object StateMapping {

    /**
     * Seal 7 态 → tidedl-core 6 态（M1_INTEGRATION §4 右表，全映射）。
     *
     * - Idle / ReadyWithInfo → QUEUED（后者须带 [SealReadContext.hasInfo] 标记，
     *   标记由调用方另行保存，本函数返回值里无法表达——标记丢失只多跑一次探查）。
     * - FetchingInfo / Running → DOWNLOADING。
     * - Error → FAILED；Completed → COMPLETED。
     * - Canceled → PAUSED（[SealReadContext.pausedMarker] 为真时，不论
     *   `action` 是 FetchInfo 还是 Download）或 CANCELLED（无暂停标记时）。
     */
    fun toTaskStatus(
        state: SealDownloadState,
        context: SealReadContext = SealReadContext(),
    ): TaskStatus =
        when (state) {
            SealDownloadState.Idle -> TaskStatus.QUEUED
            is SealDownloadState.FetchingInfo -> TaskStatus.DOWNLOADING
            SealDownloadState.ReadyWithInfo -> TaskStatus.QUEUED
            is SealDownloadState.Running -> TaskStatus.DOWNLOADING
            is SealDownloadState.Canceled ->
                if (context.pausedMarker) {
                    TaskStatus.PAUSED
                } else {
                    TaskStatus.CANCELLED
                }
            is SealDownloadState.Error -> TaskStatus.FAILED
            is SealDownloadState.Completed -> TaskStatus.COMPLETED
        }

    /**
     * tidedl-core 6 态 → Seal 7 态（M1_INTEGRATION §4 左表，全映射）。
     *
     * - QUEUED → Idle（无探查信息）或 ReadyWithInfo（有探查信息）。
     * - DOWNLOADING → FetchingInfo（探查中）或 Running（下载中），由
     *   [SealWriteContext.phase] 决定。
     * - PAUSED → Canceled(action=Download, progress=已保留进度），Room 侧另记 PAUSED。
     * - FAILED → Error；COMPLETED → Completed；CANCELLED → Canceled(action=Download)。
     *
     * 本函数是“读回”映射：它只回答“这个 6 态在 Seal 侧长什么样”，不判断
     * “能不能这么变”。执行 gating（终态不可再迁移等）由 [applySealState] 和
     * [TaskStateMachine] 负责，调用方不得拿本函数的返回值直接改任务状态。
     */
    fun toSealState(status: TaskStatus, context: SealWriteContext = SealWriteContext()): Result<SealDownloadState> =
        Result.success(
            when (status) {
                TaskStatus.QUEUED ->
                    if (context.hasInfo) SealDownloadState.ReadyWithInfo else SealDownloadState.Idle
                TaskStatus.DOWNLOADING ->
                    when (context.phase) {
                        DownloadPhase.FETCHING_INFO ->
                            SealDownloadState.FetchingInfo(context.sealTaskId)
                        DownloadPhase.RUNNING ->
                            SealDownloadState.Running(context.sealTaskId)
                    }
                TaskStatus.PAUSED ->
                    SealDownloadState.Canceled(
                        action = SealRestartableAction.Download,
                        progress = context.retainedProgress,
                    )
                TaskStatus.FAILED ->
                    SealDownloadState.Error(action = context.errorAction)
                TaskStatus.COMPLETED ->
                    SealDownloadState.Completed(filePath = context.outputPath)
                TaskStatus.CANCELLED ->
                    SealDownloadState.Canceled(action = SealRestartableAction.Download)
            },
        )

    /**
     * 把 Seal 回调的状态应用到已有任务上（适配器收到 V2 进度/状态回调时的唯一入口）。
     *
     * 1. 按 [StateMapping.toTaskStatus] 算出目标态；
     * 2. 目标态与当前态相同 → 成功（无操作，回调重放不算迁移）；
     * 3. 否则按 [TaskStateMachine.canTransition] 校验：合法 → 成功（返回目标态，
     *    调用方再用 `TaskStateMachine.transition` 落盘）；非法 → `Result.failure`，
     *    调用方按失败处理（记日志、任务置 FAILED 带可读原因），不得重试映射本身，
     *    更不得把 DOWNLOADING → QUEUED 当成恢复偷渡进来（恢复只走
     *    `QueueScheduler.recoverAfterRestart`）。
     */
    fun applySealState(
        current: TaskStatus,
        sealState: SealDownloadState,
        context: SealReadContext = SealReadContext(),
    ): Result<TaskStatus> {
        val target = toTaskStatus(sealState, context)
        if (target == current) return Result.success(target)
        if (!TaskStateMachine.canTransition(current, target)) {
            return Result.failure(
                IllegalStateException(
                    "非法状态映射：Seal $sealState → $target，但任务当前为 $current，不允许 $current → $target",
                ),
            )
        }
        return Result.success(target)
    }
}
