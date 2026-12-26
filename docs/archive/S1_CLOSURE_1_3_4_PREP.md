# TideDL 阶段 1 准入条件 1、3、4 准备工作记录（纯 Kotlin，不依赖构建）

- 日期：2026-12-07
- 背景：`M1_INTEGRATION.md` §3 准入条件 1（Room 建表）、3（id 双向映射表）、
  4（`enqueueFromBackup` 开关）；条件 2、5、6 已闭合（见 `S1_CLOSURE_2_5.md`、
  `Q13_CLOSURE.md`），准入现为 3/6。用户 2026-12-07 20:53 选择继续做剩余三条
  里不依赖构建的准备；用户 2026-12-07 03:01 已叫停 Gradle/回环重试，本次工作
  全程只用 kotlinc 2.0.20 + JDK 21 跑纯 Kotlin 测试，未碰 Gradle、未碰 `other_tcp`、
  未改只读上游 `upstream-seal/`。
- 状态：**三条的纯 Kotlin 准备均已完成并测试通过；但三条准入条件均未因此
  完全闭合——准入仍为 3/6。** 原因见 §5：每条的“落地一半”（Room 真实建库、
  Seal 侧接入、取消路径端到端、真机）都必须等构建环境恢复后做，本文件
  只证明“设计与纯 Kotlin 逻辑已验证”，不证明“已落地”。不要把本文件
  读成“准入 6/6”。

## 1. 条件 3：id 双向映射表——纯 Kotlin 实现已完成（落地待接壳）

新增 `tidedl-core/src/main/kotlin/com/tidedl/core/queue/TaskIdMap.kt`：

- 接口 `TaskIdMap` + 内存实现 `InMemoryTaskIdMap`（`@Synchronized`）：
  `register(taskId, sealId): Result<Unit>`、双向查找 `lookupTaskId` /
  `lookupSealId`、`removeByTaskId` / `removeBySealId`、`contains`、`size`、`allPairs()`。
- 语义（文件头已写明，测试全覆盖）：双向 1:1；冲突返回 `Result.failure`
  且不覆盖已有绑定（taskId 已绑不同 sealId、或 sealId 已绑不同 taskId）；
  同一对重复注册幂等成功；taskId 须以 `task_` 开头且长于前缀，sealId 非空
  且不得以 `task_` 开头，否则 failure；删一边即删整对；终态映射由调用方
  在任务删除/清理时显式 remove，本表不自动删（映射表不是任务生命周期的
  owner，自动删会让晚到的完成回调查不到 taskId）。
- id 生成规则（已核实上游，不冲突）：TideDL 侧 `DownloadTask.generateId()` =
  `task_<millis>_<counter>_<6 位随机>`；Seal 侧 `makeId` =
  `"${url}_${type.id}_${preferences.hashCode()}"`（`Task.kt` 实测，type.id 为
  `""` / `"$index"` / `"${template.id}_${template.name}"`）。两套 id 语法上
  天然不重叠（前者以 `task_` 开头，后者以 URL 开头），映射表是唯一的事实来源，
  不得靠前缀猜测对应关系。
- 与 `SealStateMapping` 的衔接：`resolveTaskIdFor(sealState)` 只从
  `FetchingInfo` / `Running` 的 `sealTaskId` 查表，其余态返回 null；文件尾
  以纯注释给出“查表 → `StateMapping.applySealState`”与取消路径
  （`lookupSealId` → `DownloaderV2.cancel`）的用法示例，未引入调度器依赖。
- Room 落地形态已与条件 1 对齐：`legacy_id_map(seal_id TEXT PRIMARY KEY,
  task_id TEXT UNIQUE)`，冲突时 Room 实现应捕获约束异常转 `Result.failure`，
  不得用 `REPLACE`（会静默覆盖）。该 DDL 与 `RoomSchema.kt` 的表定义一致。

测试 `TaskIdMapTest` 71 项，全部通过。覆盖：双向查找、幂等、两种冲突及
原绑定不变、6 类非法 id、删除语义、contains/size/allPairs、删后重注册/
换绑、10 种 Seal 回调态解析、与 `applySealState` 的衔接、MMKV 迁移场景
（4 条逐条 register，冲突 1 条失败、其余 3 条成功，失败条原绑定不变）。

已记录的边界情况（来自实现专员，写入本文件备查）：
1. Seal id 若以 `task_` 开头（URL 本身以 `task_` 开头的本地路径型字符串），
   会被校验拒绝——适配器须当注册失败处理（记日志、该任务不走 V2 委托），
   不得绕过校验强行写入。
2. `preferences.hashCode()` 可能碰撞：两个不同偏好集算出同一 hashCode 会
   共享同一 sealId，第二条 register 冲突失败；同一链接+偏好再次入队得到
   同一 sealId，若旧映射未清、新 taskId 直接 register 必冲突——适配器应
   先 `lookupTaskId` 复用既有 taskId（Seal 的隐式去重），或先删旧映射，
   不得盲目注册新 taskId。
3. 终态回调（Canceled/Error/Completed）不带 `sealTaskId`，`resolveTaskIdFor`
   必然返回 null；适配器须用执行开始时记下的上下文归属终态回调。
4. 自定义命令任务不在表里（M1 §6：绕过调度器），回调解析返回 null 是预期
   行为，不得把 null 一律当错误。
5. 孤儿映射风险：删任务与删映射是调用方同一段清理逻辑里的两步；只调
   `TaskStore.deleteById` 忘了 `removeByTaskId` 会让映射比任务活得久——
   阶段 1 实施时把“删任务必删映射”写进适配器清理路径的检查清单。

**条件 3 仍未完全闭合**：取消路径端到端打通（UI 按 DownloadTask.id 取消 →
`DownloaderV2.cancel` → `destroyProcessById` + Job 取消）与 `Engine.cancel`
的 TODO 由适配器接管，都要 Seal 侧接入 + 真机验证，留待构建恢复后做。

## 2. 条件 1：Room 建表——纯 Kotlin 设计规约定稿（未落地 Room）

新增 `tidedl-core/src/main/kotlin/com/tidedl/core/queue/RoomSchema.kt`
（纯 Kotlin 标准库，零 Room/Android 依赖；本文件是“建表设计规约”，不是
Room 代码；所有 Room 注解的落地点都以注释标明，到时逐行搬过去）：

- 库：`TideDlDatabaseSpec`，version=1，entities=[download_tasks,
  legacy_id_map]；`downloaded_ids` 明确列为 P1 预留、不在 v1 建表；Cookie
  另库（`cookie_profiles` 不并入本库，`download_tasks` 只存
  `cookieProfileId`）。附带发现：`CookieStore.kt` 文件头 TODO 第 3 条曾写
  “Cookie 与任务表同库”，与“Cookie 另库”冲突，已在规约文件头标注，
  CookieStore 的 TODO 须在落地时同步改写（本次未改该文件）。
- `download_tasks`：29 列，与 `DownloadTask` 的 29 个字段一一对应
  （字段名即列名）；`id TEXT PRIMARY KEY`；枚举存 TEXT 存枚举名；
  `mediaItemIds` 走 JSON 字符串 TypeConverter（附纯 Kotlin 实现，并写清
  不用逗号拼接的原因：id 可能含逗号）；`groupId` / `parentTaskId` /
  `cookieProfileId` / `status` / `createdAtMillis` 建索引；去重唯一索引
  `(normalizedUrl, engine, selectedFormatId)`，并写清 SQLite NULL 语义缺口
  （NULL 格式选择的两行不冲突，须靠入队时应用层去重兜底）。
- 缺口如实标注：§5 去重键还含“目标目录”，但 `DownloadTask` 今天没有该
  字段——`outputDir` 列只放在 `reservedColumns`（TEXT 可空），标注“Room
  落地时随 DownloadTask 一并补字段”，v1 不建表、不假装字段已存在；
  `outputPath` 与目标目录不是一回事，已在注释中区分。
- `legacy_id_map`：`seal_id TEXT PRIMARY KEY`、`task_id TEXT UNIQUE NOT NULL`
  + 唯一索引；与条件 3 的 `TaskIdMap` 接口对应（Room 实现替换内存实现）。
- DAO 规约：`TideDlDaoSpec` + `TideDlDaoSql`，`TaskStore` 每个方法一条 SQL
  （upsert → `INSERT OR REPLACE`、getRecoverable 含 DOWNLOADING/QUEUED/
  PAUSED/FAILED 四态、deleteTerminal 只删 COMPLETED/CANCELLED、getByGroupId
  保留 `OR id = :groupId` 语义），legacy_id_map 增删查 5 条 SQL，标注
  “@Dao 落地时逐方法加注解”。
- 迁移方案：v1 全新库无迁移；v2+ 新增可空列走 AutoMigration，改主键/删列
  须手写 Migration；v1 建库测试清单 6 条，升级测试明确写“留待构建恢复后
  跑——本机未验证”。

测试 `RoomSchemaTest` 119 项，全部通过。覆盖：version、表名、29 字段逐项
核对+类型、主键、去重唯一索引、legacy 两列约束、DAO SQL 关键 WHERE 条件、
TypeConverter 往返（含逗号/空串/引号/反斜杠元素及非法输入不抛异常）。

最大未决点：去重键不完整——v1 去重唯一索引缺“目标目录”一维
（`DownloadTask` 无此字段），且 `selectedFormatId` 为 NULL 时 SQLite 唯一
索引不生效；在 `outputDir` 字段补齐并把索引扩展为四列之前，重复入队只能
靠入队时“查 Room 中同 URL 的非终态任务”的应用层去重兜底，索引本身防不
住这两类重复。

**条件 1 仍未完全闭合**：`TideDlDatabase` + `TaskDao` 的真实建表与迁移/
建库测试需要 Room + Android 构建环境，本机 kotlinc 无法验证，留待构建
恢复后做。`InMemoryTaskStore` 仍只留在测试里。

## 3. 条件 4：`enqueueFromBackup` 开关——纯 Kotlin 设计已完成（Seal 侧改动待做）

新增 `tidedl-core/src/main/kotlin/com/tidedl/core/queue/BackupRestoreGate.kt`
（263 行，纯 Kotlin 标准库，零依赖）：

- 开关模型：`enum RestoreMode { LEGACY_RESTORE, SCHEDULER_OWNS_RESTORE }`；
  `BackupRestoreGate` 含 `mode`（`private set`）、
  `takeoverByScheduler(): Result<Unit>`（阶段 0→1，重复接管幂等；先持久化
  再翻内存模式，持久化失败则失败且模式不变，防止重启后双源恢复）、
  `rollbackToStage0(nonTerminalRoomTasks: Int): Result<Unit>`（回滚守卫：
  Room 里还有未完成任务时返回 failure，调用方须先执行导出回 MMKV 或用户
  确认丢弃——二选一，不得静默丢任务；无未完成任务时才允许回滚）、
  `shouldRestoreFromBackup(): Boolean`（仅 `LEGACY_RESTORE` 为 true）。
- 降级纯函数：`BackupRestoreDowngrade.downgrade(state)` 逐条镜像上游
  `DownloaderV2.enqueueFromBackup()`（`FetchingInfo` / `Idle` →
  `Canceled(FetchInfo)`；`Running` → `Canceled(Download, progress 保留)`；
  `ReadyWithInfo` → `Canceled(Download, progress=null)`；`Canceled` /
  `Error` / `Completed` 原样返回，`Completed` 注明上游已先过滤、此处只是
  防御性原样返回）。文件头写清：本函数只在 `LEGACY_RESTORE` 模式下由 Seal
  侧调用，阶段 1 不调用它（V2 启动为空），调用前先问
  `shouldRestoreFromBackup()`。
- 恢复来源唯一性：注释 + 顶层守卫 `checkRestoreSource(legacyRestoreEnabled,
  schedulerRestoreEnabled)`（双开即 failure；零源允许，全新安装不是错误）
  + gate 成员 `checkRestoreSource()`（把当前 mode 拆成两开关再过守卫，供
  Seal 侧启动路径显式断言）。
- 持久化落地点：接口 `RestoreModeStore`（`load(): RestoreMode?` /
  `save(mode)`），内存实现 `InMemoryRestoreModeStore` 供测试；生产实现落在
  Seal 侧 DataStore/偏好设置（建议键 `tidedl_restore_mode`，值
  `legacy_restore` / `scheduler_owns_restore`），生产建 gate 须用
  `BackupRestoreGate.load(store)` 读回已持久化模式。文件头同时写清：接管
  本身不做 MMKV→Room 数据迁移（§5 一次性迁移是独立步骤），且接管前须先
  确认其余准入条件（本 gate 不检查 Room 是否就绪）。

测试 `BackupRestoreGateTest` 54 项，全部通过。覆盖：默认 `LEGACY_RESTORE`、
经 store 跨“重启”读回模式、接管后 `shouldRestoreFromBackup` 为 false 且
持久化到 store、重复接管幂等、回滚守卫（3 个、1 个未完成任务时 failure 且
模式不变、失败原因提到 MMKV 与“导出/丢弃”二选一、负数入参 failure、0 个时
成功且恢复 MMKV 恢复、重复回滚幂等）、降级函数 7 态全覆盖共 11 个断言
（含 `Running(progress=0.42)` 进度保留、`Running` 默认 `-1f` 哨兵值也保留、
`ReadyWithInfo` 的 progress 为 null、`Canceled` / `Error` 两种 action 变体、
`Completed` 有路径/无路径）、双源恢复非法。

回滚守卫最容易被误用的点：守卫只认调用方传进来的数字，数错就防不住。
`rollbackToStage0` 无法核对 Room，完全信任 `nonTerminalRoomTasks` 这个
入参——调用方口径数错（例如只数了 `DOWNLOADING`，漏了 `QUEUED` / `PAUSED` /
`FAILED`），或在 Room 还没加载完就数出 0，守卫会放行回滚，未完成任务随即
被静默丢弃。调用方必须做到两点：用与 Room 查询一致的“非终态”
（非 `COMPLETED` / `CANCELLED`）口径计数，且必须在 Room 就绪后再数；
这个口径已写进 `rollbackToStage0` 的 KDoc。

**条件 4 仍未完全闭合**：开关本身要落在 Seal 侧 `DownloaderV2Impl` 里
（`enqueueFromBackup()` 的调用点按 gate 模式分支），是 Seal 源码改动，
需要构建 + 真机验证，留待构建恢复后做。

## 4. 验证（协调员独立复跑）

命令：`PATH=~/workspace/tools/jdk-21.0.13.1+2/bin:~/workspace/tools/kotlinc/bin:$PATH`
`cd ~/workspace/tidedl/tidedl-core && ./run_tests.sh`（kotlinc 2.0.20 + JDK 21，
两遍结果一致）

| 套件 | 通过/总数 |
|---|---|
| LinkRouterTest | 214/214 |
| NamingTemplateTest | 21/21 |
| TaskStateMachineTest | 37/37 |
| StateMappingTest | 111/111 |
| TaskIdMapTest | 71/71（新增） |
| RoomSchemaTest | 119/119（新增） |
| BackupRestoreGateTest | 54/54（新增） |
| EngineArgsTest | 59/59 |
| KernelUpdaterTest | 18/18 |
| CookieStoreTest | 71/71 |
| NativeImageExtractorTest | 91/91 |
| PreviewModelTest | 36/36 |
| **合计** | **902/902，0 失败**（条件 2、5 闭合时为 658/658；新增 244） |

注：三路并行期间，两位专员曾报告“全量编译失败于 `RoomSchema.kt:231`
未转义插值”；协调员复核时该文件已无 `${` 插值（条件 1 专员在交付前已
自行修复），全量两遍编译均通过，上述 902/902 即为全量结果，不是排除
后的结果。

## 5. 准入状态：仍为 3/6，不要误读

| 条件 | 状态 |
|---|---|
| 1 Room 建表 | 🟡 准备已闭合（设计规约 + 119 项测试），真实建库与迁移测试待构建恢复 |
| 2 状态映射纯函数 | ✅ 已闭合（`S1_CLOSURE_2_5.md`） |
| 3 id 双向映射表 | 🟡 准备已闭合（纯 Kotlin 实现 + 71 项测试），取消路径端到端待 Seal 侧接入 + 真机 |
| 4 `enqueueFromBackup` 开关 | 🟡 准备已闭合（纯 Kotlin 开关 + 54 项测试），Seal 侧改动待构建恢复 |
| 5 并发数 3 | ✅ 已闭合（`S1_CLOSURE_2_5.md`） |
| 6 Q-13 参数缺口 | ✅ 已闭合（`Q13_CLOSURE.md`） |

仍未做（与本次无关，照旧）：Gradle assembleDebug、真机验证、UI 接壳、
OkHttp 真实下载、Room 落地、Keystore 真实实现。阶段 1 的接管动作
（调度器接管入队、执行委托 V2）须等条件 1、3、4 的落地一半完成后才能
开始；阶段 0（参数生成器模式）不受影响。

## 6. 改动的文件

- 新增 `tidedl-core/src/main/kotlin/com/tidedl/core/queue/TaskIdMap.kt`、
  `RoomSchema.kt`、`BackupRestoreGate.kt`。
- 新增 `tidedl-core/src/test/kotlin/com/tidedl/core/queue/TaskIdMapTest.kt`、
  `RoomSchemaTest.kt`、`BackupRestoreGateTest.kt`。
- `tidedl-core/src/test/kotlin/com/tidedl/core/TestMain.kt`：注册 3 个新套件
  （协调员统一改动）。
- 本文件；`M1_INTEGRATION.md` §3 条件 1、3、4 与 §9 状态行已更新为
  “准备已闭合”。
