# TideDL 第三轮诊断规划（DIAGNOSIS_PLAN_R3）

- 日期：2026-12-10（CST）
- 状态：**只做思考与规划，不改代码、不推仓库、不触发云端构建、不发 Release**
- 依据：`~/workspace/custom-skills/android_cloud_build_delivery/SKILL.md` —— 在确认用户实际安装的包（指纹/版本）之前，不要假设新代码已在运行，也不要开第三轮盲修。
- 相关文件：`FIX_RESPONSIVENESS_REPORT.md`（第一轮，98c436de）、`FIX_ROUND2_REPORT.md`（第二轮，7dd41e80 / e6f15855）、`FIXED_DEBUG_KEYSTORE_PREP.md`（固定 debug 签名方案，未执行，等用户在 A/B/等重装结果之间决定）

## 0. 用户最新反馈（2026-12-10 21:15 CST）—— 本轮诊断的起点

用户原话要点：

1. **刚装好时点击都可以正常响应**；
2. **用它下载一次之后**，侧边栏里的按钮点了**有动画反应（ripple），但不会跳转**到目标界面；
3. 下载功能还是不行；
4. 给了第二条链接 https://x.com/Meta/status/2104418965586116707?s=20 ，明确说**绝对不是敏感视频**。

关键区分（必须先定性，再动手）：

- “点击根本没收到”（无 ripple、无震动、无任何反应）≠“收到了 ripple 但导航没执行”。
- 用户说的是**后者**：点击事件已到达抽屉项，`onClick` 已跑，但界面没有跳到目标页。
- 因此排查重点不是点击监听丢了，而是：**导航调用了但被立刻撤销 / 导航执行了但被抽屉盖住看不见 / 导航调用本身是空操作**。这三者在 logcat / 导航栈快照里是可区分的（见 §5）。

## 1. 已确认的事实

### 1.1 两轮修复做了什么（不要重新假设）

- 第一轮（commit `98c436de`）：`FormatPage` 在主线程调同步 Room DAO，异常逃逸、入队无声死掉；同类缺陷在播放列表入队和下载页操作里；另修 `awaitReady()` 无超时、启动协程 finally 兜底、入队失败 Toast、泵重建 Error 兜底。
- 第二轮（commit `7dd41e80`）：抽屉 9 个项原来是 `scope.launch { drawerState.close() }.invokeOnCompletion { onNavigateToRoute(...) }`，`close()` 要等关闭动画在主线程跑完才返回；改为先导航、再后台关抽屉。`NavigationDrawer.kt:175-179` 的 `navigate(route)` 现在是先 `onNavigateToRoute(route)`，再 `scope.launch { onDismissRequest() }`。
- 第二轮（commit `e6f15855`）：youtubedl-android 0.17.3 → 0.18.1（内嵌 yt-dlp 2025.11.12 + QuickJS），并把官方 yt-dlp **2026.12.06** 二进制以 `app/src/main/res/raw/ytdlp` 打进包里；从通用包解出的二进制 SHA-256 `72dc239e…b26d` 与官方 `SHA2-256SUMS` 一致，`--version` 打印 `2026.12.06`。
- 云端构建 run `48364431224` 成功；tidedl-core 1060/1060；云端 Robolectric 46 通过。**但这些只证明代码进了仓库、构建通过，不证明用户手机上跑的是这份代码。**

### 1.2 签名问题仍未排除（诊断的第一道门）

- 第一轮 arm64 包证书 SHA-256：`8C365330…BED1D`；第二轮 arm64 包：`EC868458…8F413`。两者不同，每次云端构建都在临时 runner 上现生成 debug keystore。
- 包名同为 `com.tidedl.app.debug`，versionCode 同为 `1000112`（arm64），versionName 同为 `0.1.0-alpha.1-debug`。
- Android 规则：同包名、签名不同时，直接覆盖安装会被拒（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`，手机只显示“应用未安装”），手机里留下的仍是旧包。
- 固定 debug 签名方案已备好在 `FIXED_DEBUG_KEYSTORE_PREP.md`（生成固定 `debug.keystore`、提交进仓库或放 GitHub Secret、debug 独立签名配置、Alpha(0,1,0,1)→(0,1,0,2)、versionCode 1_000_110→1_000_120、arm64 1000112→1000122），**未执行，等用户决定**。注意该准备稿 §7 的正确口径：**从旧随机签名包升到固定签名包的这一次仍是签名变化，首次仍需先卸载旧包再装**；固定签名只保证这一次之后的构建能直接覆盖安装。

### 1.3 导航链路的代码事实（本轮新查）

- `AppEntry.kt:99-103`（`ui/page/AppEntry.kt`）：在组合期间（不是 `LaunchedEffect` 里）有一段守卫：
  ```kotlin
  if (sheetState is DownloadDialogViewModel.SheetState.Configure) {
      if (navController.currentDestination?.route != Route.HOME) {
          navController.popBackStack(route = Route.HOME, inclusive = false, saveState = true)
      }
  }
  ```
  即：**只要 `sheetState` 还是 `Configure`，每次重组都会把导航弹回 HOME**。这是在组合里直接调导航的副作用，本身就是 Compose 反模式。
- `AppEntry.kt:123-131`：`onNavigateToRoute` 只有在 `currentRoute != it` 时才导航，导航时 `launchSingleTop = true`、`popUpTo(route = Route.HOME)`。点已经在的页面是空操作（符合预期）；点别的页面应导航，但会被上一条守卫立刻弹回。
- `DownloadDialogViewModel.kt:155-156`：`proceedWithUrls()` 把 `sheetState` 置为 `Configure(urlList)`。
- `DownloadDialogViewModel.kt:417-418`：`hideDialog()` **只**把 `sheetValueFlow` 置为 `Hidden`，**不碰 `sheetStateFlow`**。`Loading` 时还会调 `cancel()`（销毁 yt-dlp 进程、取消任务），但 `Configure` 时什么都不做。
- `DownloadDialogV2.kt:637-802`（`ConfigurePage`）：页面上的“下载”按钮直接发 `Action.DownloadWithPreset`；`DownloadDialogViewModel.kt:279` 起的 `downloadWithPreset()` 最后调 `hideDialog()`，于是 **`Configure` 状态被永久粘住**，直到下一次 `ShowSheet()`（无链接列表时置 `InputUrl`，`DownloadDialogViewModel.kt:444`）或下一次 `FetchFormats`/`FetchPlaylist`（置 `Loading`，`:242` / `:276`）或失败（置 `Error`，`:239` / `:271`）。
- 结论链（预设下载路径）：粘贴链接 → `InputUrlDialog` → `ProceedWithURLs` → `Configure` → 点“下载” → `DownloadWithPreset` → `hideDialog()` 只藏了底部弹窗，`sheetState` 仍是 `Configure` → 此后**任何一次重组**（进度更新、抽屉动画、状态流变化都会触发）都会把非 HOME 的导航弹回 HOME。用户看到的就是：有 ripple、导航执行了、又立刻被弹回，抽屉还开着，看起来像“没跳转”。
- 走 `FetchFormats` 路径时（先取格式再进 `FormatPage` 下载）：`sheetState` 会变成 `Loading`，守卫不触发；但 `FormatPage` 自身的下载动作（`FormatPage.kt:150-260` 附近，IO 入队）**不关闭自己的 M2 底部弹窗、不重置 `selectionState`**，`FormatPage` 的弹窗在下载后仍留在 HOME 之上。两者是不同的残留路径，验收时要分开测（见 §7）。
- `DownloadPageV2.kt:399-402` 的附带 bug（次要，不宜当主因）：`LaunchedEffect(selectedTask, taskDownloadStateMap.size)` 里写的是 `selectedTask == null`（比较，不是赋值），任务被删后 `selectedTask` 永远清不掉，任务操作弹窗的状态会泄漏。

### 1.4 下载后主线程会被进度流持续占用（放大器，不是独立根因）

- `DownloaderV2.kt:102-103, 107-135`：`taskStateMap` 是 `SnapshotStateMap`；两个 `snapshotFlow` 收集器在每次快照变化时都跑：其一做 `doYourWork()` 并按运行数启停前台服务；其二对未完成任务做 `PreferenceUtil.encodeTaskListBackup(it)`——`PreferenceUtil.kt:439-442` 把**整个任务列表序列化成 JSON 再写 MMKV**，且 `distinctUntilChanged` 对 `Map` 按值比较，进度浮点数一变就触发。
- `TideDlSchedulerAdapter.kt:113-129`：`start()` 里另有一个 `snapshotFlow { downloader.getTaskStateMap().toMap() }.collectLatest`，每次变化都对每个任务调 `syncSealState()`；`syncSealState()`（`:553-575`）在 `Running` 时调 `scheduler.onProgress()` 写 Room。进度回调本身（`DownloaderV2.kt:309-317` 的 `download()` 进度回调）没有任何节流，直接把 `taskStateMap[task] = copy(progress=…)` 写回快照——每一次 yt-dlp 进度行都会触发一次 UI 重组（`DownloadPageImplV2` 读 `taskStateMap`，`derivedStateOf` 过滤 + `sortedBy` 重排整个列表）。
- 后果：下载一旦开始，主线程就被持续的重组 + IO 侧的备份/同步循环拖住；这会放大 H1（每次重组都重跑弹回守卫）和 H2（抽屉关闭动画的时钟被饿死），但单独它只会让界面变慢，不会让导航“永远不跳”。验收时要把“停掉/取消下载后导航是否立即恢复”作为区分项。

## 2. 对照实验：两条 X 链接（核心证据，本轮新增）

用户给的两条链接，主代理已在电脑上用**手机同款 yt-dlp 2026.12.06（从第二轮通用包解出的 `res/raw/ytdlp`，SHA-256 `72dc239e…b26d`）、无 Cookie、游客身份**实测。

|  | 链接 1（第一条） | 链接 2（对照，Meta） |
|---|---|---|
| 链接 | https://x.com/ywQ888Q/status/2127706391280517628 | https://x.com/Meta/status/2104418965586116707?s=20 |
| fxtwitter `possibly_sensitive` | `true`（33.133 秒、1080x1920） | `False`（用户明确说绝对不是敏感视频，fxtwitter 确认） |
| 电脑 guest yt-dlp 2026.12.06 结果 | 报错 `ERROR: [twitter] 2127706391280517628: No video could be found in this tweet`；verbose 已拿到 guest token 和 GraphQL JSON，但无视频格式；legacy API 404，syndication 429 | `--simulate` 识别成功（48.933 秒、mp4）；**完整下载成功，得到 3.7 MB 的 `meta_test.mp4`，视频+音频已用 ffmpeg 合并** |
| 该推文确实有视频吗 | 有。fxtwitter API 给出直接 mp4：https://video.twimg.com/amplify_video/2127705976765808641/vid/avc1/720x1280/t9OiR_uRQ91dz_e2.mp4?tag=14 ，返回 HTTP 200 video/mp4，yt-dlp 跑该直链可以识别 | 有，且已完整下载 |

### 2.1 这个对照排除了什么、没有排除什么

**已排除（对链接 2 而言）：**

- “敏感”这个解释对链接 2 **不适用**：同一 yt-dlp、同一无登录态条件下，非敏感 X 视频能下。
- yt-dlp 版本问题对链接 2 **不成立**：2026.12.06 的 guest 身份就能下 X 视频。
- X 提取器整体坏了对链接 2 **不成立**：同一提取器、同一天、同一台电脑，链接 2 全程走通。

**没有排除（仍需在手机上验证）：**

- 链接 1 的失败最可能的差异点仍是**登录态**（见 §4 的 D1）：guest token 下的 GraphQL 对 `possibly_sensitive=true` 的推文不返回视频媒体；用户电脑上大概率用了 X 登录 Cookie（或 `--cookies` / `--cookies-from-browser`、或已登录浏览器里的其他工具）才下得了。这一点尚未拿到用户电脑端的命令来证实（待确认，见 §3）。
- **手机端如果连链接 2 也下不了，根因就不在 yt-dlp 版本、X 提取器或敏感标记，而在手机端应用管线本身，或手机上仍在跑旧包**（签名不一致导致第二轮根本没装上）。这正是 §7 第一步验收的设计依据。

### 2.2 两条链接在手机端的预期对照表（验收时用）

| 手机端结果 | 解读 |
|---|---|
| 链接 2 能下，链接 1 不能下 | 手机端管线基本通；链接 1 的差异就是登录态/敏感过滤，走 §6 的 Cookie 路径 |
| 链接 2 也不能下 | 与 yt-dlp 版本、敏感标记无关；查手机端管线（probe 入队、Error 状态、去重）或先确认安装包指纹——很可能仍在跑旧包 |
| 两条都“点了下载没反应”（无任务、无报错、无 Toast） | 入队链路问题，优先查 §4 的导航/入队假设，不是 X 提取器问题 |
| 链接 1 在手机上加了 X Cookie 后能下 | 登录态假说证实；把 Cookie 引导做成产品路径（见 §6 P2） |

## 3. 待确认的事实（按优先级，先确认再修）

### 3.1 必须先确认：用户手机上到底跑的是哪个包

按 `android_cloud_build_delivery/SKILL.md`：在确认之前，不要假设新代码已在运行。

1. 用户实际安装的 APK 文件名、大小、SHA-256（与交付记录比对：第二轮 arm64 `88,564,223` 字节、`20615ecc…ae244c`；第一轮 arm64 `66,540,190` 字节、`088332f1…46d356`）。
2. 安装方式：是直接覆盖安装（有没有出现“应用未安装”？），还是先卸载再装？**用户 21:15 的新反馈（刚装好时正常、下载后才坏）是一个重要反证**：如果是一直跑旧包（第一轮），抽屉等关闭动画的问题从一开始就该出现，而不是只在下载后出现；但这只是或然性证据，不能代替指纹确认——用户也可能刚装好时只点了不需要弹回守卫的页面。
3. 设置页 yt-dlp 版本：设置 → 通用下载设置 → “更新 yt-dlp”一行显示的版本。显示 `2026.12.06`（或更新的 nightly）才能证明第二轮包在跑；显示旧版则证明仍在跑旧包。
4. 设置 → 关于里的 versionName / versionCode（目前三轮都是 `0.1.0-alpha.1-debug` / `1000112`，**版本号本身区分不了三轮**，必须看证书指纹或 yt-dlp 版本）。

### 3.2 必须先确认：用户电脑上 yt-dlp 是怎么下到链接 1 的

1. 电脑端 `yt-dlp --version` 的确切版本号。
2. 电脑端实际跑的完整命令（原样）：有没有 `--cookies`、`--cookies-from-browser`、`--username`、`--password`、或用的是浏览器扩展 / 其他工具 / fxtwitter 链接？
3. 电脑端是否在浏览器里登录了 X？如果用的是 `--cookies-from-browser`，是哪个浏览器？
4. 链接 1 在电脑上是直接跑 `x.com/...` 链接成功的，还是跑了 fxtwitter / 直链 mp4 才成功的？

### 3.3 必须先确认：导航故障的精确现场

1. 点不动的是侧边栏哪几项（9 项都要逐项试：下载队列、下载历史、自定义命令、设置、通用设置、下载目录、Cookies、故障排除、关于），还是全部？
2. 点的是哪条下载路径：Configure 页直接点“下载”（预设），还是先“取格式”进 FormatPage 再点下载？两条路径留下的 `sheetState` 不同（`Configure` vs `Loading`），守卫只对前者触发。
3. 导航失败时抽屉是还开着（盖住新页面），还是已经关上了但页面没变？
4. 强制停止应用再重开（不下载），导航是否恢复？重开后不下载、只点侧边栏，是否一直正常？**这是区分 H1 的干净实验**：`sheetState` 是 ViewModel 内存态，进程重启即重置为 `InputUrl`；若重开后恢复、下载一次后又坏，H1（或任一下载残留态）基本坐实；若重开后仍然坏，则不是 `Configure` 粘住，查持久态（Room 任务、MMKV、服务）或旧包。
5. 下载失败的那条任务在下载页是什么状态：`Error`（带什么报错文案）、`Running` 卡住、还是根本没有任务出现？有没有出现 `tidedl_enqueue_failed` Toast？
6. logcat（见 §5 的命令与 tag）。

### 3.4 必须先确认：手机端 Cookie 现状

1. 设置 → Cookies（Cookie 档案）里有没有 `x` 的档案？`CookieVault.hasUsableCookies("x")` 是否为真？
2. 设置里的 Cookies 开关是否打开？`COOKIES` 偏好默认是 **false**（`PreferenceUtil.kt:211-220` 的 `BooleanPreferenceDefaults` 里没有 `COOKIES`，`getBoolean()` 缺省为 `false`，`:258-259`）。**即使档案已导入，开关没开，下载/probe 也不会传 `--cookies`**（`DownloadUtil.kt:120, 229, 250, 708` 都是 `if (preferences.cookies) leaseCookieFile(url)`）。
3. 用户有没有在内置 WebView 里登录过 x.com？（路径：侧边栏 → Cookies → 添加档案 → 内置 WebView 登录；关闭时 `CookiesViewModel.refreshFromWebView()` 用公开 `CookieManager.getInstance().getCookie(url)` 取回，加密进 vault，站点键为 `x`。也可以手动粘贴 Netscape 文本导入。）

## 4. 根因假设排序表

### 4.1 导航：“有 ripple 但不跳转”（下载后才出现）

| # | 假设 | 代码证据 | 证伪方法 |
|---|---|---|---|
| H1 ★最可能 | **`Configure` 状态粘住 + `AppEntry` 组合期弹回守卫**：预设下载后 `sheetState` 永久停在 `Configure`，此后每次重组都把非 HOME 导航弹回 HOME。导航执行了、立刻被撤销，用户只看到 ripple | `AppEntry.kt:99-103` 守卫（组合期调 `popBackStack(HOME)`）；`DownloadDialogViewModel.kt:155-156`（`Configure`）、`:417-418`（`hideDialog()` 不碰 `sheetState`）、`:279`（`downloadWithPreset` 以 `hideDialog()` 收尾）；`DownloadDialogV2.kt:761-762`（Configure 页“下载”直接发 `DownloadWithPreset`） | ① 强制停止重开（`sheetState` 重置为 `InputUrl`），不下载只点侧边栏应全通；② 下载一次（预设路径）后复现；③ logcat/导航栈快照：点侧边栏后目的地先变再瞬间回到 HOME。任一不符则降级 |
| H2 | **抽屉 `close()` 挂起，抽屉盖住已跳转的新页面**：第二轮改成先导航再后台关抽屉，但 `close()` 仍是挂起函数，要等主线程动画时钟；下载后主线程被进度重组拖住，`close()` 迟迟不返回，用户看到的仍是开着的抽屉 | `NavigationDrawer.kt:175-179`（`navigate()` 先调 `onNavigateToRoute`，再 `scope.launch { onDismissRequest() }`，`onDismissRequest = { drawerState.close() }`，`AppEntry.kt:122` 附近）；`DownloaderV2.kt:309-317` 进度回调无节流（见 H3） | 点侧边栏后看抽屉状态：若目的地已是新路由、抽屉仍开着 → H2；若目的地被弹回 HOME → H1。两者可共存，H3 是共同放大器 |
| H3 | **进度重组风暴（放大器）**：下载开始后每次进度 tick 都触发全量重组 + MMKV 备份 + Room 同步，主线程饱和，放大 H1/H2 | `DownloaderV2.kt:102-103, 107-135`（`snapshotFlow` + `encodeTaskListBackup` 全量 JSON 写 MMKV）；`TideDlSchedulerAdapter.kt:122-129, 553-575`（`snapshotFlow.collectLatest` → 每 tick `syncSealState` → `onProgress` 写 Room）；`DownloadPageV2.kt:378-386`（`derivedStateOf` 过滤 + 排序，读 `taskStateMap`） | 暂停/取消下载后导航是否立即恢复；无运行任务时导航是否全通；logcat 看 `TideDlStage1`/`TideDlDownload` 与帧耗时 |
| H4 | **`onNavigateToRoute` 空操作 /  stale `currentRoute`**：点的就是当前页（`currentRoute == it` 时直接跳过），或 `popUpTo(HOME)` 与嵌套设置图（`Route.SETTINGS` 图 vs `Route.SETTINGS_PAGE` 起始页）互相作用 | `AppEntry.kt:123-131`（`if (currentRoute != it)` + `popUpTo(Route.HOME)`）；`NavigationDrawer.kt:217`（设置项点的是 `Route.SETTINGS` 图路由，不是 `SETTINGS_PAGE`） | 逐项试 9 个项并记录当前页：若只有“当前页那一项”不动，其余都跳 → 是预期行为/局部问题，不是全局故障 |
| H5 | **底部弹窗残留**：`FormatPage` 下载后不关自己的 M2 弹窗、不重置 `selectionState`；`DownloadPageV2.kt:401` 的 `selectedTask == null` 是比较不是赋值，任务操作弹窗状态泄漏 | `DownloadDialogV2.kt:468-477`（`FormatPage` 包在 `TideDLModalBottomSheetM2Variant` 里，`LaunchedEffect(state) { sheetState.show() }`）；`FormatPage.kt:150-260`（下载动作只入队，不调 `onNavigateBack`）；`DownloadPageV2.kt:399-402` | 按返回键：弹窗关掉后导航是否恢复；检查下载后 `FormatPage` 是否还盖在 HOME 上 |
| H6 | **手机上仍在跑旧包**（签名不一致，第二轮根本没装上） | 第一轮证书 `8C365330…BED1D` vs 第二轮 `EC868458…8F413`，versionCode 同为 `1000112`；`FIXED_DEBUG_KEYSTORE_PREP.md` | `apksigner verify --print-certs` 比对指纹；设置页 yt-dlp 版本。**在指纹确认前不启动任何修复**。时间相关性（刚装好时正常）对 H6 不利，但不能代替指纹 |
| H7 | **前台服务绑定卡主线程**：运行任务数 0→>0 时 `App.startService()` 绑服务，`DownloadService.onBind()` 里同步 `startForeground()` | `DownloaderV2.kt:107-115`（运行数变化时启停服务）；`App.kt:265-275`（`bindService(BIND_AUTO_CREATE)`）；`DownloadService.kt:18-24`（`onBind` 里 `startForeground`） | 导航卡住是否只发生在服务刚启动/停止的瞬间；logcat 看 `ForegroundServiceStartNotAllowedException` / 超时 |

### 4.2 下载：X 链接下不了

| # | 假设 | 证据 | 证伪方法 |
|---|---|---|---|
| D1 ★链接 1 最可能 | **登录态差异，不是版本差异**：guest token 下 GraphQL 对 `possibly_sensitive=true` 的推文不返回视频媒体；用户电脑上大概率用了 X 登录 Cookie。手机端无 X Cookie（或开关没开），guest 身份 probe 直接报 `No video could be found` | 电脑同款二进制、无登录态也复现了链接 1 的失败（verbose：guest token + GraphQL JSON 已拿到，但无视频格式；legacy 404，syndication 429）；fxtwitter 证实该推文有视频且 `possibly_sensitive=true`；手机端 `DownloadUtil.kt:61-81` 无档案时静默按“未登录”继续，不给任何提示 | 电脑端用 `--cookies`（登录态）重跑链接 1 应成功；手机端导入 X Cookie + 打开 Cookies 开关后重跑链接 1 应成功；非敏感对照链接 2 在 guest 下应成功（已在电脑上证实，待在手机上证实） |
| D2 ★链接 2 若手机也失败 | **手机端应用管线或旧包**：对照实验已排除版本/提取器/敏感标记；若手机上链接 2 也下不了，查入队、probe、Error 状态或安装包指纹 | §2 对照表：同一 yt-dlp、同一 guest 身份，链接 2 在电脑上完整下载成功（3.7 MB） | 手机上跑链接 2：能下 → 管线通，问题只在链接 1 的登录态；不能下 → 按 §5 步骤 1–2 查管线/包，不再追 yt-dlp 版本 |
| D3 | **Cookie 机制存在但没生效**：档案已导入但 `COOKIES` 开关默认 false；或 `lease()` 返回 null 时只记日志、不提示用户 | `DownloadUtil.kt:120, 229, 250, 708`（`if (preferences.cookies)` 才租借）；`PreferenceUtil.kt:211-220`（`COOKIES` 不在默认 true 列表）；`TideDlCookieFiles.kt:lease()` 无档案返回 null；`DownloadUtil.kt:81` 只记 `Log.i`“无可用 Cookie 档案” | 检查设置里的 Cookies 开关 + 档案列表；logcat 搜 `无可用 Cookie 档案` / `TideDL Cookie 未注入`；开开关、导档案后重跑 |
| D4 | **probe 失败 → 任务直接 Error，去重又挡住重试**：`Task.fetchInfo()`（`DownloaderV2.kt:280-305`）probe 失败置 `Error(FetchInfo)` 并发错误通知；`enqueuePair` 去重命中已有的非终态任务时直接返回旧任务（`TideDlSchedulerAdapter.kt:141-160`），用户重试同一链接看起来“还是不行” | `DownloaderV2.kt:295-305`（`onFailure` → `Error` + `notifyError`）；`TideDlSchedulerAdapter.kt:146-150`（去重命中返回既有任务） | 看下载页任务状态是不是 `Error`、报错文案是不是 `No video could be found`；删掉旧任务再重试，看是否重新 probe |
| D5 | **无回落链路**：GraphQL 无视频时没有第二条路——syndication 429、legacy 404；应用也不会从 GraphQL JSON 的其他字段或 fxtwitter API 里抠 `video.twimg.com` 直链（`LinkRouter` 虽然把 `video.twimg.com` 的 mp4 直链归为 VIDEO，但应用从不生成这个 URL） | 父代理实测：legacy 404、syndication 429；`LinkRouter.kt` 直链媒体分类（`.mp4 → VIDEO`）；`TideDlBridge.buildPreview` 只在 probe 成功后才拆分 | 抓 `--dump-single-json` 原文，看 JSON 里是否还有 `entities/media`、`extended_entities` 字段：有 → 可做直链提取回落；没有 → 只能靠登录态或第三方镜像 |

## 5. 分步验证计划（先 logcat 再代码，先确认包再修）

**第 0 步——门禁（任何修复之前必须先过，不过就停下）：**

1. 确认安装包：让用户报设置页 yt-dlp 版本 + 安装方式（覆盖/卸载重装、有没有“应用未安装”）；本地用 `apksigner verify --print-certs` 核对已交付包的指纹（第二轮 `EC868458…8F413`）。指纹对不上 → 先卸载重装第二轮包，**不要开第三轮盲修**。
2. 确认电脑端：`yt-dlp --version` + 完整命令原样（有没有 `--cookies` / `--cookies-from-browser`）。

**第 1 步——验收（对照实验，手机端）：**

1. 在已确认是第二轮包的手机上，先跑**对照链接 2**（Meta，https://x.com/Meta/status/2104418965586116707?s=20）：应能识别并下载（电脑上 48.933 秒、3.7 MB）。这是第一步验收：**先确认安装包指纹/版本，再用这条 Meta 链接在手机上复现**。
2. 再跑链接 1（ywQ888Q）：记录任务状态与报错文案。
3. 结果按 §2.2 的对照表解读：链接 2 能下、链接 1 不能下 → 登录态问题；链接 2 也不能下 → 手机端管线/旧包问题。

**第 2 步——导航复现（带 logcat，不要只靠口述）：**

复现后立即抓：

```sh
adb logcat -d | grep -E "TideDlStage1|TideDlDownload|DownloaderV2|HomeEntry|AndroidRuntime|FATAL"
```

同时记录操作序列与时间点（精确到秒），例如：

1. 强制停止应用 → 重开 → 不下载，只点侧边栏 9 项，逐项记录是否跳转（H1 的干净对照）。
2. 粘贴任意链接 → Configure 页点“下载”（预设路径，不取格式）→ 再点侧边栏 9 项，逐项记录：抽屉是否关上、页面是否跳转、有没有瞬间回到 HOME。
3. 再走另一条路径复现：粘贴链接 → 取格式 → FormatPage 点下载 → 再点侧边栏（区分 `Configure` 粘住 vs `Loading`/`FormatPage` 残留）。
4. 暂停/取消下载中的任务后，导航是否立即恢复（区分 H3 进度风暴）。
5. 按返回键一次后，导航是否恢复（区分 H5 弹窗残留）。

logcat 里要找的关键信号：

- `TideDlStage1` 各阶段耗时（启动是否卡住）；
- `TideDlDownload` 入队/泵/V2 入队日志；
- `站点 x 无可用 Cookie 档案，本次下载不用 Cookie` / `TideDL Cookie 未注入`（D3）；
- `去重命中`（D4）；
- `AndroidRuntime` / `FATAL`（崩溃/主线程异常）；
- 导航本身：目前代码里没有导航目的地日志，**修复时应补一行**（点侧边栏时记 `currentRoute → target`、导航后记 `currentDestination`），否则 H1 与 H2 在 logcat 里无法区分——这是本轮诊断发现的日志缺口，不是根因。

**第 3 步——X 登录态对照（电脑端 + 手机端）：**

1. 电脑端：同一链接 1，分别用无 Cookie 和 `--cookies`（登录态）跑 `--dump-single-json --verbose`，对比 JSON 里有没有 `media` / `video_info` 字段；再用一个非敏感 X 视频链接做对照。
2. 手机端：导入 X Cookie（内置 WebView 登录 x.com，或粘贴 Netscape 文本）→ 打开 Cookies 开关 → 重跑链接 1；同时检查 `CookieVault.hasUsableCookies("x")` 的日志。
3. 抓 `--dump-single-json` 原文（或至少记下 probe 返回的 JSON 里 `possibly_sensitive` 与 `media` 字段的有无），判断 D5 的直链提取回落是否可行。

**第 4 步——代码复核（只在 logcat 指向某一假设后才深入）：**

- H1 坐实后：复核 `AppEntry.kt:99-103` 的守卫与 `hideDialog()` 的状态机，确认修复面（见 §6）。
- H2/H3 坐实后：复核 `drawerState.close()` 的挂起路径与进度节流点（见 §6）。
- D1/D3 坐实后：复核 Cookie 开关、租借、导入三处（见 §6）。

## 6. 修复路径（按假设分流，不要打包成一个大改动）

### 6.1 导航 H1（若证实）：修状态机 + 移走组合期副作用

- 最小修复：`hideDialog()` 里把 `sheetState` 重置为 `InputUrl`（或 `DownloadWithPreset` 成功后重置）；`AppEntry.kt:99-103` 的守卫从组合期移入 `LaunchedEffect(sheetState)`，或直接删掉——它本意是“配置弹窗打开时强制回 HOME”，但 `Configure` 状态在下载后永久残留，使守卫变成全局导航锁。
- 回归测试：预设下载一次后，9 个侧边栏项逐项可跳转；强制停止重开后同样可跳转；`sheetState` 在下载完成后不再是 `Configure`。
- 代价：小。风险：删守卫后，配置弹窗打开时若用户在非 HOME 页，弹窗的归属页会变——需确认弹窗只在 HOME 打开才合理，或把守卫改成只在弹窗**可见**（`sheetValue == Expanded`）时生效。

### 6.2 导航 H2/H3（若证实）：让抽屉关闭不依赖主线程动画时钟 + 给进度节流

- 抽屉：导航后用 `drawerState.snapTo(DrawerValue.Closed)`（无动画、立即关闭）或给 `close()` 加超时兜底；不要在导航后还让可见页面取决于动画完成。
- 进度：`DownloaderV2` 进度回调节流（例如 500ms 或进度变化 ≥1% 才写 `taskStateMap`）；`encodeTaskListBackup` 只在状态变迁（Idle→Running→Completed/Error）时写，不在每次进度 tick 写全量 JSON；`syncSealState` 的 `onProgress` 同样节流或只在进度变化 ≥1% 时写 Room。
- 代价：中。风险：节流后进度条更新变稀疏，需保证 0%/100% 与终态一定写到。

### 6.3 导航 H5（顺带）：修两个小 bug

- `DownloadPageV2.kt:401` 的 `selectedTask == null` 改为 `selectedTask = null`。
- `FormatPage` 下载后调 `onNavigateBack()` / 发 `Action.Reset`，把 `selectionState` 置回 `Idle`，关掉自己的 M2 弹窗。
- 代价：小。风险：低。

### 6.4 导航 H6（若证实是旧包）：先修交付流程，不修代码

- 按 `FIXED_DEBUG_KEYSTORE_PREP.md` 执行固定 debug 签名（需用户在 A/B 之间决定）：生成固定 `debug.keystore`、debug 独立签名配置、Alpha(0,1,0,1)→(0,1,0,2)、versionCode 1_000_110→1_000_120（arm64 1000112→1000122）、跑云端构建、用 `apksigner` 验指纹等于固定 keystore 指纹、`aapt` 验 versionCode 为 1000122。
- **首次仍需先卸载旧包再装**（签名变了）；固定签名只保证这一次之后的构建能直接覆盖安装。

### 6.5 X 下载 D1/D3（登录态路径，优先做产品引导，不先做镜像回落）

- **P1——用户侧（不用发版就能做）**：手机端导入 X Cookie + 打开 Cookies 开关（见 §3.4），重跑链接 1。路径：侧边栏 → Cookies → 添加档案 → 内置 WebView 登录 x.com（关闭时自动导入 vault，站点键 `x`）；或粘贴从电脑浏览器导出的 Netscape `cookies.txt`。注意：X 登录可能要过验证/二次验证；Cookie 会过期，需定期重登。
- **P2——代码（中）**：probe/下载报 `No video could be found` 且站点是 x/twitter 时，给出**定向提示**而不是通用报错：说明该推文可能是敏感内容、需要 X 登录态，并给一个直达 Cookie 档案页的按钮；同时在 logcat 里记下 GraphQL 是否返回了媒体字段。代价中、风险低。
- **P3——代码（中）**：在 `DownloadDialogViewModel` 的 `Error` 页加“用 Cookie 重试”：强制用已导入的 X Cookie 重新 probe（若档案不存在则跳到 Cookie 导入页）。代价中、风险低。
- **P4——代码（中大，列为备选，不优先）**：GraphQL 无视频时的回落链——先试 syndication（已知 429，需退避，不宜硬试）、再试 fxtwitter API 取 `video_info.variants` 直链、再按直链以 VIDEO 任务入队（`LinkRouter` 已把 `video.twimg.com` mp4 归为 VIDEO）。代价中大、风险中：第三方镜像服务的可用性与合规边界（它绕过了 X 对未登录用户的敏感内容过滤——该过滤是内容提示而非 DRM，但仍应把**登录态路径放在前面**，镜像只作最后兜底，且只对用户本来就能看的公开推文生效）。**先做 P1–P3，P4 等 D5 的 JSON 证据（GraphQL 原文里到底有没有媒体字段）出来后再定。**
- **P5——不做**：继续升 yt-dlp 版本。对照实验已证明 2026.12.06 的 guest 身份能下非敏感 X 视频，版本不是链接 2 的瓶颈；对链接 1，更新版本也不会补出登录态。

## 7. 验收标准（按顺序，全部用真机、已确认的包）

### 7.1 第一步验收（对照实验，最高优先级）

1. **先确认安装包指纹/版本**（`apksigner` 指纹 = 第二轮 `EC868458…8F413`，或设置页 yt-dlp 版本 = `2026.12.06`），**再用 Meta 对照链接在手机上复现**：https://x.com/Meta/status/2104418965586116707?s=20 。
2. 通过标准：该链接在手机上能识别并完整下载（电脑上 48.933 秒、3.7 MB 那个文件应能在手机下载目录里找到，可播放）。
3. 若这一步不通过：**停止**，按 §5 第 0 步查包/管线，不追 yt-dlp 版本、不开第三轮盲修。

### 7.2 导航验收

1. 全新安装已确认的包 → 不下载，只点侧边栏 9 项：每项 1 秒内跳转、抽屉关上。
2. 粘贴任意链接 → Configure 页点“下载”（预设路径）→ 再点侧边栏 9 项：每项 1 秒内跳转、抽屉关上；**下载中与下载完成后都要测**。
3. 再走取格式路径（Configure → 取格式 → FormatPage 点下载）→ 再点侧边栏 9 项：同上。
4. 强制停止重开 → 不下载点侧边栏：全通（H1 的对照）。
5. 链接 1（加 X Cookie 后）与链接 2：至少各有一次从点下载到文件落盘的完整成功。

### 7.3 X 下载验收

1. **无 Cookie**：链接 2（Meta）能下；链接 1 下不了时，应用给出定向提示（“该推文可能需要 X 登录态”+ 去 Cookie 页的入口），而不是通用报错或静默失败。
2. **有 X Cookie 且开关已开**：链接 1 能识别出格式并下载完成（或至少 `fetchInfo` 成功、任务进入 `Running` 并落盘）。
3. 对照链接 2 在有/无 Cookie 下都能下（证明 Cookie 路径没有把非敏感链接搞坏）。

### 7.4 发版门槛（不变）

- 上述验收全过，用户真机确认后，才发新 Release；此前只发 debug 测试包。
- 固定 debug 签名（§6.4）做完后，新包指纹须等于固定 keystore 指纹、versionCode 为 1000122，且**首次仍需卸载旧包再装**，之后才能覆盖安装。

## 8. 不做的事

- 不改任何代码（本轮只诊断规划）。
- 不推仓库、不触发云端构建、不发 Release。
- 不以“升 yt-dlp 版本”回应链接 1 的失败——对照实验已证明版本不是瓶颈。
- 不在指纹确认前开第三轮盲修；不把 `FIXED_DEBUG_KEYSTORE_PREP.md` 里的方案在用户点头前执行（A 进仓库 / B 放 Secret / 等重装结果，三选一）。
- 不把用户在聊天里给过的任何密码、Cookie 内容写进文档或报告；Cookie 只以“档案是否存在、开关是否打开”这种元信息记录。

## 附录：本轮查到的关键代码位置速查

| 位置 | 内容 |
|---|---|
| `app/src/main/java/com/tidedl/app/ui/page/AppEntry.kt:99-103` | `Configure` 时每次重组都 `popBackStack(HOME)`（组合期副作用） |
| `app/src/main/java/com/tidedl/app/ui/page/AppEntry.kt:123-131` | `onNavigateToRoute`：`currentRoute != it` 才导航，`popUpTo(HOME)` |
| `app/src/main/java/com/tidedl/app/ui/page/NavigationDrawer.kt:175-179` | 第二轮 `navigate()`：先导航、再后台 `drawerState.close()` |
| `app/src/main/java/com/tidedl/app/ui/page/downloadv2/configure/DownloadDialogViewModel.kt:155-156, 279, 417-418, 442-444` | `Configure` 的置位 / `DownloadWithPreset` / `hideDialog()` 只藏弹窗不重置状态 / `ShowSheet` 的置位 |
| `app/src/main/java/com/tidedl/app/ui/page/downloadv2/configure/DownloadDialogV2.kt:637-802` | `ConfigurePage`：“下载”直接发 `DownloadWithPreset` |
| `app/src/main/java/com/tidedl/app/ui/page/downloadv2/configure/FormatPage.kt:150-260` | `FormatPage` 下载只入队，不关自己的弹窗、不重置选择态 |
| `app/src/main/java/com/tidedl/app/ui/page/downloadv2/DownloadPageV2.kt:309-317, 399-402` | 底部弹窗 `LaunchedEffect(sheetValue)`；`selectedTask == null` 比较式 bug |
| `app/src/main/java/com/tidedl/app/download/DownloaderV2.kt:102-135, 309-317` | `snapshotFlow` + 全量 MMKV 备份 + 无节流的进度回调 |
| `app/src/main/java/com/tidedl/app/tidedl/TideDlSchedulerAdapter.kt:113-129, 553-575` | `snapshotFlow.collectLatest` → 每 tick `syncSealState` → `onProgress` 写 Room |
| `app/src/main/java/com/tidedl/app/util/DownloadUtil.kt:61-81, 120, 229, 250, 437-447, 708` | Cookie 租借（无档案静默走 guest）、`--cookies` 只在开关开时传 |
| `app/src/main/java/com/tidedl/app/util/PreferenceUtil.kt:211-220, 258-259, 439-442` | `COOKIES` 默认 false；全量任务列表 JSON 写 MMKV |
| `app/src/main/java/com/tidedl/app/tidedl/TideDlCookieFiles.kt` | vault 临时 `cookies.txt` 租借/覆写删除 |
| `app/src/main/java/com/tidedl/app/ui/page/settings/network/CookiesViewModel.kt:85-` | WebView 登录后用公开 `CookieManager` API 取回 Cookie 进 vault |
| `tidedl-core/src/main/kotlin/com/tidedl/core/router/SiteCatalog.kt:65-` | X 站点 `id="x"`，hosts `x.com / twitter.com / *.twitter.com / t.co`，`MIXED_POST` |
| `tidedl-core/src/main/kotlin/com/tidedl/core/router/LinkRouter.kt` | 直链 `.mp4 → VIDEO`（`video.twimg.com` 直链可被 yt-dlp 识别，但应用从不生成它） |
