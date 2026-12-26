# TideDL 响应性问题修复报告（FIX_RESPONSIVENESS_REPORT）

- 日期：2026-12-10
- 用户反馈：真机试用 v0.1.0-alpha.1 后，（1）界面不流畅，侧边栏里的东西有时点了没反应；（2）点了下载之后没有开始下载。
- 用户设备：Android 12、arm64-v8a，装的是 v0.1.0-alpha.1（与此前 run 48339048790 的 debug APK 下载链路代码相同）。
- 结论先行：已定位并修复两个根因（主线程 Room 异常导致入队无声失败；启动就绪信号无超时且有丢失路径），另按用户补充的设备信息排查了 Android 12 相关限制（见 §3）。云端构建已通过，**未发新 Release**，等用户真机确认后再发版。

## 1. 根因

### 1.1 主因：点下载时主线程调同步 Room DAO，异常逃逸、入队无声死掉

链路（代码位置均在 `build-check/seal-copy` 内）：

1. `app/src/main/java/com/tidedl/app/ui/page/downloadv2/configure/FormatPage.kt:155` 用 `rememberCoroutineScope()`（= Main dispatcher），`:227` 左右 `scope.launch { adapter.enqueuePair(...) }`。
2. `enqueuePair` → `findNonTerminal` → `taskDao.findNonTerminalByUrl(...)`，是**同步** Room DAO 调用。`app/src/main/java/com/tidedl/app/tidedl/db/TideDlDatabase.kt`（约 222–260 行）的全部 DAO 方法都是同步的（无 `suspend`），且生产环境的库**没有** `allowMainThreadQueries()`（全仓库 grep 无此调用；只有测试里有）。
3. Room 在主线程调同步 DAO 时直接抛 `IllegalStateException`（"Cannot access database on the main thread…"）。
4. 异常从 `enqueuePair` 里**原样抛出**（不是 `Result.failure`），所以 FormatPage 的 `.onFailure { downloader.enqueue(...) }` 回落根本跑不到；`rememberCoroutineScope` 的协程无声死掉，界面无任何提示，下载永远不开始。

同一缺陷类还存在于：

- `PlaylistSelectionPage.kt:107` + `:178`（播放列表入队，主线程调 `enqueuePair`）。
- `DownloadPageV2.kt:207` / `247` / `228` / `238`（取消 / 删除 / 恢复，主线程调 `cancelSealTask` / `removeSealTask` / `resumeSealTask`）。
- `TideDlSchedulerAdapter` 内部所有 Room 调用都是同步的（`TaskStore` 接口全是同步方法；`InMemoryQueueScheduler.enqueue` → `store.upsert` + `notifyChanged` → `queuedCount()` → `store.getByStatus(QUEUED)`）。

为什么测试一直没发现：`TideDlSchedulerAdapterTest` 的 setUp 用内存 Room 库时加了 `.allowMainThreadQueries()`，与生产环境的建库方式不一致，掩盖了主线程违规。

### 1.2 隐患：启动就绪信号可能永久丢失，下载器 init 无限等

- `TideDlBootstrap.awaitReady()` 原来是 `ready.first { it }`，**无超时**。
- `App.onCreate` 里启动协程先 `koin.get<TideDlSchedulerAdapter>()` 再 `adapter.start()`，最后才调 `TideDlStage1Startup.run()`——而 `markReady()` 只在 `run()` 的 `finally` 里。若 `koin.get()` 或 `adapter.start()` 先抛异常，`run()` 根本没跑到，就绪信号永远发不出。
- `DownloaderV2Impl.init`（`app/src/main/java/com/tidedl/app/download/DownloaderV2.kt`）的第二个协程（Dispatchers.IO）在 `enqueueFromBackup()` 之前 `awaitReady()`。经走查确认：直接点下载的入队路径不依赖 `awaitReady`（第一个协程独立），所以它**不是**“点了下载没反应”的全部解释；但它是真实存在的永久卡死隐患——启动流程一旦在 `markReady` 之前挂住，备份恢复分支就永远等不到信号。

### 1.3 侧边栏点着没反应：与主因同源的推断，尚未经 logcat 证实

侧边栏抽屉的点击路径是上游 Seal 代码（仅 rebrand 动过）：`NavigationDrawer.kt` 里 `scope.launch { onDismissRequest() }.invokeOnCompletion { onNavigateToRoute(...) }`，其中 `onDismissRequest = { drawerState.close() }`（`AppEntry.kt:122`）。`drawerState.close()` 会挂起等待主线程动画时钟推进；主线程一旦被卡住（§1.1 的未捕获主线程 Room 异常 → `App` 设置的默认未捕获异常处理器启动 `CrashReportActivity`，反复 churn），`close()` 就不返回，导航也就不触发。这是最合理的共同机制，但**需要用户真机 logcat 证实**（见 §6）。

## 2. 修了什么

提交均在 `main`，远端为用户自己的仓库 `https://github.com/Muse-TideDL/TideDL`（未动上游只读副本，未碰本地 Gradle）。

### commit `98c436de`（主修复）

- **`TideDlSchedulerAdapter` —— IO 内建 + 异常转 Result**：所有公开 suspend 方法内部统一经 `onIo` 切到 `Dispatchers.IO` 再碰 Room，调用方在哪个线程调都安全；入队类方法把未预期异常转为 `Result.failure`（`CancellationException` 仍原样抛出），调用方的 `.onFailure` 回落 V2 直连才有机会生效。另把 `pump()`、`pauseTask`、`resumeTask`、`cancelTask`、`retryTask`、`removeTask`、`cancelSealTask`、`resumeSealTask`、`removeSealTask`、`cancelBySealId`、`recoverAfterRestart`、`requestRollback` / `requestTakeover` 全部纳入同一约定。
- **`TideDlBootstrap.awaitReady()` 加 15s 超时**：`withTimeoutOrNull(AWAIT_TIMEOUT_MS)`，超时返回 `false`，调用方按当前恢复模式继续（未接管时 `shouldRestoreFromBackup()` 为 true，走 MMKV 恢复兜底）。新增仅测试用的 `resetForTest()`。
- **`App.onCreate` 启动协程加 finally 兜底**：整个启动协程包进 `try/catch/finally`，任何一步抛异常都记日志、记 `migrationError`，`finally` 里一定 `markReady()`。
- **`TideDlStage1Startup.run()` 加分阶段耗时日志**（tag `TideDlStage1`）：启动开始、MMKV 迁移开始/结束、接管、恢复、markReady，各记经过毫秒数，真机卡住时凭 logcat 定位哪一步。
- **调用点改 IO + 入队失败给 Toast**：
  - `FormatPage`、`PlaylistSelectionPage`：入队改 `scope.launch(Dispatchers.IO)`；两路都失败（适配器 + V2 直连）时 `Toast(R.string.tidedl_enqueue_failed)`，不再静默。
  - `DownloadDialogViewModel.downloadWithPreset`：本来就在 IO 上，补“两路都失败时 Toast”；内部 `enqueueImageSubtask` 同样处理。
  - `DownloadPageV2`：取消 / 删除 / 恢复改 `scope.launch(Dispatchers.IO)`，失败时 Toast（`R.string.tidedl_task_action_failed`）或回落 V2 restart。
  - 新增字符串 `tidedl_enqueue_failed` / `tidedl_task_action_failed`（`app/src/main/res/values/strings.xml`）。
- **workflow**：`tidedl-debug.yml` 的单测步骤加入两个新测试类（见 §4）。

### commit `7733f54b`（构建修复）

- `resultOrFailure` 由 `inline fun` 改为普通 `suspend fun`：Kotlin 不允许 inline 函数带 suspend lambda 参数，首轮云端构建在 `compileGenericDebugKotlin` 失败（run 48352537951），报错正在此处。

### commit `3deb7338`（测试修复，两个潜伏问题）

- `TideDlDatabaseTest.entityToDownloadTaskRoundTripDirect` 是潜伏的 flake：原来两次调 `task()`，而 `DownloadTask.createdAtMillis` 默认取当前毫秒，两次调用跨过毫秒边界就断言失败。改为只建一次再往返。
- `pump()` 的 `buildSealTask` 兜底由 `catch (Exception)` 扩为 `catch (Throwable)`（仍原样抛出 `CancellationException`）：重建读 MMKV 偏好（`DownloadPreferences.createFromPreferences()`），偏好损坏 / `DownloadUtil` 初始化失败时抛的是 `Error`（`ExceptionInInitializerError` / `NoClassDefFoundError`），只抓 `Exception` 会让整个泵崩掉、resume/retry 跟着抛；约定是重建失败任务置 FAILED，不杀泵。

## 3. Android 12（用户设备）排查

用户补充设备信息后，逐项核查了 Android 12 的后台执行限制、通知 trampoline 限制、前台服务要求与目标 SDK 的关系。结论：**这些系统限制都不是本次两个症状的原因**；但发现两个次要风险，一并记录。

已排除（均有代码证据）：

| Android 12 限制 | 核查结果 |
|---|---|
| 通知 trampoline（通知动作里起 Activity 会被系统拦截） | 不命中。`NotificationActionReceiver` 只有取消任务和复制错误报告（剪贴板 + Toast），**不启动任何 Activity**；通知的点击 intent 是直接的 `PendingIntent.getActivity`（`DownloaderV2.kt:342`、`Downloader.kt:422`），属于直连，不走 trampoline。 |
| PendingIntent 可变性（targetSdk 31+ 未声明 mutability 会崩溃） | 不命中。全仓库的 `PendingIntent` 均为 `FLAG_IMMUTABLE`（`DownloaderV2.kt:346`、`NotificationUtil.kt:84/194/230`、`DownloadService.kt:21`、`Downloader.kt:426`）。 |
| 前台服务后台启动限制（`ForegroundServiceStartNotAllowedException`） | 点下载时应用在前台，不命中。`App.startService()` 用的是 `bindService(BIND_AUTO_CREATE)` 绑定服务，`DownloadService.onBind()` 里同步调 `startForeground()`；服务声明 `foregroundServiceType="specialUse"`，权限 `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` 均已声明。 |
| `POST_NOTIFICATIONS` 运行时权限 | Android 13+ 才需要；Android 12 上通知默认开启，不影响。设置页里已有该权限的申请入口（`GeneralDownloadPreferences.kt:136`）。 |
| `android:exported` 缺失 | `NotificationActionReceiver` 无 intent-filter，默认不导出，符合 Android 12 要求；各 Activity / Service 的 exported 均已声明。 |
| 后台 Doze / 应用待机 | 只影响应用退到后台后的下载续跑，不解释“在前台点了下载没反应”。设置页已有省电白名单提示（`SettingsPage.kt:69-137`，`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`），建议用户允许。 |
| arm64-v8a 原生库 | 本次构建的 arm64-v8a APK 已验证含 `native-code: 'arm64-v8a'`（见 §5），与用户手机 ABI 一致。 |

两个次要风险（非本次根因，值得后续处理）：

1. **通知动作在后台触发的 FGS 启动风险**：`NotificationActionReceiver.onReceive` 里 `get<DownloaderV2>()` 会触发 Koin 创建 `DownloaderV2`，其 init 的任务数收集器在任务数 > 0 时调 `App.startService()` → 绑定服务 → `onBind` 里 `startForeground()`。若此时进程刚被系统杀过、`isServiceRunning` 为 false，且应用处于后台，Android 12 可能以 `ForegroundServiceStartNotAllowedException` 拒绝。触发条件窄（进程已死 + 后台点通知动作），表现为点通知取消时崩溃，不是“点了下载不开始”。建议后续在 `App.startService()` / `onBind` 处捕获并降级。
2. **主线程卡住会放大前台服务超时风险**：`onBind` 在主线程执行，若主线程被 §1.1 的异常 churn 拖住，`startForeground()` 可能超过系统时限，导致服务被停。本次主修复消除了 churn 的源头，顺带缓解了这一条。

## 4. 测试

- **tidedl-core**：`run_tests.sh` 全过，**1060/1060，0 失败**（基线未动）。
- **云端 Robolectric 单测**（`tidedl-debug.yml` 的 `testGenericDebugUnitTest` 步骤，4 个测试类）：**43 个测试全部通过**。过程记录：首轮构建 run 48352537951 在 `compileGenericDebugKotlin` 失败（`resultOrFailure` 的 inline + suspend lambda 问题，已修，commit `7733f54b`）；第二轮 run 48353425481 编译通过但 43 个测试里 2 个失败（§2 的 `3deb7338` 两个潜伏问题，已修）；第三轮 run 48354572775 全部通过。
- **新增回归测试**（`app/src/test/java/com/tidedl/app/tidedl/`）：
  - `TideDlBootstrapTest`（4 个）：超时未就绪返回 false 且快速返回；已就绪返回 true；`markReady` 后 `awaitReady` 立即返回 true；`AWAIT_TIMEOUT_MS` 为 15_000。
  - `TideDlSchedulerAdapterMainThreadTest`（4 个）：主线程调 `enqueuePair` 成功且任务经泵进入 DOWNLOADING（DB **不**加 `allowMainThreadQueries`，与生产一致）；主线程调 `cancelTask` 成功；主线程调 `resumeTask` 成功；store 抛异常时 `enqueuePair` 返回 `Result.failure` 而不是抛异常；启动失败仍 `markReady`。其中恢复测试覆盖了 §2 的泵重建 Error 兜底。

## 5. 云端构建验证

- 成功 run：**48354572775**，`https://github.com/Muse-TideDL/TideDL/actions/runs/48354572775`，结论 success。
- 产物：`debug-apk`，423,707,457 字节（20 天保留）。
- 已下载并用 aapt 校验：
  - 通用包 `TideDL-0.1.0-alpha.1-generic-universal-debug.apk`，168,901,710 字节，SHA-256 `088332f1b750dad1aba79650d56c7cca6c5b00da10660613b1e0f313ed46d356`，包名 `com.tidedl.app.debug`，versionName `0.1.0-alpha.1-debug`，compileSdk 35，minSdk 24，targetSdk 35，应用名 TideDL Debug。
  - arm64-v8a 包 `TideDL-0.1.0-alpha.1-generic-arm64-v8a-debug.apk`，66,540,190 字节，`native-code: 'arm64-v8a'`，与用户手机 ABI 一致。
- 失败的中间 run：48352537951（编译错误）、48353425481（2 个单测失败），均已修复并记录在 §2 / §4。

## 6. 哪些已解决，哪些仍需用户真机确认

**已解决（代码层面，云端构建 + 单测证实）：**

- 点下载无声不开始的主因：主线程 Room 异常逃逸。修复后入队走 IO，异常转 `Result.failure`，回落 V2 直连；两路都失败时有 Toast，不再静默。
- 启动就绪信号永久丢失的隐患：15s 超时 + 启动协程 finally 兜底 markReady，下载不再可能被启动信号永久卡死。
- 泵在重建任务读偏好抛 Error 时崩掉的问题：重建失败改为任务置 FAILED，泵继续跑。

**仍需用户真机确认（无法在云端复现）：**

1. **点下载是否开始下载**：装本次构建的 debug APK（run 48354572775 的产物，或等新 Release），点一个视频下载，看是否进入下载页 / 出现进度。
2. **侧边栏点击是否恢复**：§1.3 的机制是推断，主线程卡住的源头已修，但需真机验证抽屉点击不再丢响应。
3. **启动各阶段耗时**：若仍有卡顿，抓 logcat 看 `TideDlStage1` 各阶段耗时，定位哪一步慢。

**抓 logcat 的具体方法**（复现后立即抓）：

```sh
adb logcat -d | grep -E "TideDlStage1|TideDlDownload"
```

- `TideDlStage1`：启动开始、MMKV 迁移开始/结束、接管、恢复、markReady 各阶段的耗时（毫秒）。
- `TideDlDownload`：下载入队 / 泵 / V2 入队的日志。
- 如需完整上下文，把 `grep` 去掉后按时间截取复现前后约 1 分钟的日志发回；另可附 `adb logcat -d | grep -E "AndroidRuntime|FATAL"` 看有无崩溃。

**未做的事**：未发新 Release（按任务要求，只推 main 并跑通 debug 构建验证，等用户确认修好后再发版）；未改上游只读副本；未动本地 Gradle；未重开已定决策（名字、GPL-3.0、iOS 暂缓、gallery-dl 延到 M2）；未把任何凭证、token 写进文件或报告。
