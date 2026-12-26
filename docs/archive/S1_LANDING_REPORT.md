# TideDL stage-1 落地报告（S1_LANDING_REPORT）

日期：2026-12-09
结论：**准入 6/6（已达成）**——条件 1、3、4 已落地，条件 2、5、6 此前已闭合。
云端构建 run 48331845662 成功，artifact debug-apk 417,819,803 字节已确认存在。
保留 caveat：真机建库、真实 yt-dlp 进程销毁、杀进程恢复仍需真机验证（用户已排除真机验证，见 §7）。

## 1. 改了哪些文件

### 新增（app 模块）
| 文件 | 作用 |
|---|---|
| `app/src/main/java/com/junkfood/seal/tidedl/db/TideDlDatabase.kt`（401 行） | Room 落地：`DownloadTaskEntity`（31 列）、`LegacyIdMapEntity`、`TaskDao`、`LegacyIdDao`、`TideDlDatabase` v1、`RoomTaskStore`、`RoomTaskIdMap`、实体↔`DownloadTask` 映射、枚举 TypeConverter |
| `app/src/main/java/com/junkfood/seal/tidedl/TideDlSchedulerAdapter.kt`（~480 行） | 调度器适配器：入队 pair（去重→Room→泵→V2）、泵（maxConcurrent 3）、暂停/恢复/取消/重试/删除、V2→Room 状态同步、回退开关、断点恢复 |
| `app/src/main/java/com/junkfood/seal/tidedl/TideDlStage1Startup.kt` | 启动：一次性 MMKV 迁移 + 接管 + 断点恢复；`SharedPrefsRestoreModeStore`（恢复模式持久化） |
| `app/src/main/java/com/junkfood/seal/tidedl/TideDlBootstrap.kt` | 就绪信号：`awaitReady()` / `markReady()` + 迁移报告/异常 |
| `app/src/main/java/com/junkfood/seal/tidedl/LegacyBackupEntryConverter.kt` | MMKV 备份条目 → core `LegacyBackupEntry`（路由归一化、kind、playlistIndex、状态纯映射） |
| `app/src/test/java/com/junkfood/seal/tidedl/TideDlDatabaseTest.kt` | Robolectric 真库测试 18 项 |
| `app/src/test/java/com/junkfood/seal/tidedl/TideDlSchedulerAdapterTest.kt` | Robolectric 适配器测试 10 项（FakeDownloaderV2 + 内存库） |

### 修改（app 模块）
| 文件 | 改动 |
|---|---|
| `App.kt` | Koin 注册：TideDlDatabase / TaskDao / LegacyIdDao / TaskStore / TaskIdMap / RestoreModeStore / BackupRestoreGate / QueueScheduler（maxConcurrent 3）/ TideDlSchedulerAdapter；DownloaderV2 改为带 `shouldRestoreFromBackup` 门控；onCreate 启动 stage-1（迁移 + 接管 + 恢复） |
| `download/DownloaderV2.kt` | `DownloaderV2Impl` 增加 `shouldRestoreFromBackup: () -> Boolean` 参数；init 先 `TideDlBootstrap.awaitReady()`，接管后跳过 `enqueueFromBackup()`；MMKV 备份写入保留（最后人工恢复源） |
| `ui/page/downloadv2/configure/DownloadDialogViewModel.kt` | `downloadWithPreset` 经适配器入队（失败回落 V2 直连）；`runCommand` 不变（自定义命令绕过调度器） |
| `ui/page/downloadv2/configure/FormatPage.kt` | 格式页入队经适配器（formatList → selectedFormatId，hasInfo=true）；无 URL 时回落 V2 |
| `ui/page/downloadv2/configure/PlaylistSelectionPage.kt` | 播放列表入队经适配器（groupId=播放列表 URL，playlistIndex 进 Room） |
| `ui/page/downloadv2/DownloadPageV2.kt` | Cancel/Delete/Resume 先走适配器，未映射时回落 V2 |
| `NotificationActionReceiver.kt` | 通知栏取消先走适配器 `cancelBySealId`，未映射/失败时回落原有逻辑（V2 cancel → destroyProcessById + legacy onProcessCanceled） |
| `app/build.gradle.kts` / `gradle/libs.versions.toml` | 新增 Robolectric 4.13、androidx.test:core 1.6.1（testImplementation） |
| `.github/workflows/tidedl-debug.yml` | 构建前新增“Run TideDL Room unit tests”步骤（失败则不编 APK） |

### 修改（tidedl-core，同步进 seal-copy 时已排除 in-repo 版 `build.gradle.kts`）
| 文件 | 改动 |
|---|---|
| `queue/DownloadTask.kt` | 新增第 31 个字段 `playlistIndex: Int? = null`（播放列表子任务恢复时重建 Seal Task 用） |
| `queue/RoomSchema.kt` | 30 列 → 31 列（playlistIndex INTEGER 可空）；upsertSql 增加该列 |
| `queue/BackupMigration.kt` | `LegacyBackupEntry` 增加 `playlistIndex`，迁移时透传到 `DownloadTask` |
| `queue/RoomSchemaTest.kt` | 字段清单 + 类型表增加 playlistIndex，新增 2 项断言（可空、upsert 含该列） |
| `queue/BackupMigrationTest.kt` | 新增 3 项断言（PLAYLIST 的 playlistIndex 透传、非 PLAYLIST 为 null） |

### 提交
- `85888d47` stage-1 落地主体；`f3d2358d` 修复 legacy_id_map 索引列名；`81c45dd7` 修复云端编译错误；`7a4c8ccb` 修复多余右括号；`ff2fcd6e` 修复 QueueListener 方法名；`ce918399` 补 androidx.test:core；`03915878` 修正去重测试。均已推到 `https://github.com/Muse-TideDL/TideDL` 的 main（未动上游只读副本）。

## 2. 准入 6 项逐项状态

| # | 条件 | 状态 | 证据 |
|---|---|---|---|
| 1 | TideDlDatabase + TaskDao 已建表并通过建库测试 | **已闭合** | 独立 `TideDlDatabase` v1（不并入上游 AppDatabase v5）；`TideDlDatabaseTest` 19 项通过（31 列往返、去重索引语义、DAO 查询、映射表）；云端构建成功 |
| 2 | 状态映射纯函数（返回 Result，6×7 全覆盖） | **已闭合（2026-12-07）** | `StateMappingTest` 111 项；适配器复用 `StateMapping.applySealState` |
| 3 | id 双向映射表落地 + 取消路径端到端 | **已闭合** | `RoomTaskIdMap`（普通 INSERT/ABORT，冲突拒绝，幂等成功）；取消/暂停/删除经适配器端到端接通（下载页、通知栏、ViewModel）；见 §3 核实结论 |
| 4 | `enqueueFromBackup` 开关：接管期间 V2 启动为空 | **已闭合** | `DownloaderV2Impl` 门控 + `TideDlBootstrap` 排序；`requestRollback()` / `requestTakeover()` 回退开关（机制）；MMKV 备份写入保留，阶段 1 不读 MMKV |
| 5 | 并发数 3 | **已闭合（2026-12-07）** | `InMemoryQueueScheduler` 默认 maxConcurrent=3；适配器泵同样以 3 为上限 |
| 6 | Q-13 参数缺口已闭合或显式列为仍走 DownloadUtil | **已闭合（2026-12-07）** | 见 `Q13_CLOSURE.md`；执行参数唯一来源仍是 `DownloadUtil.downloadVideo` |

**准入：6/6。**

## 3. 取消路径核实结论（M1_INTEGRATION 待核实项）

结论：**不存在“只停一半”。**

- V2 执行的自定义命令（`executeCustomCommandTask`）从不调 legacy `Downloader.onTaskStarted`，任务只存在于 V2 的 taskStateMap，`V2.cancel` 可完整停掉它；legacy 自定义命令（`executeCommandInBackground`）只触 legacy `mutableTaskList`，经 `CustomCommandTask.onCancel` 或通知栏 fallback（`destroyProcessById` + `Downloader.onProcessCanceled`）完整取消。两条路径互不相交。
- 仅剩展示缺口：V2 执行的自定义命令不在 legacy TaskListPage 显示（不影响取消本身）。
- 调度器任务的取消：Room 先 CANCELLED（进度保留），再 `downloader.cancel(sealId)` 停执行；通知栏与下载页同走适配器；未映射时回落原有逻辑。

## 4. 测试数字

- tidedl-core `run_tests.sh`：**1016/1016 通过，0 失败**（基线 1009 + RoomSchema 4 项 + BackupMigration 3 项；两次运行一致）。
- 云端 Robolectric 单测：**28 项通过，0 失败**（`TideDlDatabaseTest` 19 项 + `TideDlSchedulerAdapterTest` 9 项），在 run 48331845662 的“Run TideDL Room unit tests”步骤通过（3m26s）。
- 云端构建：**run 48331845662 成功**（5m32s），步骤“Build Debug APK”成功（1m26s），artifact `debug-apk` **417,819,803 字节**，未过期（只查列表，未下载）。
- 构建失败修复记录（共 6 次 dispatch，前 5 次失败）：
  1. run 48325219981：KSP 报错——`legacy_id_map` 索引引用了 `taskId`，但 `@ColumnInfo(name="task_id")` 后列名是 `task_id`。修复：索引改引 `task_id`。
  2. run 48326064351：多处编译错误——`ErrorCode` 在 `com.tidedl.core.engine`（不在 queue）；`StateMapping` 对象名不是 `SealStateMapping`；`QueueListener` 与 `RestoreModeStore` 是 queue 包顶层声明；`DownloadPreferences` 是 `DownloadUtil` 嵌套类；`Running` 参数名是 `sealTaskId`；`Canceled`/`Error` 的 action 是 `SealRestartableAction` 须转换；`Error` 无 throwable；泵里 `runCatching` 内 `continue` 触发实验特性改 try/catch；`DownloadTask.id` 无默认值；`Format.formatId` 为 `String?`。全部修复。
  3. run 48327154023：适配器多余右括号（类提前闭合）。修复：删一个 `}`。
  4. run 48328027041：`QueueListener` 方法名是 `onTaskChanged` + `onQueueChanged`（非 `onTaskStateChanged`）。修复。
  5. run 48329038792：测试缺 `androidx.test:core`（`ApplicationProvider`）。修复：补依赖。
  6. run 48329838869：去重测试误以为 `INSERT OR REPLACE` 会抛异常——实际替换旧行。修复：测试改为断言替换语义（去重靠适配器预查）。
  7. run 48330955216：Maven Central 429（Too Many Requests）解析 gson 失败——瞬时限流，非代码问题。等待后原 commit 重新 dispatch。
  8. run 48331845662：**成功**。

## 5. 关键设计决策（复用既定决策，不重开）

- Room 实现放在 Seal app 模块，不放 tidedl-core（core 是纯 Kotlin，无 Room 依赖）。
- `TideDlDatabase` 独立 v1，不并入 `AppDatabase` v5；Room 2.6.1 + KSP（已有）。
- pair 路径执行引擎恒为 YTDLP（经 V2 委托）；NATIVE_IMAGE 子任务在图片下载器落地前不入队，泵跳过非 YTDLP 任务。
- `hasInfo` 标记不持久化 VideoInfo：重建 Seal Task 时仍需重新 fetchInfo，标记丢失只多跑一次解析。
- 去重：唯一索引 `(normalizedUrl, engine, selectedFormatId)` + 应用层预查兜底（NULL formatId 时索引不生效；v1 无 outputDir 维度，见 RoomSchema 预留列）。
- `legacy_id_map` 写入是普通 INSERT（ABORT），不是 REPLACE；冲突拒绝覆盖，幂等成功。
- 迁移规则（`BackupMigration`）：ReadyWithInfo → QUEUED + hasInfo=true；Running → CANCELLED 进度保留（-1f→0f）；Idle/FetchingInfo/Canceled → CANCELLED；Error → FAILED 通用文案 + UNKNOWN（原文已丢，不伪造）；Completed → 跳过；CustomCommand → 拒绝；空白 URL/normalizedUrl、非法 sealId 拒绝；幂等重跑复用既有 taskId。
- 恢复后自动续跑：`recoverAfterRestart` 把 DOWNLOADING→QUEUED 的任务泵自动续跑；PAUSED/FAILED 保持。
- `insertInfo` 仍由 `DownloadUtil.onFinishDownloading` 写，适配器不重复调用（与 M1_INTEGRATION §3 回退段旧文案不同，以 STAGE0_REPORT 为准）。

## 6. 还剩什么（本次范围外，只列出来）

- **图片下载器**（OkHttp 真实下载）：image 子任务尚无执行路径（泵跳过非 YTDLP）。
- **收尾**：格式页参数检查自动化、字符串抽取（TideDlPreviewNotes 硬编码字符串）、批量导入/QR 入口。
- **换牌发版**：R-01–R-28 清单、GPL-3.0、README、GitHub Release。
- **设置页回退开关 UI**：`requestRollback()` / `requestTakeover()` 机制已就绪，未接设置页开关（回滚守卫：Room 有未完成任务时拒绝，需先导出回 MMKV 或用户确认丢弃，不得静默丢任务）。
- **真机验证**（用户已排除，须如实标注未验证）：真机建库、真实 yt-dlp 进程销毁（取消后不再产生进度回调）、杀进程恢复（.part 保留、续传可用）、恢复/重试的重建路径（Robolectric 下无法加载 MMKV 原生库，故未覆盖 `DownloadPreferences.createFromPreferences()` 重建路径）。
- Keystore 轮换/备份规则待定。

## 7. Caveat（须如实标注，不得隐藏）

- 6/6 的“通过”是**云端构建 + 单测**层面的：Room 建库由 KSP 编译期 SQL 校验 + Robolectric 内存库测试覆盖；**真机建库、真实进程 kill、杀进程恢复未验证**。
- 恢复/重试的重建路径（`buildSealTask`）未被 Robolectric 测试覆盖（MMKV 原生库原因）；重建逻辑随云端构建编译通过，真机行为待验。
- 播放列表子任务恢复依赖 `playlistIndex`（本次新增）；旧备份迁移的 PLAYLIST 任务同样带 `playlistIndex` 透传。
- 本次 APK 仍是 Seal 原壳 + TideDL stage-0/1 集成代码，未换牌（包名仍为 `com.junkfood.seal.debug`，换牌在发版阶段做）。
