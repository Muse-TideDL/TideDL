# TideDL 阶段 1 准入条件 2、5 闭合记录

- 日期：2026-12-07
- 背景：`M1_INTEGRATION.md` §3 准入条件 2（状态映射纯函数）、5（并发数 3），§4 状态映射表。
  Q-13（条件 6）已于 2026-12-07 闭合（见 `Q13_CLOSURE.md`），本次按同一模式
  （纯 Kotlin、不碰 Gradle、不碰 `other_tcp`）闭合条件 2 与 5。
  用户 2026-12-07 03:01 已叫停 Gradle/回环重试，本次工作全程只用 kotlinc + JDK 21 跑纯 Kotlin 测试。
- 状态：**条件 2、5 已闭合，阶段 1 准入现为 3/6**（2、5、6 满足；1、3、4 仍待做）。

## 1. 条件 2：状态映射纯函数

新增 `tidedl-core/src/main/kotlin/com/tidedl/core/queue/SealStateMapping.kt`：

- `SealDownloadState`：上游 `Task.DownloadState`（只读对照
  `upstream-seal/app/src/main/java/com/junkfood/seal/download/Task.kt` 第 58–113 行，
  7 个子类）的纯 Kotlin 镜像，只保留映射需要的字段。Seal 原类型里的 `Job`
  （执行期取消句柄）与 `Throwable` 留在适配器层，不进映射模块——映射函数必须是纯函数。
- `StateMapping.toTaskStatus`（Seal 7 态 → 6 态，全映射）：Idle/ReadyWithInfo → QUEUED，
  FetchingInfo/Running → DOWNLOADING，Error → FAILED，Completed → COMPLETED，
  Canceled → PAUSED（仅 `action == Download` 且 Room 有 PAUSED 标记时）或 CANCELLED。
- `StateMapping.toSealState`（6 态 → Seal 7 态，全映射，返回 `Result`）：
  QUEUED → Idle/ReadyWithInfo（由 `hasInfo` 决定），DOWNLOADING → FetchingInfo/Running
  （由 `phase` 决定），PAUSED → Canceled(Download, progress=已保留进度），
  FAILED → Error，COMPLETED → Completed，CANCELLED → Canceled(Download)。
  本函数是“读回”映射，不判断能不能这么变；执行 gating 由 `applySealState` 负责。
- `StateMapping.applySealState`（唯一会失败的映射）：先按映射表算目标态，
  目标态等于当前态时成功（回调重放不算迁移）；否则用 `TaskStateMachine.canTransition`
  校验，非法一律返回 `Result.failure`，不静默猜值。恢复路径（DOWNLOADING → QUEUED）
  不走本函数，只走 `QueueScheduler.recoverAfterRestart`。
- 两个须显式传上下文的缺口（§4，静默不得）：PAUSED 无对应态（读回 `Canceled` 须先查
  Room 的 PAUSED 标记，且只有 `action == Download` 的取消才可能是暂停；
  `action == FetchInfo` 的取消一律读成 CANCELLED）；ReadyWithInfo 的“已有信息”标记
  （`SealReadContext.hasInfo`，丢了只多跑一次探查，不得标 FAILED）。

## 2. 条件 5：并发数 3

- `InMemoryQueueScheduler` 默认 `maxConcurrent` 由 2 改为 3（`QueueScheduler.kt`），
  与 Seal 现状一致（M1_INTEGRATION §3 条件 5；阶段 0“并发数保持 Seal 的 3，
  不引入调度器的 2”）。服务侧 `DownloadForegroundService` 用默认构造，
  随默认值走；现有测试显式传 `maxConcurrent = 2`，不受影响。

## 3. 改动的文件

- `tidedl-core/src/main/kotlin/com/tidedl/core/queue/SealStateMapping.kt`（新增）：
  `SealRestartableAction`、`SealDownloadState`、`SealReadContext`、`SealWriteContext`、
  `DownloadPhase`、`StateMapping`（`toTaskStatus` / `toSealState` / `applySealState`）。
- `tidedl-core/src/main/kotlin/com/tidedl/core/queue/QueueScheduler.kt`：
  `InMemoryQueueScheduler` 默认 `maxConcurrent` 2 → 3。
- `tidedl-core/src/test/kotlin/com/tidedl/core/queue/StateMappingTest.kt`（新增）：
  111 项检查——读方向 9 项、写方向 8 项、6×7 应用矩阵 84 项（42 格期望值按
  `TaskStateMachine` 迁移表逐格手写：成功 19 格、失败 23 格）、暂停标记变体 6 项、
  往返一致性 3 项、默认并发数 1 项。
- `tidedl-core/src/test/kotlin/com/tidedl/core/TestMain.kt`：注册 `StateMappingTest`。
- 本文件；`M1_INTEGRATION.md` §3 条件 2、5 与 §9 状态更新为已闭合。

## 4. 验证

命令：`PATH=~/workspace/tools/jdk-21.0.13.1+2/bin:~/workspace/tools/kotlinc/bin:$PATH`
`cd ~/workspace/tidedl/tidedl-core && ./run_tests.sh`（kotlinc 2.0.20 + JDK 21）

| 套件 | 通过/总数 |
|---|---|
| LinkRouterTest | 214/214 |
| NamingTemplateTest | 21/21 |
| TaskStateMachineTest | 37/37 |
| StateMappingTest | 111/111（新增） |
| EngineArgsTest | 59/59 |
| KernelUpdaterTest | 18/18 |
| CookieStoreTest | 71/71 |
| NativeImageExtractorTest | 91/91 |
| PreviewModelTest | 36/36 |
| **合计** | **658/658，0 失败**（Q-13 时为 547/547） |

## 5. 下一步（仍按 M1_REPORT.md §9）

1. 构建环境仍阻塞（Gradle assembleDebug 未跑通，用户已叫停本机重试）——
   换有正常 Java TCP 权限的开发机，或用户确认 `other_tcp` 设置生效并重启会话后重验。
2. 阶段 1 准入剩余 3 条：
   - 条件 1：`TideDlDatabase` + `TaskDao`（Room 建表 + 迁移/建库测试）——需 Android/Room，
     本机 kotlinc 无法验证，留待构建环境恢复后做；
   - 条件 3：`DownloadTask.id` ↔ Seal `Task.id` 双向映射表（`legacy_id_map` 或
     `legacySealId` 字段二选一，建表时定）+ 取消路径端到端打通；
   - 条件 4：`DownloaderV2Impl.enqueueFromBackup()` 开关（调度器接管期间 V2 启动时为空，
     不再从 MMKV `TASK_LIST` 恢复）——Seal 侧改动，需构建/真机验证。
   条件 2、3 的衔接点：`legacy_id_map` 建议与任务同库存放（`TideDlDatabase` 内），
   与条件 1 的建表一起定，不要先在内存里另起一张表。
3. 按阶段 0 接壳：tidedl-core 接入 Seal 壳，先跑通预览 → 入队 → 下载 → 入库最小闭环（真机）。
   接壳时可用本次的状态映射（适配器读回 V2 状态的唯一入口是 `applySealState`），
   但执行参数的唯一来源仍是 `DownloadUtil.downloadVideo`（Q-13 阶段 0 禁令不变）。
