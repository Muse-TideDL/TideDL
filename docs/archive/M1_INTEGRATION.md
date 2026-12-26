# TideDL M1 集成决策：任务模型收敛（R1）

- 日期：2026-12-07
- 状态：决策（供 M1 立项会确认；本文档本身不改任何代码）
- 解决的风险：`~/workspace/tidedl/M0_INVENTORY.md` §6 R1（三套任务模型并存，状态分裂）
- 依据：M0_INVENTORY.md（I-06/I-07/I-13、§4）、`~/workspace/tidedl/M0_REPORT.md`、
  `~/workspace/tidedl/M0_GALLERYDL.md`（方案 B：M1 不做 gallery-dl）、
  计划书 `~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`
  （P0 任务队列：并发数、暂停/继续/取消、断点续传、失败重试、通知栏进度；杀进程后任务可恢复）、
  `~/workspace/tidedl/tidedl-core/` 源码、`~/workspace/tidedl/upstream-seal/` 源码（只读）。
- 适用范围：只定任务模型的归属与切换顺序；不涉及重命名（R-01–R-28）、Cookie 加密（R2）、
  前台服务切换（R3，I-09）、命名模板（R5）。构建仍被沙箱拦截（见 M0_BUILD.md），
  各阶段的真机验收均以“有工具链的机器 / 真机”为准，本机不跑 Gradle。

## 0. 核心决策（一句话）

**渐进式 A 起步、替换式 B 收尾**：M1 前期只让 `YtDlpEngine.buildCommandArgs` 当参数生成器、
下载执行与状态仍全部走 Seal 现有 `DownloaderV2`；Room 与 `QueueScheduler` 跑稳后再接管
入队/调度、执行仍委托 `DownloaderV2`；到 M2 前再决定 legacy 自定义命令的去留并退役
MMKV 整表备份，Room 成为唯一去重/恢复源。**任何时刻只能有一套模型驱动下载、只能有一个
进度源、只能有一条入库路径。**

## 1. 问题重述：三套模型对照

| 维度 | Seal `DownloaderV2` + `Task`（现役） | legacy `Downloader`（自定义命令） | tidedl-core `DownloadTask` + `QueueScheduler`（新建） |
|---|---|---|---|
| 源码 | `upstream-seal/.../download/DownloaderV2.kt`、`download/Task.kt` | `upstream-seal/.../Downloader.kt` | `tidedl-core/.../queue/DownloadTask.kt`、`TaskStateMachine.kt`、`TaskStore.kt`、`QueueScheduler.kt` |
| id 规则 | 确定性：`"${url}_${type.id}_${preferences.hashCode()}"`，其中 `type.id` 为 `""`（URL）/`"$index"`（Playlist）/`"${template.id}_${template.name}"`（CustomCommand）；相同链接+偏好 → 同一 id（隐式去重） | `makeKey(url, templateName) = "${templateName}_$url"`，只用于自定义命令 | 随机唯一：`task_<millis>_<counter>_<6位随机>`（`DownloadTask.generateId()`）；同一链接入队两次 → 两个 id |
| 状态集合 | `DownloadState` 密封接口，实测 **7 个子类**：Idle、FetchingInfo、ReadyWithInfo、Running、Canceled、Error、Completed（注：M0_INVENTORY.md 写“8 态”，与 `Task.kt` 实测不符，以实测为准）；**无 Paused**；Running/FetchingInfo 持有协程 `Job` | `CustomCommandTask.State` 4 态：Running、Error、Completed、Canceled；另有全局 `Downloader.State`（Idle/FetchingInfo/DownloadingVideo/DownloadingPlaylist/Updating），那是 yt-dlp 更新/下载的全局状态，不是单任务状态 | `TaskStatus` 6 态：QUEUED、DOWNLOADING、PAUSED、FAILED、COMPLETED、CANCELLED；非法迁移返回 `Result.failure`，不静默跳转 |
| 持久化位置 | 内存 `SnapshotStateMap<Task, Task.State>`（Compose 驱动 UI）+ 每次变化写 MMKV 整表 JSON（键 `TASK_LIST`，`PreferenceUtil.encode/decodeTaskListBackup`）；**Room 里只有已完成历史 `DownloadedVideoInfo`，没有进行中任务表** | 内存 `mutableStateMapOf<String, CustomCommandTask>`；未见持久化（TaskListPage/TaskLogPage 直接读该表） | `TaskStore` 接口（Room DAO 风格：`upsert/getById/getByStatus/getByGroupId/getRecoverable/deleteById/deleteTerminal`）；生产实现为 Room（待建），现有 `InMemoryTaskStore` 仅供测试，进程退出即丢 |
| 进度来源 | `DownloadUtil.downloadVideo` 的 `progressCallback` → `Running.progress/progressText` → 同步推 `NotificationUtil.notifyProgress` | `onProcessStarted` 回调更新 `Running(progress)`（见 `Downloader.kt:202-211`） | `QueueScheduler.onProgress` 写回 `TaskStore`，仅当任务为 DOWNLOADING 时才接受；通知由前台服务按 `DownloadProgress` 拼 |
| 取消路径 | `DownloaderV2.cancel` → `YoutubeDL.destroyProcessById(taskId)` + 取消协程 `Job` → `Canceled(action, progress?)`；通知栏取消经 `NotificationActionReceiver` → legacy `Downloader.onProcessCanceled(taskId)` | `CustomCommandTask.onCancel()` → `YoutubeDL.destroyProcessById(toKey())` + `onProcessCanceled` | 调度器 `cancel()` 只改状态（`TaskStateMachine.cancel`）；`Engine.cancel(taskId)` 还是 TODO（`YtDlpEngine.cancel` 现返回 `false`），即**调度器今天取消不了任何真实进程** |
| 并发 | `MAX_CONCURRENCY = 3`，`doYourWork()` 按状态排序取 Idle/ReadyWithInfo 推进 | 未核实到独立并发控制（与 V2 共用 yt-dlp 进程池，待核实） | 默认 `maxConcurrent = 2`（`InMemoryQueueScheduler` 只记账，不自己起线程） |
| 重启恢复 | `enqueueFromBackup()`：FetchingInfo/Idle → `Canceled(FetchInfo)`，Running → `Canceled(Download)`，ReadyWithInfo → `Canceled(Download)`；**不自动续跑**，靠用户手动 restart；断点续传依赖 yt-dlp 自身 `.part` 文件 | 未核实到恢复逻辑 | `recoverAfterRestart`：DOWNLOADING → QUEUED，PAUSED/FAILED 保持，COMPLETED/CANCELLED 不动；不删 `.part` |

**一旦并存会坏在哪里（R1 的具体形态）：** 同一下载出现两个进度源
（V2 的 `Running.progress` 与调度器的 `onProgress` 各写各的，UI 与通知栏对不上）；
两次入库（`DownloadUtil.onFinishDownloading` 的 `insertInfo` 与调度器完成回调各写一次历史）；
取消只停一半（调度器 `cancel()` 改了 Room 状态，但真实 yt-dlp 进程还活着，因为
`Engine.cancel` 是 TODO；反过来 V2 取消了进程，Room 里的任务还显示 DOWNLOADING）。
三套 id 规则还互不识别：Seal 的确定性 id 与 tidedl-core 的随机 id 在语法上不重叠
（前者以 URL 开头，后者以 `task_` 开头，不会撞），但没有任何一方能由对方的 id
找到同一个任务——跨模型查任务必须靠映射表，不能靠 id 本身。

## 2. 阶段 0（M1 前期）：参数生成器模式

**决策：** `YtDlpEngine` 只作参数生成器，下载执行、状态、进度、取消、通知、持久化
**全部**仍走 Seal 现有 `DownloaderV2`。tidedl-core 不驱动下载、不写 Room（Room 表还没建）、
不订阅进度。单一进度源 = V2 `Running.progress`；单一取消路径 = V2 `cancel`。

- 准入条件：无新增条件。`buildCommandArgs` 已实现（`-f/-x/--write-subs/-I/-o/--cookies`
  占位，见 `YtDlpEngine.kt`）；`DownloaderV2` 现状可用。
- 具体做法：
  - `buildCommandArgs` 的产出只用于**对照校验与新 surface**（如图片提取器的参数拼装、
    与 `DownloadUtil.downloadVideo` 组装结果的 diff 日志），**不得**替换
    `DownloadUtil.downloadVideo` 内部的 `YoutubeDLRequest` 组装。原因是 Q-13 的缺口未补：
    `-S` 排序器、`--concurrent-fragments`、aria2c、`--download-archive`、
    `--sponsorblock-remove` 等在 `buildCommandArgs` 里没有对应项，直接替换会丢能力。
  - `DownloadDialogViewModel` 的入队路径不动，仍 `downloader.enqueue(Task(...))`；
    `QueueScheduler`、`TaskStore` 不注册进 Koin（或注册了也不被调用——建议不注册，
    避免有人误调）。
  - 并发数保持 Seal 的 3，不引入调度器的 2。
- 验收标准：现有下载闭环零回归（预览→入队→下载→完成通知→历史入库）；`buildCommandArgs`
  与 `DownloadUtil` 的参数 diff 有日志可查，且 diff 项与 Q-13 清单一致、无新增未知 diff。
- 回退：删掉对照调用即回退，无状态可回滚（本阶段没写任何新持久化）。
- 禁止事项：禁止 `QueueScheduler.takeNext` 被任何生产代码调用；禁止 `TaskStore.upsert`
  在生产路径出现；禁止把 `buildCommandArgs` 的输出直接交给 `YoutubeDL.execute`。

## 3. 阶段 1：调度接管入队，执行仍委托 V2

**决策：** `TaskStore` 接 Room（新建独立 `TideDlDatabase`，version 从 1 起，不并入
`AppDatabase` v5——见 M0_INVENTORY R4/Q-05 建议），`QueueScheduler` 接管**入队/调度/
暂停/继续/取消/重试的语义**，但执行层仍委托 `DownloaderV2`（适配器模式）：
调度器 `takeNext()` 取出任务 → 适配器把 `DownloadTask` 翻译成 Seal `Task` 交给
`DownloaderV2.enqueue` → V2 的进度回调经适配器转发回 `scheduler.onProgress` →
状态变更只写 Room。V2 的 `taskStateMap` 在此阶段降级为“执行期镜像”，UI 与任务页
只读 Room（经 `QueueListener`），不再读 `taskStateMap`。

- 准入条件（缺一不可，否则不得进入阶段 1）：
  1. `TideDlDatabase` + `TaskDao`（`TaskStore` 的 Room 实现）已建表并通过迁移/建库测试；
     `InMemoryTaskStore` 只留在测试里。
     **准备已闭合（2026-12-07，见 `S1_CLOSURE_1_3_4_PREP.md` §2）**：`RoomSchema.kt`
     建表设计规约定稿（version=1、download_tasks 29 列与 `DownloadTask` 一一对应、
     legacy_id_map、DAO SQL、迁移方案），`RoomSchemaTest` 119 项通过；**真实建库
     与迁移测试仍待构建恢复，本条未完全闭合。**
     **已落地（2026-12-09，见 `S1_LANDING_REPORT.md`）**：独立 `TideDlDatabase` v1
     （download_tasks 31 列——新增 `playlistIndex`，legacy_id_map），`RoomTaskStore` /
     `RoomTaskIdMap`，Koin 注册 + App 启动接线；Robolectric 真库测试
     `TideDlDatabaseTest` 18 项通过（内存库：31 列往返、去重索引语义、DAO 查询、
     映射表冲突/幂等）；云端构建 run 48331845662 成功。
  2. 状态映射表（§4）已实现为**返回 `Result` 的纯函数**，非法映射报错而非静默；
     映射的单测覆盖全部 6×7 组合（含终态不可再迁移）。
     **已闭合（2026-12-07，见 `S1_CLOSURE_2_5.md`）**：`SealStateMapping.kt`（`SealDownloadState`
     镜像 + `toTaskStatus` / `toSealState` / `applySealState`），`StateMappingTest` 111 项通过，
     6×7 矩阵 42 格全覆盖（成功 19、失败 23）；测试合计 658/658。
  3. `DownloadTask.id` ↔ Seal `Task.id` 的双向映射表已落地（§5），取消路径端到端打通：
     UI 按 `DownloadTask.id` 取消 → 适配器找到 Seal `Task` → `DownloaderV2.cancel` →
     `destroyProcessById` + Job 取消；且 `Engine.cancel` 的 TODO 已由适配器接管
     （调度器不再直接调 `YtDlpEngine.cancel`）。
     **准备已闭合（2026-12-07，见 `S1_CLOSURE_1_3_4_PREP.md` §1）**：`TaskIdMap.kt`
     纯 Kotlin 实现（双向 1:1、冲突拒绝、删除语义、与 `SealStateMapping` 衔接），
     `TaskIdMapTest` 71 项通过；**取消路径端到端仍待 Seal 侧接入 + 真机，本条未完全闭合。**
     **已落地（2026-12-09，见 `S1_LANDING_REPORT.md`）**：`RoomTaskIdMap`
     （legacy_id_map 表，普通 INSERT/ABORT，冲突拒绝覆盖，幂等成功）；取消路径
     端到端已接通（下载页/通知栏 → 适配器 → Room CANCELLED → V2 cancel，进度保留
     在 Room）；legacy 自定义命令取消已核实——两条执行路径互不相交，不存在“只停
     一半”（V2 自定义命令只在 V2 任务表里，legacy 只在 legacy 任务列表里，各自
     取消各自完整停掉；仅剩展示缺口：V2 执行的自定义命令不在 legacy 任务页显示）。
     真机进程销毁验证仍待补。
  4. `DownloaderV2Impl` 的 `enqueueFromBackup()` 有开关：调度器接管期间 V2 **启动时为空**，
     不再从 MMKV `TASK_LIST` 恢复（否则重启后 MMKV 与 Room 各恢复一份，同一任务出现两次）。
     MMKV 备份写入可暂时保留（V2 内部仍在写），只作为“Room 损坏时的最后人工恢复源”，
     任何代码不得在阶段 1 读取它。
     **准备已闭合（2026-12-07，见 `S1_CLOSURE_1_3_4_PREP.md` §3）**：`BackupRestoreGate.kt`
     纯 Kotlin 开关（接管/回滚守卫/降级纯函数/恢复来源唯一性），`BackupRestoreGateTest`
     54 项通过；**开关落到 Seal 侧 `DownloaderV2Impl` 的改动仍待构建恢复，本条未完全闭合。**
     **已落地（2026-12-09，见 `S1_LANDING_REPORT.md`）**：`DownloaderV2Impl`
     增加 `shouldRestoreFromBackup` 门控 + `TideDlBootstrap.awaitReady()` 排序
     （先等一次性 MMKV 迁移 + 接管完成，再决定是否从 MMKV 恢复）；接管后 V2
     启动为空，恢复只走 Room；`TideDlSchedulerAdapter.requestRollback()` /
     `requestTakeover()` 为回退开关（Room 有未完成任务时拒绝回滚）；MMKV 备份
     写入仍保留（最后人工恢复源），阶段 1 代码不读 MMKV。云端构建
     run 48331845662 成功。
  5. 并发数定为 **3**（与 Seal 现状一致）：把调度器的 `maxConcurrent` 配成 3，而不是
     默认的 2。2 与 3 之争是独立的产品决策，不得借模型迁移的名义偷偷改并发。
     **已闭合（2026-12-07，见 `S1_CLOSURE_2_5.md`）**：`InMemoryQueueScheduler` 默认
     `maxConcurrent` 由 2 改为 3，测试断言默认值 3；现有测试显式传 2，不受影响。
  6. Q-13 的参数缺口已闭合或已显式列为“仍走 `DownloadUtil` 的字段”：在 `buildCommandArgs`
     补齐缺失项之前，执行参数的唯一来源仍是 `DownloadUtil.downloadVideo`。
- 验收标准：
  - 单任务全流程（入队→下载→暂停→继续→取消→重试→完成）在 Room 视角状态始终合法，
    且 V2 镜像状态与 Room 状态在每次稳定点一致（允许执行中的瞬时差，不允许稳定后不一致）。
  - 杀进程后重启：`recoverAfterRestart` 报告与实际恢复一致（DOWNLOADING→QUEUED，
    PAUSED/FAILED 保持，`.part` 未删，续传可用）；MMKV 恢复路径已关闭，无重复任务。
  - 取消测试：取消后 yt-dlp 进程确实已销毁（不再产生进度回调），Room 状态为 CANCELLED。
  - 非法映射测试：如把 COMPLETED 任务再 `takeNext`，必须报错且不产生下载。
- 回退：关掉调度器接管开关，恢复阶段 0（V2 直连 + MMKV 备份）；Room 表保留但不再被读，
  已入 Room 的未完成任务需一次性导出回 MMKV 格式或明确告知用户“升级后未完成任务需重下”
  （二选一，写进发布说明，不得静默丢任务）。
- 禁止事项：禁止调度器直接调 `YoutubeDL.execute`（执行只能经 V2 委托）；
  禁止进度双写（Room 进度只由 `scheduler.onProgress` 写，V2 回调只转发、不直接写 Room）；
  禁止 `insertInfo` 与调度器完成回调同时写历史（完成时序见 I-12：由适配器在
  `onTaskFinished` 成功后调一次 `insertInfo`，`privateMode` 时两者都跳过）。

## 4. 状态映射表（6 态 ↔ 7 态）

方向：以 tidedl-core 6 态为**对外唯一口径**（UI、Room、通知文案都说 6 态），
Seal 7 态只在适配器内部出现。映射函数返回 `Result`，未列出的组合一律失败。

| tidedl-core `TaskStatus` | → Seal `DownloadState` | Seal `DownloadState` | → tidedl-core `TaskStatus` |
|---|---|---|---|
| QUEUED | Idle（无探查信息时）或 ReadyWithInfo（已探查、待执行；须带“已有信息”标记，见下） | Idle | QUEUED |
| DOWNLOADING | FetchingInfo（正在探查）或 Running（正在下载） | FetchingInfo / Running | DOWNLOADING |
| PAUSED | **无对应态**：映射为 `Canceled(action=Download, progress=已保留进度)` + Room 侧记 PAUSED（见下） | ReadyWithInfo | QUEUED（带“已有信息”标记） |
| FAILED | Error | Error | FAILED |
| COMPLETED | Completed | Completed | COMPLETED |
| CANCELLED | Canceled | Canceled | CANCELLED（仅当 Room 侧无 PAUSED 标记时；有 PAUSED 标记的 `Canceled` 读回为 PAUSED） |

- **PAUSED 是唯一的无对应态缺口**（Seal 没有暂停，只有取消+手动 restart）。
  阶段 1 的处理：暂停 = 取消执行（`destroyProcessById` + Job 取消，进度保留在 Room）
  + Room 状态记 PAUSED；继续 = `TaskStateMachine.resume`（PAUSED→QUEUED）后重新入队执行，
  续传靠 `.part`。适配器读回 V2 的 `Canceled` 时，必须先查 Room 的 PAUSED 标记，
  再决定读成 PAUSED 还是 CANCELLED；**不得把 V2 的 `Canceled` 无条件读成 CANCELLED**，
  否则暂停会被显示成取消。
- **ReadyWithInfo 的“已有信息”标记**：`ReadyWithInfo` 是“已探查、待执行”的中间态，
  6 态里没有位置，映射为 QUEUED 时须附带标记（建议用 `DownloadTask` 的
  `selectedFormatId`/探查结果缓存字段表达，或映射表里另记一列）。标记丢失的后果只是
  重跑一次 `fetchInfo`（多一次探查），不是错误，但不得因此把任务标成 FAILED。
- **非法映射（必须报错，不静默）：** 终态 COMPLETED/CANCELLED → 任何态；QUEUED → COMPLETED；
  DOWNLOADING → QUEUED（恢复路径除外，恢复只走 `recoverAfterRestart`，不走映射函数）；
  PAUSED → DOWNLOADING（必须先 resume 回 QUEUED）；Error/Canceled → Running。
  映射失败时调用方按失败处理：记日志、任务置 FAILED（带可读原因），不得重试映射本身。

## 5. id 统一规则

- **新任务唯一来源：`DownloadTask.generateId()`**（`task_<millis>_<counter>_<随机>`）。
  阶段 1 起，所有经调度器入队的任务（视频/音频/播放列表项/混合帖子子任务/图片子任务）
  都用它；UI、Room 主键、通知 id、日志都以它为准。
- **Seal 的确定性 id 不再作为新任务的 id**，只作为执行期键保留：适配器持有
  `DownloadTask.id` ↔ Seal `Task.id` 的映射（`destroyProcessById` 用的就是 Seal 侧 id，
  通知 id `id.hashCode()` 也随 Seal 侧 id）。映射表建议与任务同库存放
  （`TideDlDatabase` 内一张 `legacy_id_map(seal_id TEXT PRIMARY KEY, task_id TEXT)`，
  或 `DownloadTask` 上加可空的 `legacySealId` 字段——二选一，建表时定）。
- **旧任务迁移**：MMKV `TASK_LIST` 里未完成的旧任务在阶段 1 首次启动时一次性迁移：
  每个旧任务生成新 `task_...` id，旧 Seal id 写入映射表；迁移后旧任务在 Room 里
  以 QUEUED（有探查信息则带标记）或 CANCELED（按 `enqueueFromBackup` 的降级规则）
  落地。迁移失败的单条任务不得阻塞整表，其余任务继续，失败的记入启动日志并在任务页
  以“恢复失败，可手动重下”展示。两套 id 在语法上天然不重叠（Seal id 以 URL 开头，
  新 id 以 `task_` 开头），迁移不需要加前缀；**前缀方案不采用**，映射表即唯一事实来源。
- **去重键**：新任务的去重不再用 id（随机 id 本来就防不住重复入队），改用
  业务去重键（归一化 URL + 引擎 + 格式选择 + 目标目录）+ Room 归档表（`downloaded_ids`，
  见 `TaskStore.kt` 文件头 TODO 第 4 条，P1）；阶段 1 未建归档表之前，重复入队以
  “入队时查 Room 中同 URL 的非终态任务”作临时去重，查到即返回既有任务、不新建。

## 6. 自定义命令归属建议

- **建议：保留为高级模板入口，不下线；归属定为“Seal 侧专管”，不进 `QueueScheduler`/`TaskStore`。**
  理由：自定义命令是 Seal 的特色功能（I-13：tidedl-core 没有对应模块）；`CommandTemplate`
  仍在 Room（`AppDatabase`）里；用户在模板页与 `TaskListPage`/`TaskLogPage` 的使用路径
  完整。M1 没有产品决策要下线它。
- 具体归属：
  - 入队：`DownloadDialogViewModel.Action.RunCommand` 继续走 `DownloaderV2.enqueue(Task(TypeInfo.CustomCommand))`，
    绕过调度器；`Task.TypeInfo.CustomCommand` 的任务**不得**进入 `TaskStore`，
    调度器的 `enqueue` 遇到自定义命令类型应拒绝（返回失败），而不是收进来再丢。
  - 执行：走 `DownloaderV2.execute()`（`DownloadUtil.executeCustomCommandTask`），
    取消走 `destroyProcessById`；状态展示仍读 V2 的 `taskStateMap`（任务页的命令任务区），
    不与 Room 任务列表混排。
  - legacy `Downloader.mutableTaskList` 与 V2 的 `execute()` 之间的自定义命令状态同步关系
    **未核实**（V2 的 `execute()` 只写自己的 `taskStateMap`；`TaskListPage` 读 legacy 表；
    `NotificationActionReceiver` 调 legacy `Downloader.onProcessCanceled`）——
    阶段 1 开始前须逐行核实这一处，否则命令任务的取消可能只停一半；核实结论写入 M1 实施记录，
    不得假设“反正能用”。
- **下线门槛（任一满足前不得删）：** 产品明确决定下线该功能并写进发布说明；
  或 `Engine` 补上 `executeCustomCommand` 且命令任务全量走 Room/调度器跑过一轮回归。
  在此之前，legacy `Downloader` 对象不得删除，`TaskListPage`/`TaskLogPage` 不得下线。

## 7. 全局禁止事项（贯穿三个阶段）

1. 禁止同时驱动两套模型下载同一任务（执行权在每个阶段只能属于一方：阶段 0 属 V2，
   阶段 1 属“调度器语义 + V2 执行”，阶段 2 属调度器+引擎）。
2. 禁止双写进度（每阶段只允许一个进度写入方，见各阶段定义；通知栏进度不是状态，
   Room 才是唯一 durable 进度记录）。
3. 禁止两个入库路径（完成时只调一次历史写入；`privateMode` 时两者都跳过，与现状一致）。
4. 禁止把终态任务复活（COMPLETED/CANCELLED 只能由用户重新入队产生新任务，不得原地改状态）。
5. 禁止静默映射（状态/id/参数三类映射失败都必须报错+记日志，不得猜一个最接近的值填上）。
6. 禁止在阶段 0/1 删旧模型、删 MMKV `TASK_LIST` 写入、删 legacy `Downloader`。

## 8. 何时才能删旧模型（阶段 2 准入）

阶段 2（M2 前）是替换式收敛，全部满足后方可动手删：

1. 全部任务流量已走 Room + 调度器至少一个发布周期，杀进程恢复、暂停/继续/取消/重试、
   并发 3 的回归在真机通过；且阶段 1 的回退开关已连续两个版本无人触发。
2. MMKV `TASK_LIST` 备份退役：先停写、观察一个版本无恢复请求，再删读路径；
   删前确认旧版备份文件（`Backup`/`importBackup`，I-18）仍能导入新版或已写明不兼容。
3. 自定义命令归属已按 §6 落定（保留专管，或已满足下线门槛并执行下线）。
4. 历史入库单写已验证（`DownloadedVideoInfo` 只由完成回调写一次；`DownloadTask` 的
   COMPLETED 状态与历史行一一对应，无孤儿任务、无重复历史）。
5. 代码层面无任何生产引用指向 `DownloaderV2`（适配器 shim 已删）与
   `PreferenceUtil.encode/decodeTaskListBackup`（除迁移工具外）。
6. 删的动作本身可回滚：删旧模型走一次独立提交/独立版本，不得与功能改动混在同一版本发布。

## 9. 未决问题清单（源自 M0_INVENTORY.md §7，只列与任务模型相关的）

| # | 问题 | 本次结论 |
|---|---|---|
| Q-04 | 任务模型走渐进式 (A) 还是替换式 (B) | **本次已定：分阶段 A→B**（阶段 0 为 A，阶段 1 为过渡，阶段 2 收敛为 B），见 §0–§3、§8 |
| Q-05 | Room 并入 `AppDatabase`（v6）还是新建 `TideDlDatabase` | **本次建议定：新建独立库**（沿用 M0_INVENTORY R4 建议，隔离迁移风险）；待 M1 立项会确认后即为定论 |
| Q-11 | `DownloadPreferences` 约 50 字段 → `DownloadOptions` 的映射范围 | **本次已定范围原则：先映射 P0 字段**（画质/音频/字幕/播放列表/输出模板/Cookie），其余仍走 `DownloadUtil`；完整字段清单待阶段 1 实施时逐项核对 |
| Q-13 | `buildCommandArgs` 未覆盖的参数（`-S`、`--concurrent-fragments`、aria2c、`--download-archive`、sponsorblock 等） | **已闭合（2026-12-07，见 `Q13_CLOSURE.md`）**：`-S`、并发分片、aria2c、归档、SponsorBlock、限速、代理、`-4`、文件名限制、自动字幕/转码、音频格式、视频恒加项均已映射，测试 547/547；`-P` 目录、播放列表 items、视频片段、章节切分、改标题、音频 parse-metadata、裁剪封面 config、归档预查、私有目录等显式列为仍走 `DownloadUtil` 的字段（需 VideoInfo/文件路径/执行期上下文）。阶段 1 准入条件 6 已满足；阶段 0 禁令不变，执行参数唯一来源仍是 `DownloadUtil.downloadVideo`。**更新（2026-12-07，见 `S1_CLOSURE_2_5.md`）：条件 2（状态映射纯函数，111 项测试）与条件 5（并发数 3）也已闭合；准入现为 3/6，剩余条件 1（Room 建表）、3（id 映射表）、4（`enqueueFromBackup` 开关）。更新（2026-12-07，见 `S1_CLOSURE_1_3_4_PREP.md`）：条件 1、3、4 的纯 Kotlin 准备均已闭合（RoomSchema 119 项、TaskIdMap 71 项、BackupRestoreGate 54 项测试，合计 902/902），但三条均未完全闭合——真实建库、Seal 侧接入、取消路径端到端仍待构建恢复；准入仍为 3/6，不要误读为 6/6。**更新（2026-12-09，见 `S1_LANDING_REPORT.md`）：条件 1、3、4 已落地（Room 真库 + id 映射表 + 接管开关 + 取消端到端 + 一次性迁移），tidedl-core 测试 1016/1016，Robolectric 单测 28 项通过，云端构建 run 48331845662 成功（artifact debug-apk 417,819,803 字节）；**准入现为 6/6**。保留 caveat：真机建库、真实 yt-dlp 进程销毁、杀进程恢复仍需真机验证；设置页的回退开关 UI 尚未接（机制已就绪）；`insertInfo` 仍由 `DownloadUtil.onFinishDownloading` 写，适配器不重复调用（与 §3 回退段旧文案不同，以 STAGE0_REPORT 为准）。** |
| Q-08 | 旧版 Seal 用户数据迁移（换包后 MMKV/Room/Cookie/下载目录不自动迁移） | **仍待定，与本决策部分相关**：§5 只定了“应用内 MMKV `TASK_LIST` → Room”的迁移；跨应用（旧 Seal → 新 TideDL）的数据迁移方案未定，需另议（大概率只能手动重设） |
| Q-12 | `M0_BUILD.md` 缺失 → 构建验证未做 | **仍待定，M1 前置阻塞**：本机沙箱拦截 JVM TCP，`assembleDebug` 未跑通（见 M0_BUILD.md）；各阶段的真机验收都依赖先解决构建环境 |
| Q-10 | 旧版首页 `DownloadPage.kt` 是否还在被引用 | **仍待定，与任务模型无直接关系**：接壳前 grep 确认，死代码则删；不影响本决策 |

与任务模型无关的未决问题（Q-01 新 applicationId、Q-02 显示名、Q-03 品牌色/图标、
Q-06 赞助页去留、Q-07 翻译流程、Q-09 F-Droid flavor）**本次不定**，仍按
M0_INVENTORY.md §7 的原状态待定，不在本文件里复述结论。

## 10. 引用与核实说明

- 凡写“实测”的结论均来自本次读到的文件：`Task.kt`（7 个 `DownloadState` 子类、
  id 生成式）、`DownloaderV2.kt`（`MAX_CONCURRENCY = 3`、备份与恢复降级规则、
  `destroyProcessById` + Job 取消、`execute()` 自定义命令路径）、`Downloader.kt`
  （`CustomCommandTask` 4 态、`makeKey`、`mutableTaskList`）、`DownloadTask.kt`
  （`generateId`、`TaskStatus` 6 态）、`TaskStateMachine.kt`（迁移表）、`TaskStore.kt`
  （Room 集成 4 步 TODO、恢复规则）、`QueueScheduler.kt`（默认并发 2、
  `recoverAfterRestart`、内存实现说明）、`YtDlpEngine.kt`（`buildCommandArgs` 已实现，
  `probe/download/cancel` 为 TODO，`cancel` 现返回 `false`）。
- 写“未核实”的地方：legacy `Downloader` 的并发控制、`mutableTaskList` 与 V2
  `execute()` 的状态同步、legacy 自定义命令任务的重启恢复逻辑——均未在本任务中逐行追踪，
  不编造结论，见 §1、§6 标注。
- 本文档未改任何源码、未跑 Gradle；上游 `upstream-seal/` 只读，未修改。
