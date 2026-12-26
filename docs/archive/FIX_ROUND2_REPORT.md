# TideDL 第二轮修复报告（FIX_ROUND2_REPORT）

- 日期：2026-12-10
- 用户反馈：第一轮修复后流畅基本解决，但（1）点击仍有时无响应；（2）要求把最新 yt-dlp 打进包里（一些电脑上能用 yt-dlp 下载的视频，手机上无法下载）。
- 结论先行：两件事都已做完并云端验证通过。**（A）抽屉导航不再等关闭动画**，9 个侧边栏项改为先导航、再后台关抽屉；（B）youtubedl-android **0.17.3 → 0.18.1**（内嵌 yt-dlp 2025.11.12 + QuickJS），并把官方 **yt-dlp 2026.12.06** 二进制以 `res/raw/ytdlp` 打进包里、从 APK 内实测验证；已安装用户首次启动时更新器绕过每周节流，保证设置页显示的版本确实变新。云端构建已通过，**未发新 Release**，等用户真机确认后再发版。

## 1. 根因

### 1.1 点击仍有时无响应：抽屉导航被关闭动画 gate 住

代码位置（`build-check/seal-copy` 内）：

- `app/src/main/java/com/tidedl/app/ui/page/NavigationDrawer.kt` 的 `NavigationDrawerSheetContent` 里，9 个抽屉项（下载队列、下载历史、自定义命令、设置、通用设置、下载目录、Cookies、故障排除、关于）全是同一写法：
  `scope.launch { onDismissRequest() }.invokeOnCompletion { onNavigateToRoute(...) }`，其中 `onDismissRequest = { drawerState.close() }`（`AppEntry.kt`）。
- `DrawerState.close()` 是 suspend 函数，**要等关闭动画在主线程跑完才返回**。主线程一卡（重组、动画时钟 stall），点击就表现为“没反应”，导航被动画 gate 住。
- 对照组：同一文件的 `NavigationRailContent`（底部/侧边导航栏）是直接 `onClick = { onNavigateToRoute(...) }`，不等 close——同样的目的地，导航栏点按立即响应，抽屉点按要等动画。这就是第一轮报告 §1.3 推断的机制（当时无 logcat 证实）；本轮按代码证据修掉，不再依赖真机 logcat。

### 1.2 手机上部分视频下不了：旧 yt-dlp + 缺 JS 运行时

- 之前打包的 youtubedl-android 0.17.3 内嵌的 yt-dlp 是 2025 年中的旧版；yt-dlp **2025.11.12 起废弃了内置 Python jsinterp**，YouTube 的 n-sig/签名 JS 必须由外部 JS 运行时执行。旧库没有 JS 运行时，这类视频在电脑（新版 yt-dlp + deno/JS 运行时）能下、在手机上失败。
- 0.18.x 的修复正是这个：2025-11-07 提交 “Add quickJS” 给 4 个 ABI 各加了 `libqjs.so`，每次执行 yt-dlp 时自动追加 `--js-runtimes quickjs:<libqjs.so 路径>`（`YoutubeDL.kt` 0.17.4 → 0.18.1 的 diff 只有这 3 处新增，无签名变化）。
- 但 0.18.1 内嵌的 yt-dlp 也只是 2025.11.12（2025-11-16 提交 “Bump yt-dlp binary 2025.11.12”），仍比最新稳定版 2026.12.06 旧约三周，所以又用随包 asset 覆盖到 2026.12.06（见 §2.2）。

## 2. 改了什么

提交均在 `main`，远端为用户自己的仓库 `https://github.com/Muse-TideDL/TideDL`（未动上游只读副本，未碰本地 Gradle）。

### commit `7dd41e80`（抽屉点击）

- `NavigationDrawerSheetContent` 新增 `navigate(route)`：先 `onNavigateToRoute(route)`，再 `scope.launch { onDismissRequest() }` 后台关抽屉；9 个抽屉项的 onClick 全部改为 `navigate(Route.X)`。
- 安全依据：抽屉包在 `NavHost` 外层（`AppEntry`），导航后抽屉不卸载，此时再关是安全的；`navController.navigate` 带 `launchSingleTop`，快速连点不会重复入栈。

### commit `e6f15855`（yt-dlp 升级 + 内置新版 + 更新器）

- **`gradle/libs.versions.toml`：`youtubedlAndroid = "0.17.3"` → `"0.18.1"`**（library / ffmpeg / aria2c 三个模块同升；三者 0.18.1 均已在 Maven Central 核实，见 §3）。
- **新增 `app/src/main/res/raw/ytdlp`**：官方 yt-dlp **2026.12.06** 二进制（3,074,680 字节），覆盖 youtubedl-android 库自带的 `R.raw.ytdlp`。Android 资源合并规则是同名资源以 app 模块为准；`aapt dump resources` 证实包内只有一份 `raw/ytdlp`（属 `com.tidedl.app.debug`，库的那份已被覆盖）。从 APK 内解出的文件 SHA-256 与官方 `SHA2-256SUMS` 完全一致，`python3 yt-dlp --version` 打印 `2026.12.06`（见 §6）。
  - 注意：该 asset 只在首次安装（`noBackupFilesDir` 里还没有 yt-dlp 二进制）时由库的 `init_ytdlp` 拷入；已安装用户磁盘上已有旧二进制，不会被重拷——由下一条兜底。
- **`UpdateUtil` 新增 `BUNDLED_YT_DLP_VERSION = "2026.12.06"` 与纯函数 `isYtDlpOlderThan(version, floor)`**（按点分数字段逐段比较；空串视为低于下限；nightly 的 `2026.12.8.232658.dev0` 比 `2026.12.06` 新，判为不低于下限）。
- **`YtdlpUpdater`：记录版本低于随包下限时绕过每周节流**，立即拉新版；否则已安装用户可能一周内仍在设置页看到旧版本。节流逻辑其余不变（仍要求下载器空闲、有网）。
- **新增测试 `UpdateUtilTest`**（3 个：低于下限/不低于下限/下限值与内置二进制一致），并加入 `tidedl-debug.yml` 的测试步骤。
- 兼容性核查（升级前已做）：`YoutubeDL.kt` 0.17.4 → 0.18.1 的 diff 只有 QuickJS 3 处新增；`YoutubeDLUpdater` 0.18.1 的更新通道（STABLE/NIGHTLY/MASTER）、asset 名 `yt-dlp`、版本号存 SharedPrefs 的机制与旧版一致；Seal 用的 `init / getInfo / execute / updateYoutubeDL / version / destroyProcessById` 签名均未变。应用内更新器（`UpdateUtil.updateYtDlp`、`YtdlpUpdateDialog`）无需改动。

## 3. 版本前后对比

| 项目 | 之前 | 之后 | 来源/发布日期 |
|---|---|---|---|
| youtubedl-android（library/ffmpeg/aria2c） | 0.17.3 | **0.18.1** | Maven Central 最新版；yausername 仓库 tag 0.18.1（2025-11-16）；上游 Seal main 仍用 0.17.3 |
| 库内嵌 yt-dlp | 约 2025 年中旧版 | **2025.11.12**（随 0.18.1） | yausername 提交 0611bd9b “Bump yt-dlp binary 2025.11.12” |
| 随包内置 yt-dlp（二进制） | 库内嵌旧版 | **2026.12.06** | yt-dlp 官方最新稳定版，2026-12-06 发布（GitHub API `releases/latest` 核实，tag `2026.12.06`，2026-12-06T01:09:05Z） |
| JS 运行时 | 无 | **QuickJS（libqjs.so，4 个 ABI 各一份）** | 0.18.0/0.18.1 新增；每次执行自动加 `--js-runtimes quickjs:…` |
| Python / FFmpeg（随 0.18.0） | Python 3.8 系旧版 | **Python 3.12.11 / FFmpeg 7.1.1** | yausername 2025-09-27 提交 |
| 应用内更新器 | 每周节流 | 每周节流 + **低于随包下限时绕过** | 本轮改动；通道默认仍为 NIGHTLY（既有默认，未改） |

**用户在设置里验证的方法**：安装本次 debug APK 后，打开「设置 → 通用下载设置」，看「更新 yt-dlp」一行的版本号。首次启动且有网时，若记录版本低于 2026.12.06，更新器会绕过每周节流立即拉新版；之后该行应显示 `2026.12.06`（或更新的 nightly 开发版——因为更新通道默认是 NIGHTLY，自动更新可能拉到比稳定版更新的 nightly 构建，这是既有默认行为；如只想看稳定版，可在 yt-dlp 更新设置里把通道改回 STABLE 再点一次更新）。

## 4. 全仓库审计：其余点击阻塞点（已逐项核查）

除 §1.1 外，按任务要求审计了其余主线程同步 Room/MMKV/SharedPreferences、`DownloadPreferences.createFromPreferences()`、Compose、App 启动等，结论是**其余路径均已干净**（证据在右列；第一轮已修的不再重复）：

| 检查点 | 结论 |
|---|---|
| FormatPage / PlaylistSelectionPage / DownloadPageV2 的入队、取消、删除、恢复 | 第一轮已改 IO；适配器内部也切 IO（`onIo`），双重保险 |
| `DownloadDialogViewModel`、`HomePageViewModel`、`VideoListViewModel`、`Downloader.getInfoAndDownload` | 全部 `viewModelScope/applicationScope.launch(Dispatchers.IO)`，probe（`YoutubeDL.execute`，含网络 + 进程等待）不在主线程 |
| `DatabaseUtil`（上游 AppDatabase） | DAO 全是 `suspend` 函数，Room 会挂起不阻塞主线程；无 `allowMainThreadQueries` 也无妨 |
| `YoutubeDL.getInstance().version()`（设置页/故障排除页在组合时调用） | 读了库源码（`YoutubeDLUpdater.version`）：只是读 SharedPrefs，不起进程，不阻塞 |
| `UpdateUtil.updateYtDlp()`（设置页点“更新”） | 内部自带 `withContext(Dispatchers.IO)`，主线程调也安全；`YtdlpUpdater` 同样在 IO 上跑 |
| `App.onCreate` | `YoutubeDL/FFmpeg/Aria2c.init` 在 IO 协程；stage-1 启动在 IO 协程且 finally 保底 `markReady`；Koin 的 Room `build()` 是惰性的，不查库 |
| `DownloaderV2.init` | Default/IO 协程；`awaitReady` 15s 超时 |
| `TaskFactory.createWithConfigurations`（格式页点下载时主线程调） | 纯内存列表过滤 + MMKV 读（`createFromPreferences` 只是读内存中的 MMKV 偏好），无磁盘/网络 |
| `TideDlSchedulerAdapter`（`pump`、`syncSealState`） | 内部 `CoroutineScope(SupervisorJob() + Dispatchers.IO)`，同步 Room 调用都在 IO 线程 |
| `VideoListViewModel.importBackup`、模板/快捷方式页的 `DatabaseUtil` 调用 | IO 协程或 suspend DAO；文件读写在 IO |
| `NavigationRailContent`（导航栏） | 直接 `onNavigateToRoute`，无等待，本就是正确的写法 |

## 5. 测试

- **tidedl-core**：本地 kotlinc 运行 `run_tests.sh`，**1060/1060 通过，0 失败**（本轮未动 core，基线保持）。
- **云端 Robolectric 单测**（`tidedl-debug.yml` 的 `testGenericDebugUnitTest` 步骤，5 个测试类）：**全部通过**。新增 `UpdateUtilTest` 3 个（低于下限/不低于下限/下限值与内置二进制一致），其余 43 个与第一轮一致（43 + 3 = 46）。
- 失败的中间 run：无。本轮首个云构建即一次通过（见 §6）。

## 6. 云端构建验证

- 成功 run：**48364431224**，`https://github.com/Muse-TideDL/TideDL/actions/runs/48364431224`，结论 success；job `build-debug` 2026-12-09 17:40:11Z → 17:47:48Z（约 7.6 分钟）；全部步骤 success（含 `Run TideDL Room unit tests`、`Build Debug APK`、`Upload Debug APK`）。
- 产物：`debug-apk`，586,681,105 字节（比第一轮的 423,707,457 字节大：新添 `res/raw/ytdlp` 约 3 MB、四份 `libqjs.so`、0.18.1 的 Python 3.12/FFmpeg 7.1.1；20 天保留）。
- 已下载并用 aapt 校验（`~/workspace/tidedl/build-check/debug-apk-fix-round2/`）：
  - 通用包 `TideDL-0.1.0-alpha.1-generic-universal-debug.apk`，250,229,559 字节，SHA-256 `fcd84a24be74b05a5d80e33646e45455d34b7f54393908f7d56c38a3f671819f`，包名 `com.tidedl.app.debug`，versionName `0.1.0-alpha.1-debug`，compileSdk 35，minSdk 24，targetSdk 35，应用名 TideDL Debug，`native-code: arm64-v8a armeabi-v7a x86 x86_64`。
  - arm64-v8a 包 `TideDL-0.1.0-alpha.1-generic-arm64-v8a-debug.apk`，88,564,223 字节，SHA-256 `20615ecc3484fe9763e287a912656541d912e4b3deb7de8186f4ee319fae244c`，`native-code: 'arm64-v8a'`，与用户手机 ABI 一致。另有 armeabi-v7a（81,276,517 字节）、x86（87,251,801 字节）、x86_64（91,606,790 字节）包。
  - **内置 yt-dlp 实测**：从通用包解出 `res/raw/ytdlp`（3,074,680 字节），SHA-256 `72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d`——与 yt-dlp 官方 2026.12.06 发布的 `SHA2-256SUMS` 完全一致；`python3 yt-dlp --version` 打印 `2026.12.06`。`aapt dump resources` 显示包内只有一份 `raw/ytdlp`（属 `com.tidedl.app.debug`），app 的覆盖已生效。
  - **QuickJS 实测**：通用包内含 `lib/arm64-v8a/libqjs.so`、`lib/armeabi-v7a/libqjs.so`、`lib/x86/libqjs.so`、`lib/x86_64/libqjs.so`。
- 下载小插曲：`gh run download` 默认把 586 MB 的 zip 写到 `/tmp`（512 MB tmpfs）导致 “no space left on device”，改用 `TMPDIR` 指到 workspace 下的目录后成功下载；不影响产物。

## 7. 哪些已解决，哪些仍需用户真机确认

**已解决（代码层面，云端构建 + 单测 + APK 实测证实）：**

- 侧边栏点击被关闭动画 gate 住的问题：9 个抽屉项改为先导航、再后台关抽屉。
- yt-dlp 旧版 + 缺 JS 运行时：库升到 0.18.1（内嵌 2025.11.12 + QuickJS），随包二进制升到官方最新稳定版 2026.12.06（SHA-256 已验）。
- 已安装用户设置页版本迟迟不变的问题：记录版本低于随包下限时，更新器绕过每周节流立即拉新版。

**仍需用户真机确认（无法在云端复现）：**

1. **侧边栏点击是否恢复**：装本次构建的 arm64 APK，点抽屉里的各项（下载队列、下载历史、设置等），看是否立即跳转、不再丢响应。
2. **设置页 yt-dlp 版本**：按 §3 的方法看「更新 yt-dlp」一行是否为 `2026.12.06`（或更新的 nightly 版）；首次启动需联网。
3. **之前下不了的视频是否能下**：用之前在电脑上能下、手机上失败的链接再试一次（重点是 YouTube 类需要 JS 解签名的视频）；若仍失败，把链接和设置页显示的 yt-dlp 版本发回。
4. **点下载是否开始下载**：第一轮已修，本轮未动该路径；顺带确认即可。

## 8. 未做的事

未发新 Release（按任务要求，只推 main 并跑通 debug 构建验证，等用户确认修好后再发版）；未改上游只读副本；未动本地 Gradle；未重开已定决策（名字、GPL-3.0、iOS 暂缓、gallery-dl 延到 M2）；未恢复上游 `README.md` / `CONTRIBUTING.md`；未把任何凭证、token 写进文件或报告。
