package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * 状态映射测试（M1_INTEGRATION.md §3 准入条件 2、§4）：
 * - 读方向：Seal 7 态 → tidedl-core 6 态，全映射，含 Canceled 的暂停标记分支；
 * - 写方向：tidedl-core 6 态 → Seal 7 态，全映射，含上下文分支；
 * - 应用方向：6（当前态）× 7（Seal 回调态）= 42 种组合全覆盖，
 *   期望值按 TaskStateMachine 迁移表逐格手写（不是用被测代码反推），
 *   含终态不可再迁移；另测暂停标记变体与往返一致性。
 * 并发数测试（准入条件 5）：调度器默认 maxConcurrent 为 3（与 Seal 一致）。
 */
object StateMappingTest {

    private val sealStates: List<Pair<String, SealDownloadState>> = listOf(
        "Idle" to SealDownloadState.Idle,
        "FetchingInfo" to SealDownloadState.FetchingInfo("seal-1"),
        "ReadyWithInfo" to SealDownloadState.ReadyWithInfo,
        "Running" to SealDownloadState.Running("seal-1", progress = 0.5f),
        "Canceled(Download)" to SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.5f),
        "Error(Download)" to SealDownloadState.Error(SealRestartableAction.Download),
        "Completed" to SealDownloadState.Completed("/storage/video.mp4"),
    )

    /**
     * 42 格期望表：行 = 任务当前态，列 = Seal 回调态（顺序同 [sealStates]）。
     * true = applySealState 应成功，false = 应失败（非法映射，不静默）。
     * 推导：目标态 = 映射表右列；成功当且仅当目标态 == 当前态（回调重放），
     * 或 TaskStateMachine 允许 当前态 → 目标态。
     */
    private val expectedMatrix: Map<TaskStatus, List<Boolean>> = mapOf(
        TaskStatus.QUEUED to listOf(true, true, true, true, true, false, false),
        TaskStatus.DOWNLOADING to listOf(false, true, false, true, true, true, true),
        TaskStatus.PAUSED to listOf(true, false, true, false, true, false, false),
        TaskStatus.FAILED to listOf(true, false, true, false, true, true, false),
        TaskStatus.COMPLETED to listOf(false, false, false, false, false, false, true),
        TaskStatus.CANCELLED to listOf(false, false, false, false, true, false, false),
    )

    fun runAll(): TestReport {
        val h = TestHarness("StateMappingTest")

        // ---- 读方向：Seal 7 态 → 6 态 ----
        h.eq("Idle → QUEUED", TaskStatus.QUEUED, StateMapping.toTaskStatus(SealDownloadState.Idle))
        h.eq("FetchingInfo → DOWNLOADING", TaskStatus.DOWNLOADING, StateMapping.toTaskStatus(SealDownloadState.FetchingInfo()))
        h.eq("ReadyWithInfo → QUEUED", TaskStatus.QUEUED, StateMapping.toTaskStatus(SealDownloadState.ReadyWithInfo))
        h.eq("Running → DOWNLOADING", TaskStatus.DOWNLOADING, StateMapping.toTaskStatus(SealDownloadState.Running()))
        h.eq("Error → FAILED", TaskStatus.FAILED, StateMapping.toTaskStatus(SealDownloadState.Error(SealRestartableAction.Download)))
        h.eq("Completed → COMPLETED", TaskStatus.COMPLETED, StateMapping.toTaskStatus(SealDownloadState.Completed(null)))

        // Canceled 的暂停标记分支（M1_INTEGRATION §4 缺口 1）
        val canceledDownload = SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.5f)
        val canceledFetch = SealDownloadState.Canceled(SealRestartableAction.FetchInfo)
        h.eq(
            "Canceled(Download)+暂停标记 → PAUSED",
            TaskStatus.PAUSED,
            StateMapping.toTaskStatus(canceledDownload, SealReadContext(pausedMarker = true)),
        )
        h.eq(
            "Canceled(Download)无暂停标记 → CANCELLED",
            TaskStatus.CANCELLED,
            StateMapping.toTaskStatus(canceledDownload, SealReadContext(pausedMarker = false)),
        )
        h.eq(
            "Canceled(FetchInfo)+暂停标记 → PAUSED（解析阶段暂停也是暂停）",
            TaskStatus.PAUSED,
            StateMapping.toTaskStatus(canceledFetch, SealReadContext(pausedMarker = true)),
        )
        h.eq(
            "Canceled(FetchInfo)无暂停标记 → CANCELLED",
            TaskStatus.CANCELLED,
            StateMapping.toTaskStatus(canceledFetch, SealReadContext(pausedMarker = false)),
        )

        // ---- 写方向：6 态 → Seal 7 态 ----
        h.eq(
            "QUEUED 无探查信息 → Idle",
            SealDownloadState.Idle,
            StateMapping.toSealState(TaskStatus.QUEUED).getOrNull(),
        )
        h.eq(
            "QUEUED 有探查信息 → ReadyWithInfo",
            SealDownloadState.ReadyWithInfo,
            StateMapping.toSealState(TaskStatus.QUEUED, SealWriteContext(hasInfo = true)).getOrNull(),
        )
        h.eq(
            "DOWNLOADING 探查中 → FetchingInfo",
            SealDownloadState.FetchingInfo("seal-1"),
            StateMapping.toSealState(
                TaskStatus.DOWNLOADING,
                SealWriteContext(phase = DownloadPhase.FETCHING_INFO, sealTaskId = "seal-1"),
            ).getOrNull(),
        )
        h.eq(
            "DOWNLOADING 下载中 → Running",
            SealDownloadState.Running("seal-1"),
            StateMapping.toSealState(
                TaskStatus.DOWNLOADING,
                SealWriteContext(phase = DownloadPhase.RUNNING, sealTaskId = "seal-1"),
            ).getOrNull(),
        )
        h.eq(
            "PAUSED → Canceled(Download, 保留进度)",
            SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.5f),
            StateMapping.toSealState(TaskStatus.PAUSED, SealWriteContext(retainedProgress = 0.5f)).getOrNull(),
        )
        h.eq(
            "FAILED → Error(Download)",
            SealDownloadState.Error(SealRestartableAction.Download),
            StateMapping.toSealState(TaskStatus.FAILED).getOrNull(),
        )
        h.eq(
            "COMPLETED → Completed(路径)",
            SealDownloadState.Completed("/storage/video.mp4"),
            StateMapping.toSealState(TaskStatus.COMPLETED, SealWriteContext(outputPath = "/storage/video.mp4")).getOrNull(),
        )
        h.eq(
            "CANCELLED → Canceled(Download)",
            SealDownloadState.Canceled(SealRestartableAction.Download),
            StateMapping.toSealState(TaskStatus.CANCELLED).getOrNull(),
        )

        // ---- 应用方向：6 × 7 全矩阵 ----
        for ((current, expectedRow) in expectedMatrix) {
            for ((index, pair) in sealStates.withIndex()) {
                val (sealName, sealState) = pair
                val result = StateMapping.applySealState(current, sealState)
                val expected = expectedRow[index]
                h.check(
                    "apply $current + $sealName 应${if (expected) "成功" else "失败"}",
                    result.isSuccess == expected,
                )
                if (expected) {
                    h.eq(
                        "apply $current + $sealName 目标态",
                        StateMapping.toTaskStatus(sealState),
                        result.getOrNull(),
                    )
                } else {
                    h.check("apply $current + $sealName 失败原因非空", result.exceptionOrNull()?.message?.isNotBlank() == true)
                }
            }
        }

        // ---- 暂停标记变体（不绕过迁移表）----
        h.eq(
            "DOWNLOADING + Canceled(Download)+暂停标记 → PAUSED（合法暂停）",
            TaskStatus.PAUSED,
            StateMapping.applySealState(
                TaskStatus.DOWNLOADING,
                canceledDownload,
                SealReadContext(pausedMarker = true),
            ).getOrNull(),
        )
        h.eq(
            "DOWNLOADING + Canceled(FetchInfo)+暂停标记 → PAUSED（解析阶段暂停）",
            TaskStatus.PAUSED,
            StateMapping.applySealState(
                TaskStatus.DOWNLOADING,
                canceledFetch,
                SealReadContext(pausedMarker = true),
            ).getOrNull(),
        )
        h.eq(
            "PAUSED + Canceled(FetchInfo)+暂停标记 → PAUSED（回调重放无操作）",
            TaskStatus.PAUSED,
            StateMapping.applySealState(
                TaskStatus.PAUSED,
                canceledFetch,
                SealReadContext(pausedMarker = true),
            ).getOrNull(),
        )
        h.check(
            "FAILED + Canceled(Download)+暂停标记仍失败（FAILED 不能直变 PAUSED）",
            StateMapping.applySealState(
                TaskStatus.FAILED,
                canceledDownload,
                SealReadContext(pausedMarker = true),
            ).isFailure,
        )
        h.check(
            "QUEUED + Completed 失败（QUEUED 不能直变 COMPLETED）",
            StateMapping.applySealState(TaskStatus.QUEUED, SealDownloadState.Completed(null)).isFailure,
        )
        h.check(
            "DOWNLOADING + Idle 失败（恢复不走映射函数）",
            StateMapping.applySealState(TaskStatus.DOWNLOADING, SealDownloadState.Idle).isFailure,
        )
        h.check(
            "PAUSED + Running 失败（继续须先回 QUEUED）",
            StateMapping.applySealState(TaskStatus.PAUSED, SealDownloadState.Running()).isFailure,
        )
        h.check(
            "COMPLETED + Running 失败（终态不可再迁移）",
            StateMapping.applySealState(TaskStatus.COMPLETED, SealDownloadState.Running()).isFailure,
        )

        // ---- 往返一致性 ----
        h.eq(
            "QUEUED → Idle → QUEUED 往返",
            TaskStatus.QUEUED,
            StateMapping.toTaskStatus(StateMapping.toSealState(TaskStatus.QUEUED).getOrThrow()),
        )
        h.eq(
            "PAUSED → Canceled → PAUSED 往返（带暂停标记）",
            TaskStatus.PAUSED,
            StateMapping.toTaskStatus(
                StateMapping.toSealState(TaskStatus.PAUSED, SealWriteContext(retainedProgress = 0.5f)).getOrThrow(),
                SealReadContext(pausedMarker = true),
            ),
        )
        h.eq(
            "COMPLETED → Completed → COMPLETED 往返",
            TaskStatus.COMPLETED,
            StateMapping.toTaskStatus(
                StateMapping.toSealState(TaskStatus.COMPLETED, SealWriteContext(outputPath = "/x.mp4")).getOrThrow(),
            ),
        )

        // ---- 并发数（准入条件 5）：默认 3，与 Seal 一致 ----
        h.eq(
            "调度器默认 maxConcurrent 为 3",
            3,
            InMemoryQueueScheduler(InMemoryTaskStore()).maxConcurrent,
        )

        return h.report()
    }
}
