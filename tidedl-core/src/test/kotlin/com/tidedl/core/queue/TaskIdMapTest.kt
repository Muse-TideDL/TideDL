package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * id 双向映射表测试（M1_INTEGRATION.md §3 准入条件 3、§5）：
 * - 双向查找、重复注册幂等、两种冲突失败且原绑定不变；
 * - 非法 id（taskId 无 "task_" 前缀、sealId 为空或以 "task_" 开头）失败；
 * - 删除语义（删一边即删整对、删不存在的键返回 false、删后可重新注册）；
 * - Seal 回调态解析（只有 FetchingInfo/Running 能查到 taskId，其余态返回 null）；
 * - 与 StateMapping.applySealState 的衔接（查到的 taskId 交给映射应用）；
 * - MMKV 迁移场景：旧 Seal id 逐条 register，冲突的一条失败不阻塞其余。
 *
 * 测试里的 Seal id 按上游确定性格式手写（只读核实，
 * `upstream-seal/.../download/Task.kt:23-24`）：
 * `"${url}_${type.id}_${preferences.hashCode()}"`，URL 类型 type.id 为 ""，
 * 故形如 `"https://example.com/v/1__123456789"`（注意 url 与 hash 之间的双下划线）。
 */
object TaskIdMapTest {

    private const val TASK_1 = "task_1790000000000_0_123456"
    private const val TASK_2 = "task_1790000000001_1_654321"
    private const val TASK_3 = "task_1790000000002_2_111111"
    private const val SEAL_1 = "https://example.com/v/1__123456789"
    private const val SEAL_2 = "https://example.com/v/2__987654321"
    private const val SEAL_3 = "https://example.com/v/3__555555555"

    fun runAll(): TestReport {
        val h = TestHarness("TaskIdMapTest")

        // ---- 双向查找 ----
        run {
            val map = InMemoryTaskIdMap()
            h.check("register 成功", map.register(TASK_1, SEAL_1).isSuccess)
            h.eq("lookupTaskId(sealId) → taskId", TASK_1, map.lookupTaskId(SEAL_1))
            h.eq("lookupSealId(taskId) → sealId", SEAL_1, map.lookupSealId(TASK_1))
            h.eq("size 为 1", 1, map.size())
            h.eq("查不到的 sealId → null", null, map.lookupTaskId("https://example.com/v/9__000000000"))
            h.eq("查不到的 taskId → null", null, map.lookupSealId("task_1790000000099_9_999999"))
        }

        // ---- 重复注册同一对：幂等成功 ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            h.check("重复 register 同一对成功", map.register(TASK_1, SEAL_1).isSuccess)
            h.check("重复 register 第三次仍成功", map.register(TASK_1, SEAL_1).isSuccess)
            h.eq("幂等后 size 仍为 1", 1, map.size())
            h.eq("幂等后绑定不变", SEAL_1, map.lookupSealId(TASK_1))
        }

        // ---- 冲突 1：同一 taskId 绑不同 sealId → 失败，原绑定不变 ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            val result = map.register(TASK_1, SEAL_2)
            h.check("taskId 冲突 register 失败", result.isFailure)
            h.eq("冲突后原 sealId 绑定不变", SEAL_1, map.lookupSealId(TASK_1))
            h.eq("冲突的 sealId 未被反向绑定", null, map.lookupTaskId(SEAL_2))
            h.eq("冲突后 size 仍为 1", 1, map.size())
        }

        // ---- 冲突 2：同一 sealId 绑不同 taskId → 失败，原绑定不变 ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            val result = map.register(TASK_2, SEAL_1)
            h.check("sealId 冲突 register 失败", result.isFailure)
            h.eq("冲突后原 taskId 绑定不变", TASK_1, map.lookupTaskId(SEAL_1))
            h.eq("冲突的 taskId 未被正向绑定", null, map.lookupSealId(TASK_2))
            h.eq("冲突后 size 仍为 1", 1, map.size())
        }

        // ---- 冲突后仍可注册无关的新对（冲突不污染整表） ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            map.register(TASK_1, SEAL_2) // 失败，忽略
            map.register(TASK_2, SEAL_1) // 失败，忽略
            h.check("冲突后注册无关对成功", map.register(TASK_2, SEAL_2).isSuccess)
            h.eq("无关对注册后 size 为 2", 2, map.size())
        }

        // ---- 非法 id 失败 ----
        run {
            val map = InMemoryTaskIdMap()
            h.check("taskId 无 task_ 前缀失败", map.register("1790000000000_0_123456", SEAL_1).isFailure)
            h.check("taskId 恰为 task_ 本身失败", map.register("task_", SEAL_1).isFailure)
            h.check("taskId 为空失败", map.register("", SEAL_1).isFailure)
            h.check("sealId 为空失败", map.register(TASK_1, "").isFailure)
            h.check("sealId 全空白失败", map.register(TASK_1, "   ").isFailure)
            h.check("sealId 以 task_ 开头失败", map.register(TASK_1, "task_1790000000000_0_123456").isFailure)
            h.eq("非法注册后表仍为空", 0, map.size())
            h.eq("非法注册的 taskId 查不到", null, map.lookupSealId(TASK_1))
        }

        // ---- 删除语义：删一边即删整对 ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            map.register(TASK_2, SEAL_2)
            h.check("removeByTaskId 删到返回 true", map.removeByTaskId(TASK_1))
            h.eq("删 taskId 后正向查不到", null, map.lookupSealId(TASK_1))
            h.eq("删 taskId 后反向也查不到", null, map.lookupTaskId(SEAL_1))
            h.eq("删一对后 size 为 1", 1, map.size())
            h.eq("另一对不受影响", SEAL_2, map.lookupSealId(TASK_2))
            h.check("removeBySealId 删到返回 true", map.removeBySealId(SEAL_2))
            h.eq("删 sealId 后反向查不到", null, map.lookupTaskId(SEAL_2))
            h.eq("删 sealId 后正向也查不到", null, map.lookupSealId(TASK_2))
            h.eq("全删后 size 为 0", 0, map.size())
            h.check("删不存在的 taskId 返回 false", !map.removeByTaskId(TASK_1))
            h.check("删不存在的 sealId 返回 false", !map.removeBySealId(SEAL_1))
        }

        // ---- contains / allPairs ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            map.register(TASK_2, SEAL_2)
            h.check("containsTaskId 已注册为 true", map.containsTaskId(TASK_1))
            h.check("containsTaskId 未注册为 false", !map.containsTaskId(TASK_3))
            h.check("containsSealId 已注册为 true", map.containsSealId(SEAL_2))
            h.check("containsSealId 未注册为 false", !map.containsSealId(SEAL_3))
            h.eq(
                "allPairs 按注册顺序返回全部对",
                listOf(TASK_1 to SEAL_1, TASK_2 to SEAL_2),
                map.allPairs(),
            )
            map.removeByTaskId(TASK_1)
            h.check("删除后 containsTaskId 为 false", !map.containsTaskId(TASK_1))
            h.eq("删除后 allPairs 只剩一对", listOf(TASK_2 to SEAL_2), map.allPairs())
        }

        // ---- 删后可重新注册（同一对或换绑都允许） ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            map.removeByTaskId(TASK_1)
            h.check("删后重注册同一对成功", map.register(TASK_1, SEAL_1).isSuccess)
            map.removeBySealId(SEAL_1)
            h.check("删后 taskId 换绑新 sealId 成功", map.register(TASK_1, SEAL_2).isSuccess)
            h.eq("换绑后查到新 sealId", SEAL_2, map.lookupSealId(TASK_1))
            h.eq("换绑后旧 sealId 查不到", null, map.lookupTaskId(SEAL_1))
        }

        // ---- Seal 回调态解析 ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            h.eq(
                "FetchingInfo(sealId) → taskId",
                TASK_1,
                map.resolveTaskIdFor(SealDownloadState.FetchingInfo(SEAL_1)),
            )
            h.eq(
                "Running(sealId) → taskId",
                TASK_1,
                map.resolveTaskIdFor(SealDownloadState.Running(SEAL_1, progress = 0.5f)),
            )
            h.eq(
                "FetchingInfo(sealId=null) → null",
                null,
                map.resolveTaskIdFor(SealDownloadState.FetchingInfo(null)),
            )
            h.eq(
                "Running(sealId=null) → null",
                null,
                map.resolveTaskIdFor(SealDownloadState.Running(null)),
            )
            h.eq(
                "FetchingInfo(未绑定的 sealId) → null",
                null,
                map.resolveTaskIdFor(SealDownloadState.FetchingInfo(SEAL_3)),
            )
            h.eq("Idle → null", null, map.resolveTaskIdFor(SealDownloadState.Idle))
            h.eq("ReadyWithInfo → null", null, map.resolveTaskIdFor(SealDownloadState.ReadyWithInfo))
            h.eq(
                "Canceled → null（终态回调不带 sealTaskId）",
                null,
                map.resolveTaskIdFor(SealDownloadState.Canceled(SealRestartableAction.Download, progress = 0.5f)),
            )
            h.eq(
                "Error → null",
                null,
                map.resolveTaskIdFor(SealDownloadState.Error(SealRestartableAction.Download)),
            )
            h.eq(
                "Completed → null",
                null,
                map.resolveTaskIdFor(SealDownloadState.Completed("/storage/video.mp4")),
            )
        }

        // ---- 与 StateMapping.applySealState 的衔接 ----
        run {
            val map = InMemoryTaskIdMap()
            map.register(TASK_1, SEAL_1)
            // 适配器流程：回调态 → 查表得 taskId → 交给 applySealState。
            val taskId = map.resolveTaskIdFor(SealDownloadState.Running(SEAL_1, progress = 0.5f))
            h.eq("衔接：Running 回调查到 taskId", TASK_1, taskId)
            val applied = taskId?.let {
                StateMapping.applySealState(TaskStatus.QUEUED, SealDownloadState.Running(SEAL_1, progress = 0.5f))
            }
            h.eq("衔接：QUEUED + Running → DOWNLOADING", TaskStatus.DOWNLOADING, applied?.getOrNull())
            // 终态回调查不到 taskId：适配器不得猜，必须用执行开始时记下的上下文。
            val terminalTaskId = map.resolveTaskIdFor(
                SealDownloadState.Canceled(SealRestartableAction.Download),
            )
            h.eq("衔接：Canceled 回调查不到 taskId（须用执行上下文）", null, terminalTaskId)
        }

        // ---- MMKV 迁移场景：旧 Seal id 逐条 register，冲突一条不阻塞其余 ----
        // 模拟 M1_INTEGRATION §5：MMKV TASK_LIST 里 4 条未完成旧任务首次启动时迁移，
        // 每条生成新 task_ id、旧 Seal id 写入映射表；其中第 3 条的 Seal id
        // 已被另一任务占用（例如用户在旧版里对同一链接改了偏好、hash 碰撞，
        // 或迁移重跑时旧绑定未清），该条失败，但其余 3 条继续，迁移不中断。
        // 演示用 registerAll 式循环（for + 逐条收集结果），不另造批量接口：
        // 迁移是一次性启动逻辑，批量语义（部分成功）不值得进 TaskIdMap 的公共接口。
        run {
            val map = InMemoryTaskIdMap()
            // 迁移前已有一条绑定：SEAL_2 已被 TASK_2 占用（模拟“迁移重跑 / 旧绑定未清”）。
            map.register(TASK_2, SEAL_2)

            // MMKV 里的 4 条旧任务（url 相同、偏好不同 → Seal id 不同；第 3 条撞上已有绑定）。
            val legacySealIds = listOf(SEAL_1, "https://example.com/v/4__111111111", SEAL_2, SEAL_3)
            val newTaskIds = listOf(
                "task_1790000000100_0_000001",
                "task_1790000000101_1_000002",
                "task_1790000000102_2_000003", // 对应 SEAL_2：冲突
                "task_1790000000103_3_000004",
            )
            val migrated = mutableListOf<Pair<String, String>>()
            val failed = mutableListOf<Pair<String, String>>()
            for ((taskId, sealId) in newTaskIds.zip(legacySealIds)) {
                val result = map.register(taskId, sealId)
                if (result.isSuccess) migrated.add(taskId to sealId) else failed.add(taskId to sealId)
            }
            h.eq("迁移：成功 3 条", 3, migrated.size)
            h.eq("迁移：失败 1 条", 1, failed.size)
            h.eq(
                "迁移：失败的是撞上已有绑定的那条",
                listOf("task_1790000000102_2_000003" to SEAL_2),
                failed,
            )
            h.eq("迁移：其余 3 条都可正向查到", SEAL_1, map.lookupSealId("task_1790000000100_0_000001"))
            h.eq("迁移：其余 3 条都可反向查到", "task_1790000000103_3_000004", map.lookupTaskId(SEAL_3))
            h.eq(
                "迁移：冲突条的原绑定不变（仍指向旧 taskId）",
                TASK_2,
                map.lookupTaskId(SEAL_2),
            )
            h.eq("迁移：冲突条的新 taskId 未被写入", null, map.lookupSealId("task_1790000000102_2_000003"))
            h.eq("迁移后总数 = 原有 1 + 成功 3", 4, map.size())
        }

        return h.report()
    }
}
