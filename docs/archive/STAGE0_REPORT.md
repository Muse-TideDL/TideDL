# TideDL stage-0 外壳集成报告（STAGE0_REPORT）

日期：2026-12-09（CST）｜分支：main（`Muse-TideDL/TideDL`）
上游 Seal：只读副本未动（commit `5a4f5fb9`）｜本地 Gradle 未碰（仍结构性阻塞，以 GitHub Actions 为准）

## 结论

stage-0 最小闭环（预览 → 排队 → 下载 → 入库）已接通，云端构建通过。
tidedl-core 测试 **961/961 通过**；云端构建 **run 48318069819 成功**，
产物 `debug-apk`（417,454,678 字节）已确认存在（只查了 artifact 列表，未下载）。

阶段 1 准入仍为 **3/6**（条件 2、5、6 满足；1、3、4 只有纯 Kotlin 准备，未落地）——
stage-0 不改准入，见“还剩什么”。

## 闭环如何跑通

粘贴链接 → `DownloadDialogViewModel.showDialog` 先过 `LinkRouter` 路由并记日志
→ `fetchFormat`/`fetchPlaylist` probe 出 `VideoInfo` 后由 `TideDlBridge.buildPreview`
拼 `PreviewModel`（标题/封面/作者/时长/格式）与混合帖 `SplitPlan`；
图库/混合帖才多跑一次 `--dump-single-json` 取原文抽图，普通视频只用 `VideoInfo`
（避免重复大 dump）；路由不支持或任一步失败都回落纯 `VideoInfo`，不阻塞下载。
→ 格式页底部显示 TideDL 备注：建议保存路径、图片张数与大小预估、不完整提示、
混合帖拆分说明。
→ 点下载：预设路径走 `downloadWithPreset`（入队前 `checkEnqueueArgs` 生成参数、
做不变量校验、记日志，只对照不执行；命名建议只记日志），格式页走
`TaskFactory.createWithConfigurations` 直接入队 `DownloaderV2.enqueue`（并发 3，
即 Seal 原有并发）。
→ 执行、状态、进度、取消、落库全部留在 Seal：`DownloadUtil.downloadVideo` 执行
yt-dlp，完成后 `onFinishDownloading` → `insertInfo` 入库（MMKV `TASK_LIST` 备份
+ 下载历史）。tidedl-core 的 `QueueScheduler`/`TaskStore` 未注册、未调用。

Cookie（R2 禁令已落实）：登录态只走 `CookieVault`（Keystore AES/GCM 加密，
密文存 SharedPreferences）；下载前按站点租借临时 `cookies.txt`（try/finally，
执行完覆写删除），无可用档案时不传 `--cookies`，不回落明文。
`getCookieListFromDatabase` / `getCookiesContentFromDatabase` /
`List<Cookie>.toCookiesFileContent` 已删除；`App.onCreate` 删旧明文 `cookies.txt`。
WebView 登录页关闭时用公开 `CookieManager.getCookie(url)` 取回登录态进 vault，
不读 `app_webview/Default/Cookies`。

## 改了哪些文件（3 次提交）

- `aa0b8572` stage-0 主体（67 个文件，+9782/−460，含新 vendored 的 `tidedl-core/`）：
  - 新建 `app/src/main/java/com/junkfood/seal/tidedl/`：`TideDlBridge.kt`（路由/预览/
    参数对照/命名建议/站点键）、`AndroidKeyStoreCryptoProvider.kt`（AES/GCM）、
    `SharedPrefsCookieStore.kt`、`TideDlCookieFiles.kt`（租借/覆写删除）。
  - `tidedl-core/` 以 `:tidedl-core` 模块形式 vendored 进仓库（`settings.gradle.kts`、
    `app/build.gradle.kts` 加依赖）；源头仍是 `~/workspace/tidedl/tidedl-core/`。
    core 新增：`CookieVault.listAllProfiles()`、`SiteCatalog.findById()` /
    `loginUrlForSiteKey()`，及对应测试（LinkRouterTest +5，CookieStoreTest +5）。
  - `DownloadUtil.kt`：Cookie 全改 vault 租借（`downloadVideo`、
    `getPlaylistOrVideoInfo`、`fetchVideoInfoFromUrl`、两处自定义命令执行路径）；
    新 `enableCookies(cookieLease, userAgentString)`；新增
    `fetchVideoInfoJsonFromUrl`（返回 `--dump-single-json` 原文）。
  - `DownloadDialogViewModel.kt`：加 `tideDlBridge` 构造参数；`FormatSelection`
    扩展可选字段 `previewModel` / `suggestedOutputPath` / `splitPlan`。
  - `DownloadDialogV2.kt` / `FormatPage.kt`：`TideDlPreviewNotes` 最小展示；
    格式页入队记命名建议日志。
  - Cookie UI 全面 vault 化：`CookiesViewModel.kt` 重写（`cookiesFlow`、
    `refreshFromWebView`、`exportAllNetscape`、`clearAll`）；`CookieProfilesPage.kt`、
    `WebViewPage.kt`、`DownloadSettingsDialog.kt`、`DownloadDialogV2.kt`
    的 `AdditionalSettings` 改走 vault；删 `DownloadSettingsDialog` 的明文
    `LaunchedEffect`。
  - `App.kt`：Koin 注册 vault / `YtDlpEngine` / `TideDlCookieFiles` /
    `TideDlBridge`，把 `tideDlCookieFiles` 交给 `DownloadUtil`，删旧明文文件。
- `8022f3ba` 修复 `tidedl-core/build.gradle.kts`（in-repo 变体）：`kotlin("jvm")`
  去掉版本号（根构建已把 Kotlin 2.0.20 放上 classpath，带版本请求会被拒），
  `jvmToolchain(21)`。**该文件是 in-repo 变体，以后 rsync 同步 core 时必须排除
  `build.gradle.kts`**（本次失败就是 rsync 覆盖了之前的手动修改）。
- `59fa7c8d` 修复 `TideDlBridge` 的 `CONVERT_*` 导入：它们是
  `com.junkfood.seal.util` 包的顶层常量，不是 `PreferenceUtil` 的成员。

## 测试结果

- tidedl-core `./run_tests.sh`：**961/961 通过，0 失败**（902 基线 + 49 集成测试
  + 10 本次新增：`listAllProfiles` 5 项、`findById`/`loginUrlForSiteKey` 5 项）。
  运行环境：kotlinc 2.0.20 + JDK Temurin 21。
- 云端构建（`tidedl-debug.yml`，`assembleGenericDebug`）：
  - run `48316383839`（`aa0b8572`）**失败**：Gradle 配置阶段，
    `tidedl-core/build.gradle.kts` 第 5 行 `kotlin("jvm") version "2.0.21"`
    与 classpath 冲突（见 `8022f3ba`）。
  - run `48317082453`（`8022f3ba`）**失败**：`:app:compileGenericDebugKotlin`，
    `TideDlBridge.kt` 的 5 个 `PreferenceUtil.CONVERT_*` 导入无法解析（见 `59fa7c8d`）。
  - run `48318069819`（`59fa7c8d`）**成功**（约 5 分钟）：
    https://github.com/Muse-TideDL/TideDL/actions/runs/48318069819 ，
    artifact `debug-apk` 417,454,678 字节，未过期。只确认了 artifact 列表，未下载。
    （注意：此次 APK 仍以 Seal 原壳为主 + TideDL stage-0 接线；真正的 TideDL
    品牌/功能替换在后续阶段。）
- 未做：真机验证（无真机/模拟器接入）、UI 手工点测。

## 还剩什么

1. **stage-1 准入 1/3/4 的落地缺口（最大项）**：Room `TideDlDatabase` +
   `TaskDao` 真实落地、id 双向映射表进库、`enqueueFromBackup` 切换、
   取消路径端到端；目前只有纯 Kotlin 准备（`TaskIdMap`、`RoomSchema` 设计稿、
   `BackupRestoreGate`），未接 Seal。
2. **图片子任务无执行路径**：混合帖拆出的图片子任务只在 UI 上说明“暂不支持
   自动下载”，OkHttp 图片下载器未实现；视频子任务可正常走 yt-dlp。
3. **参数对照只覆盖预设路径**：`checkEnqueueArgs` 在 `downloadWithPreset`
   调用；格式页路径的实际参数由 `DownloadUtil.downloadVideo` 组装并已记日志，
   两边都可从日志对 diff，但格式页缺少自动化的不变量校验调用。
4. **真机验证**：需在真机/模拟器上走一遍粘贴 → 预览 → 下载 → 入库，
   并验证 Cookie 登录态下载（vault 租借路径）与无 Cookie 回落。
5. **Keystore/备份后续**：密钥轮换策略未定；`allowBackup="true"` 下 vault
   密文可能随备份恢复到新设备而无法解密（设计如此：安全但需重新登录），
   备份规则排除是 stage-1 跟进项；旧 Room `CookieProfile` 表仍留着未用，
   删除/迁移待 stage-1 定。
6. **小清理**：`TideDlPreviewNotes` 的中文文案目前是硬编码，stage-1 应抽进
   `strings.xml`；`WebViewPage.kt` 里残留未使用的 `cookieSet`；
   `FileUtil.getCookiesFile()` 仅剩 App 启动删旧文件一处引用。
7. gallery-dl 仍按既定决策延到 M2；名字、GPL-3.0、iOS 暂缓均未重开。
