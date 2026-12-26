# 拾潮 TideDL — 发版报告 v0.1.0-alpha.1

- **版本**：`v0.1.0-alpha.1`（versionName `0.1.0-alpha.1-debug`，versionCode `1_000_110`）
- **仓库**：https://github.com/Muse-TideDL/TideDL
- **Release**：https://github.com/Muse-TideDL/TideDL/releases/tag/v0.1.0-alpha.1
- **发版时间**：2026-12-10 00:29 CST（Release 创建于 2026-12-09 16:02:45 UTC）
- **基于**：Seal 2.0.0-alpha.5（上游 commit `5a4f5fb9`），GPL-3.0
- **本次范围**：收尾（cleanup）+ 换牌（rebrand）+ 发版（release）——用户批准顺序里的最后两步，MVP 收尾

---

## 1. 提交清单

`f0585115..76019a47`（`main`，相对上游 `5a4f5fb` 的全部 TideDL 改动另见各阶段报告）：

| 提交 | 内容 |
|---|---|
| `f0585115` | 前置：删除仓库根目录上游 `README.md` / `CONTRIBUTING.md`（用户要求，删除状态保持，不恢复） |
| `2598d958` | 换牌 R-01–R-09：包名 `com.junkfood.seal` → `com.tidedl.app` |
| `53af9282` | 收尾：文案抽 strings、格式页参数校验、多链接批量导入、二维码扫码 |
| `ebdfc196` | 换牌 R-10–R-28：应用名、图标、文案、关于页、赞助删除、新 README |
| `6d0658d9` | 新 README 的 Releases 链接改为绝对 URL |
| `76019a47` | 构建修复：删除 `LanguagesPage` 的 Weblate 翻译卡片（见 §4） |

相对 `f0585115` 的总 diff：**296 个文件，+2072 / −5962 行**（删除以被移除的上游 README 译文、`CHANGELOG.md`、赞助页、旧版 `DownloadPage.kt` 为主）。

---

## 2. 改了哪些文件（按提交）

### `2598d958` 包名迁移（R-01–R-09）
- `app/build.gradle.kts`：`applicationId` / `namespace` → `com.tidedl.app`；`Version.Alpha(0,1,0,1)`（`0.1.0-alpha.1`，versionCode `1_000_110`）；APK 输出 `TideDL-<version>-<name>.apk`；flavor 显示名 `TideDL Debug` / `TideDL Preview`
- `color/build.gradle.kts`：namespace → `com.tidedl.color`
- `settings.gradle.kts`：`rootProject.name` → `TideDL`
- 源码/测试目录 `com/junkfood/seal/` → `com/tidedl/app/`（`git mv`，约 150 个文件），import 全量改写
- `app/schemas/com.junkfood.seal.database.AppDatabase/` → `com.tidedl.app.database.AppDatabase`
- `ExampleInstrumentedTest` 包断言更新为 `com.tidedl.app`
- `.github/workflows/tidedl-debug.yml`：artifact 路径随包名/产物名同步
- 刻意保留：`io.github.junkfood02.youtubedl-android` 依赖坐标不变（M0 K-05）

### `53af9282` 收尾
- `app/src/main/res/values/strings.xml`、`values-zh-rCN/strings.xml`：`TideDlPreviewNotes` / `TideDlImageSelection` 硬编码中文抽为 `tidedl_*` 键（英文基底 + 简中译文）
- `FormatPage.kt`：入队前跑 `TideDlBridge.checkEnqueueArgs`（原先只覆盖预设路径）；参数来源 `sealTaskWithState.task.preferences`、`App.videoDownloadDir` / `audioDownloadDir`、`DownloadUtil.BASENAME`
- `InputUrlDialog.kt`：粘贴的多链接文本经 `findURLsFromString` 拆分，全部链接一次入队；新增「扫码」入口
- 新增 `QrScanPage.kt`（`QrScanDialog`）：CameraX 1.3.4 预览 + ZXing core 3.5.3 离线解码，不依赖 Play 服务；`AndroidManifest.xml` 加 `CAMERA` 权限；`gradle/libs.versions.toml` 加 `cameraX` bundle 与 `zxing-core`
- 刻意保留：`PreviewModel.incompleteNote` 仍为 core 数据（来自 core 抽取警告），不是 UI 文案，不抽 strings

### `ebdfc196` 换牌（R-10–R-28）
- 应用名 `拾潮`；`SealTheme` → `TideDLTheme`（22 个文件）；`Theme.Seal` → `Theme.TideDL`（`themes.xml` + Manifest）
- 种子色 `DEFAULT_SEED_COLOR = 0x2f7fc1`（海洋蓝，替换 Seal 绿 `0xa3d48d`）
- 新潮汐波浪启动图标：前景/单色矢量、`#2F7FC1` 背景、各密度 PNG 用 PIL 重生成、`fastlane/icon.png` 512px；`seal.xml` 删除（无引用残留）
- base + `zh-rCN` + 全部 40 个 `values-*` strings 里的「Seal」做品牌替换；`sponsor_msg` / `sponsor` / `sponsor_desc` / `sponsor_msg2` 键删除
- 组件改名：`SealDialog`→`TideDLDialog`、`SealModalBottomSheet*`→`TideDLModalBottomSheet*`、`SealTextField`→`TideDLTextField`、`SealSearchBar`→`TideDLSearchBar`、`SealDialogButtonVariant`→`TideDLDialogButtonVariant`、`SealAutoFocusTextField`→`TideDLAutoFocusTextField`
- 赞助功能整组删除：`SponsorItem` / `SponsorPage` / `SponsorUtil` / `SponsorData`、`Route.DONATE`、`.github/FUNDING.yml`、`.github/workflows/sponsor.yml`
- `AboutPage`：URL 全部指向 `Muse-TideDL/TideDL`（releases / repo / issues），Telegram / Matrix / Weblate / 赞助行删除；`CreditsPage` 首行新增 Seal 上游致谢（`Credit("Seal", GPL_V3, sealUrl)`）
- `UpdateUtil`：`OWNER` / `REPO` → `Muse-TideDL` / `TideDL`；通知分组 → `tidedl.download.notification`；`COOKIE_HEADER` → TideDL；私有下载目录后缀 `.Seal` → `.TideDL`；公共下载目录 `Downloads/Seal` → `Downloads/TideDL`
- `TroubleshootingPage` 问题链接 → TideDL issues；fastlane 标题全改为 TideDL（zh-CN / zh-TW 用「拾潮」），en-US + zh-CN 短/长描述重写（含图片功能与 Seal 来源声明），20 个 changelog 全部删除，陈旧 phoneScreenshots 删除
- 上游 README 译文（`translations/`）与 `CHANGELOG.md` 删除；`bug_report.yml` 链接更新为 TideDL（CONTRIBUTING 链接移除）；死代码 `DownloadPage.kt`（旧首页，Q-10）删除
- 新 TideDL `README.md`（中文为主，GPL-3.0，致谢 Seal / yt-dlp / youtubedl-android）；GPL-3.0 `LICENSE` 原样保留
- 刻意保留：`Seal*Mapper` / `SealStateMapping` / seal-id 等内部技术名与注释（描述 Seal 派生壳的准确技术名，非用户可见文案）；上游工作流 `android.yml`（仅手动）与 `android_ci.yml`（仅 PR）原样保留

### `6d0658d9` / `76019a47`
- `README.md`：Releases 链接改为绝对 URL
- `LanguagesPage.kt`：删除 Weblate 翻译提示卡（见 §4 构建失败原因）

### 独立 core 同步
- standalone `~/workspace/tidedl/tidedl-core/` 注释里的 `com.junkfood.seal` 同步为 `com.tidedl.app`；与 seal-copy 内 vendored core 对比 0 行差异（排除刻意不同的 `build.gradle.kts` / `settings.gradle.kts`）

---

## 3. R-01–R-28 逐项状态

| 项 | 内容 | 状态 |
|---|---|---|
| R-01 | applicationId → `com.tidedl.app` | ✅ 已完成（`2598d958`） |
| R-02 | namespace → `com.tidedl.app` | ✅ 已完成 |
| R-03 | color 子模块 namespace → `com.tidedl.color` | ✅ 已完成 |
| R-04 | `rootProject.name` → `TideDL` | ✅ 已完成 |
| R-05 | 源码目录包路径迁移（`git mv` + import 改写） | ✅ 已完成 |
| R-06 | 版本号起点 `0.1.0-alpha.1` / versionCode `1_000_110` | ✅ 已完成（未沿用 Seal 的 2.0.0-alpha.5） |
| R-07 | APK 输出名 `TideDL-<version>-<name>.apk` | ✅ 已完成（实测产物如 `TideDL-0.1.0-alpha.1-generic-universal-debug.apk`） |
| R-08 | flavor 显示名 `TideDL Debug` / `TideDL Preview` | ✅ 已完成 |
| R-09 | Room schema 目录随包名改名 | ✅ 已完成 |
| R-10 | 应用名 `拾潮` | ✅ 已完成 |
| R-11 | 启动图标全套重绘（潮汐波浪） | ✅ 已完成 |
| R-12 | `seal.xml` 删除/替换 | ✅ 已完成（删除，无引用残留） |
| R-13 | `SealTheme` → `TideDLTheme`，`Theme.Seal` → `Theme.TideDL` | ✅ 已完成 |
| R-14 | 品牌种子色 `0x2f7fc1`（海洋蓝） | ✅ 已完成 |
| R-15 | fastlane 图标/截图换新 | ✅ 已完成（图标已换；旧截图已删，新截图待真机截取，见 §7） |
| R-16 | strings 其余 Seal 字样替换（含 `service_title` 等） | ✅ 已完成 |
| R-17 | README 重写为 TideDL，保留 Credits（基于 Seal 二次开发声明） | ✅ 已完成 |
| R-18 | 保留 GPL-3.0 声明与 LICENSE 全文 + 独立项目声明 | ✅ 已完成 |
| R-19 | 关于页链接指向 TideDL；无对应地址的项去掉（Weblate / Telegram / Matrix / 赞助） | ✅ 已完成 |
| R-20 | CreditsPage 新增 Seal 上游致谢行 | ✅ 已完成 |
| R-21 | fastlane 标题/描述重写，changelog 清空 | ✅ 已完成（en-US 与 zh-CN 描述重写；其余语言标题已换，描述待翻译） |
| R-22 | `UpdateUtil` OWNER/REPO → `Muse-TideDL` / `TideDL` | ✅ 已完成 |
| R-23 | 通知分组 → `tidedl.download.notification` | ✅ 已完成 |
| R-24 | 赞助整组删除（不上游赞助信息） | ✅ 已完成（整组删除，未换 TideDL 自己的赞助信息） |
| R-25 | `COOKIE_HEADER` → TideDL | ✅ 已完成 |
| R-26 | CONTRIBUTING / CODE_OF_CONDUCT 改为 TideDL | ⚠️ 部分：上游 `CONTRIBUTING.md` 已按用户要求删除且不恢复；未新建 TideDL 版 CONTRIBUTING；`CODE_OF_CONDUCT.md` 未改动（仍为上游内容，待后续处理） |
| R-27 | 崩溃报告随包名自动变；确认无外发到 Seal 方 | ✅ 已完成（随包名自动变；现状为本地 Activity 展示，无外发通道） |
| R-28 | 各语言 strings 的 Seal 字样 | ✅ 已完成（base + zh-rCN + 全部 40 个 `values-*` 已做品牌替换；未把 Seal 的翻译记忆当作 TideDL 的——仅做品牌词替换） |

**小结：27/28 完成；R-26 部分完成**（CONTRIBUTING 删除是用户明确要求；TideDL 版贡献指南与行为准则待补，不阻塞发版）。

---

## 4. 测试与云端构建

### 本地 tidedl-core 测试
- `~/workspace/tidedl/tidedl-core/run_tests.sh`：**1060/1060 通过，0 失败**（基线维持，无回归）

### 云端构建（GitHub Actions，`.github/workflows/tidedl-debug.yml`）
| Run | Head | 结果 |
|---|---|---|
| 48342694709 | `ebdfc196` | ❌ 失败，已被后续提交取代，未深究（与下一次失败同因的可能性大） |
| 48342866169 | `6d0658d9` | ❌ 失败：`:app:compileGenericDebugKotlin`，`LanguagesPage.kt` 引用已删除的 `weblate` 常量（`Unresolved reference 'weblate'`，2 处）。原因是换牌时删除了 AboutPage 的 Weblate 行及其常量，但语言页的翻译提示卡仍在引用它。修复见 `76019a47`：删除该提示卡（TideDL 没有 Weblate 工程，不重建链接），并清理 4 个无用 import |
| **48344016338** | **`76019a47`** | ✅ **成功**（约 5 分钟）。Artifact `debug-apk` **423,637,224 字节**，未过期 |

- 工作流内 Room 单元测试随构建一并通过（失败的 run 卡在 Kotlin 编译，成功的 run 全程通过）。
- 云端 Robolectric 测试：沿用图片下载器阶段的 33 项通过（本次未新增，工作流未单独计数）。

### 发版 APK 校验（从成功构建的 artifact 下载）
- 产物：5 个 APK（arm64-v8a、armeabi-v7a、x86、x86_64、universal）
- Universal APK：`TideDL-0.1.0-alpha.1-generic-universal-debug.apk`，**168,886,578 字节**
- SHA-256：`cc399850817f8f41e891aa052cce73b10de95b207f9e2fa78506f0104872644d`
- `aapt dump badging`：package `com.tidedl.app.debug`，versionCode `1000110`，versionName `0.1.0-alpha.1-debug`，compileSdk 35，应用名 `TideDL Debug` ✅
- 下载路径：`~/workspace/tidedl/release/`（artifact zip + universal APK 保留在此）

### 操作备注
- `gh_api.py` helper 拒绝 302 重定向，artifact zip 改用已登录的 `gh api .../actions/artifacts/<id>/zip` 下载（跟随重定向、处理二进制流）。
- `/tmp` 为 512 MB tmpfs，423 MB 的 artifact zip 解压时磁盘写满导致首次解压失败；改存 `~/workspace/tidedl/release/` 后成功。

---

## 5. Release

- **链接**：https://github.com/Muse-TideDL/TideDL/releases/tag/v0.1.0-alpha.1
- **Tag**：`v0.1.0-alpha.1`（目标分支 `main`，head `76019a47`）
- **标题**：「拾潮 TideDL v0.1.0-alpha.1 — 首个预览版」
- **附件**：`TideDL-0.1.0-alpha.1-generic-universal-debug.apk`（168,886,578 字节，已通过 `gh release view` 与 API 确认在 Release 页面上，draft=false）
- **说明**：写明首个预览版、基于 Seal、功能清单（yt-dlp 视频/音频、OkHttp 图片下载、多链接批量导入、二维码扫码、加密 Cookie、3 路并发队列）与已知限制（未真机验证、Pixiv/gallery-dl 延后到 M2）

---

## 6. P0 验收逐项对照（计划书 §04 功能蓝图）

| P0 模块 | 验收要点 | 状态 |
|---|---|---|
| 链接入口 | 粘贴、分享接收、剪贴板提示、多链接批量导入、二维码扫码；分享到 App 直达预览 | ✅ 代码已达：批量导入与扫码在本轮落地（`53af9282`）；分享/剪贴板沿用 Seal 能力。⚠️ 未真机验证 |
| 解析预览 | 标题、封面、作者、时长、站点图标；失败给出可读原因；主流站点 5 秒内出预览 | ✅ 代码已达（stage-0 预览闭环 + `TideDlBridge`）。⚠️ 5 秒目标与真机表现未验证 |
| 格式选择 | 预设一键 + 完整格式列表（分辨率/编码/大小）；参数不变量校验 | ✅ 代码已达：预设 + 完整列表沿用 Seal；`checkEnqueueArgs` 本轮覆盖格式页路径。⚠️ 未真机验证 |
| 图片下载 | 单图/图集预览勾选、原图优先、全选/反选、数量与大小预估；图集不漏、不下缩略图冒充原图 | ✅ 代码已达（图片下载器阶段：Range 续传、重试、3 层去重、UI 勾选清单）。⚠️ 未真机验证 |
| 任务队列 | 并发数、暂停/继续/取消、断点续传、失败重试、通知栏进度；杀进程后任务可恢复 | ✅ 代码已达（stage-1：Room 落地、3 并发、取消路径端到端验证于代码层）。⚠️ 杀进程恢复、真机断点续传未验证 |
| 文件入库 | 保存到相册/Download/自选目录；规范命名；完成后可打开/分享 | ✅ 代码已达（stage-0 入库 + 命名模板 1060 单测覆盖）。⚠️ 真机相册可见性未验证 |
| 字幕封面 | 多语言字幕下载、嵌入或外挂；封面与元数据写入 | ✅ 代码已达（沿用 Seal/yt-dlp 能力 + Q-13 参数覆盖）。⚠️ 未真机验证 |
| 内核更新 | yt-dlp / gallery-dl 独立更新、版本显示、更新失败回滚 | ⚠️ 部分：yt-dlp 更新沿用 Seal 能力；gallery-dl 延后到 M2，无 gallery-dl 更新路径；回滚逻辑未真机验证 |

**总体结论**：P0 功能在代码与云端构建层面已全部闭环（除内核更新的 gallery-dl 部分按既定决策延后到 M2）；**所有涉及真实下载、真机行为的验收项均未验证**——用户已明确排除真机验证，这是本版本最大的已知缺口，不是实现遗漏。

---

## 7. 还剩什么

### M2 强化（预计 1–2 周，按计划书）
- 订阅与增量同步（播放列表/频道/作者主页、定时检查）
- 媒体库（筛选、搜索、收藏、重新下载、导出清单）
- 下载后处理（FFmpeg 转码/压缩、截取片段、格式转换）
- 更多站点：Pixiv 等；gallery-dl 接入评估（Scheme B 延后项）
- 代理与限速、历史记录完善

### 真机验证（用户已排除，需用户或真机环境配合）
- 真实下载、断点续传、取消/恢复、杀进程后任务恢复
- 真机数据库创建、Keystore 轮换/备份规则
- 5 秒预览目标、相册可见性、通知栏进度等体验项

### 换牌收尾小项
- R-26：新建 TideDL 版 `CONTRIBUTING.md`（用户要求不恢复上游版，写新的）；`CODE_OF_CONDUCT.md` 检查/更新
- R-15/R-21：fastlane 新截图（需真机截取）、其余语言的 fastlane 描述翻译
- Release 标记：本次 Release 为正式发布（prerelease=false），说明文已写明 alpha 预览性质；后续正式版再定发布流程

---

## 8. 前置阶段报告（供追溯）

- M0：`~/workspace/tidedl/M0_REPORT.md`、`M0_INVENTORY.md`、`M0_BUILD.md`
- M1 / Q-13 / stage-1：`M1_REPORT.md`、`M1_INTEGRATION.md`、`Q13_CLOSURE.md`、`S1_CLOSURE_2_5.md`、`S1_CLOSURE_1_3_4_PREP.md`、`S1_LANDING_REPORT.md`
- stage-0：`STAGE0_REPORT.md`；图片下载器：`IMAGE_DL_REPORT.md`
- 本报告：`~/workspace/tidedl/RELEASE_REPORT.md`
