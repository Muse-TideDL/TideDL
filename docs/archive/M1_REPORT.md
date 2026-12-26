# TideDL M1 报告（P0 闭环，不依赖 Gradle 构建的部分）

- 日期：2026-12-07
- 计划书：`~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`（M1 为第 2–5 周，P0 闭环）
- 前置：M0 报告 `M0_REPORT.md`、盘点 `M0_INVENTORY.md`、gallery-dl 决策 `M0_GALLERYDL.md`（方案 B）、构建 `M0_BUILD.md`
- 状态：**M1 中不依赖 Gradle assembleDebug 的部分已完成；构建验证、真机验证、UI 接壳仍阻塞/未做。** 上游 `upstream-seal/` 只读未改动，未新建正式仓库/fork，未发布，未上传账号/Cookie/密钥。

## 1. 结论一览

| 项 | 结论 |
|---|---|
| 原生图片提取器（方案 B §5.2） | ✅ 完成，见第 2 节 |
| 预览与混合帖子拆分补齐 | ✅ 完成，见第 3 节 |
| 加密 Cookie 存储抽象（R2） | ✅ 完成，见第 4 节 |
| R1 任务模型渐进式集成决策 | ✅ 完成，见第 5 节（`M1_INTEGRATION.md`，238 行） |
| tidedl-core 测试 | ✅ **523/523 通过，0 失败**（M0 基线 325；新增 198：图片 127 + Cookie 71），kotlinc 2.0.20 + JDK 21 跑通 |
| Gradle assembleDebug / APK | ⛔ 仍阻塞（本机 Java 回环 TCP 被拦，5 次失败 + 4 次复测均未通），见第 7 节 |
| 真机验证 | ⛔ 未做 |
| UI 接壳（Compose 界面） | ⛔ 未做 |

## 2. 原生图片提取器（方案 B）

新模块 `tidedl-core/src/main/kotlin/com/tidedl/core/image/`（纯 Kotlin 标准库，零第三方依赖）：

| 文件 | 内容 |
|---|---|
| `JsonParser.kt` | 最小 JSON 解析器（对象/数组/字符串/数字/布尔/null），供解析 yt-dlp `--dump-json` |
| `ImageItem.kt` | 图片模型：url、宽高、扩展名、`isOriginal`、selected（默认 true）、站点；`resolutionLabel`（如 `1200×900`）、`qualityLabel`（原图/缩略图） |
| `NativeImageExtractor.kt` | 核心：解析 thumbnails；X `pbs.twimg.com` 的 `name=<size>` 改写为 `name=orig`（扩展名跟随 `format` 参数）；同图多尺寸去重保留最大分辨率；直链判定（后缀 jpg/jpeg/png/webp/gif/avif 或 Content-Type `image/` 开头）；`buildDownloadRequests()`（文件名 `001.jpg`、去重键 `站点/帖子ID/序号`） |
| `NativeImageEngine.kt` | 原生图片引擎骨架（`EngineId.NATIVE_IMAGE`）；`supports`/`version`（`builtin`，随 App 发版）已实现，probe/download 为 TODO（壳工程接 OkHttp） |
| `M1GallerySupport.kt` | M2 延期站点策略 + `UnsupportedGalleryNotice`（message、copyableUrl、actionLabel=“复制链接”） |

验收（对照 M0_GALLERYDL.md §5.4，测试用手写样例 JSON，**不等同真机验证**）：

| 验收项 | 结果 |
|---|---|
| X 纯图片推文（4 图） | ✅ 4 张全部 `name=orig`、扩展名跟随 format、序号 0–3 |
| X 混合帖（2 图 + 1 视频） | ✅ 拆成 2 个子任务共享 groupId，图片→NATIVE_IMAGE、视频→YTDLP；图片失败重试不影响视频 |
| Instagram 公开单图/轮播 | ✅ 尽力提取；3 张 + `playlist_count=8` → `isIncomplete=true`，提示“仅能预览 8 张中的 3 张”；thumbnails 一律标“缩略图” |
| 直链图片 | ✅ 6 种后缀 + Content-Type 判定；直链即原图；非图片直链返回 null |
| Pixiv 作者主页/作品链接 | ✅ 返回 Deferred，文案“该站点图集将于 M2 支持”，可复制链接；DeviantArt、ArtStation、Danbooru、MangaDex、Reddit 图集同样走延期分支；`i.redd.it` 直链不受限 |
| 缩略图不得标为原图 | ✅ 原图判定只认 `name=orig` 或直链；其余标“缩略图” |
| 无视频无图 | ✅ X/Instagram 各报可读错误；损坏 JSON 返回可读失败不抛异常 |

## 3. 预览与混合帖子拆分补齐

- 新模块 `tidedl-core/src/main/kotlin/com/tidedl/core/preview/PreviewModel.kt`：标题/封面/作者/站点、视频格式列表、图片网格勾选、全选/反选/单张切换、数量与大小预估（未知时显示“大小未知”，不伪造数字）、`incompleteNote`（不完整提示不得隐藏）。
- `engine/MixedPostSplitter.kt`：按方案 B 改为视频子任务→yt-dlp、图片子任务→原生图片提取器；子任务共享 `groupId`，任务页显示为一组，单项可单独重试。`GalleryDlEngine` 只留 M2 接口骨架，`supports()` 在 M1 一律返回 false，不声称支持任何链接。
- `engine/Engine.kt`：`EngineId` 新增 `NATIVE_IMAGE`；`queue/QueueScheduler.kt` 的 `engineFor` 增加可选 `nativeImage` 参数，未传入返回 null，不静默走 gallery-dl。
- `router/` 未改动（LinkRouterTest 214/214 全部通过）；延期站点由 `M1GallerySupport.check(route)` 在路由后判定。
- `test/.../engine/EngineArgsTest.kt`：4 处旧断言按方案 B 更新；`TestMain.kt` 注册 2 个新套件；`tidedl-core/README.md` 按方案 B 更新。

## 4. 加密 Cookie 存储抽象（R2，先于 --cookies 落地）

新模块 `tidedl-core/src/main/kotlin/com/tidedl/core/cookie/`（8 文件，纯 Kotlin 标准库）：

| 文件 | 内容 |
|---|---|
| `CookieProfile.kt` | `CookieProfile` 只存密文（`ciphertextBase64` + `ivBase64` + `keyAlias` 引用），**无任何明文字段**；`siteKey` 隔离键、创建时间、过期、清除标记 |
| `CryptoProvider.kt` | `CryptoProvider`（encrypt/decrypt，AAD 参数）+ `TestOnlyXorCryptoProvider`（明确标注测试占位、禁止生产）；文件头有 **Keystore 落地 7 步清单**（AES/GCM 256 位、密钥永不导出、每次加密换新 12 字节 IV、AAD=siteKey、应用卸载密钥失效属预期、密钥轮换与 `KeyPermanentlyInvalidatedException` 处理、备份排除） |
| `CookieCodec.kt` | Cookie 列表 ↔ 字节编解码（百分号转义，格式损坏抛异常不返回脏数据；仅内存用） |
| `CookieStore.kt` | `CookieStore` 接口（save/load/listBySite/listAll/delete/clearSite/clearAll）+ `InMemoryCookieStore`（测试用）；文件头有 **Room 集成 5 步清单**（独立 `TideDlDatabase`，不并入 Seal 明文表；旧明文数据新版首次启动删除、不做“加密迁移”） |
| `CookieVault.kt` | 唯一出入口：`importCookies`（同站重复导入覆盖旧档）、`loadCookies`（跳过已清除/过期档案）、`exportNetscape`、`withTemporaryCookieFile`（写临时文件→交给 yt-dlp→`finally` 里删除，失败也删；无 Cookie 时抛异常不生成空文件）、`safeDescription`（脱敏日志） |
| `NetscapeCookieFile.kt` | Netscape 格式渲染（每行恰好 7 个制表符字段；会话 Cookie 过期写 0；只渲染文本不写文件） |
| `CookieSecurityRules.kt` | **5 条禁令**：禁明文存储、禁读 WebView 私有 SQLite、禁存账号密码、禁 Cookie 进日志/崩溃报告、临时文件用后必删 |
| `Base64Util.kt` | 最小纯 Kotlin Base64（不用 `java.util.Base64`，保住纯标准库定位） |

`YtDlpEngine.buildCommandArgs` 新增 `cookieFilePath: String? = null` 参数；只传 `cookieProfileId` 不传路径时抛 `IllegalArgumentException`（**拒绝默认明文 `cacheDir/cookies.txt` 与旧占位符**）；传路径时才拼 `--cookies <临时路径>`。`GalleryDlEngine.buildCommandArgs` 的 `--cookies` 仍是旧占位符——未动，因 gallery-dl 按方案 B 冻结，M2 接入时照同款改法（已记入 README TODO 表）。

测试 `CookieStoreTest` 71 项：站点隔离、保存/读取/删除/按站清除/一键清除、密文≠明文、Netscape 格式、`--cookies` 对接、临时文件生命周期（含 block 抛异常仍删除）、脱敏日志、过期档案不可用、同站重复导入覆盖。

## 5. R1 任务模型：渐进式集成决策

文件：`~/workspace/tidedl/M1_INTEGRATION.md`（238 行，未改任何代码）。核心决策：

- **阶段 0（M1 前期）**：`YtDlpEngine` 只当参数生成器，下载执行、状态、进度、取消、持久化全部仍走 Seal `DownloaderV2`；tidedl-core 不驱动下载、不写 Room——单一进度源、单一取消路径。
- **阶段 1**：`TaskStore` 接新建独立 `TideDlDatabase`、`QueueScheduler` 接管入队/调度语义，执行仍委托 `DownloaderV2`（适配器模式），UI 只读 Room；6 态↔7 态映射为返回 `Result` 的纯函数，非法映射报错而非静默；并发数定为 3（与 Seal 现状一致）。
- **阶段 2（M2 前）**：替换式收敛——legacy 自定义命令归属落定、MMKV 整表备份退役、Room 为唯一去重/恢复源；六条准入全部满足后方可删旧模型，且删动作独立版本、可回滚。

核实发现：Seal `DownloadState` 实测为 **7 个子类**（M0_INVENTORY.md 写“8 态”，以实测为准）；Seal **没有 Paused 态**——阶段 1 用“取消执行 + Room 记 PAUSED + 续传靠 `.part`”处理，读回 V2 的 `Canceled` 时须先查 Room 的 PAUSED 标记。三套 id 语法天然不重叠，新任务 id 统一用 `DownloadTask.generateId()`，映射表为唯一事实来源。阶段 0 的显式限制：`buildCommandArgs` 有 Q-13 缺口（`-S`、`--concurrent-fragments`、aria2c、`--download-archive` 等未覆盖），不得替换 `DownloadUtil.downloadVideo` 的参数组装，缺口闭合是进入阶段 1 的准入条件。

仍待定：Q-13（`buildCommandArgs` 未覆盖参数）、Q-12（构建验证）、Q-08（跨应用旧 Seal 数据迁移方案未定）；3 处标注“未核实”（legacy `Downloader` 并发控制、其 `mutableTaskList` 与 V2 `execute()` 的状态同步、自定义命令任务的重启恢复），阶段 1 开始前逐行核实。

## 6. 测试结果（本次协调员独立复跑）

命令：`cd ~/workspace/tidedl/tidedl-core && ./run_tests.sh`（kotlinc 2.0.20 + JDK 21）

| 套件 | 通过/总数 |
|---|---|
| LinkRouterTest | 214/214 |
| NamingTemplateTest | 21/21 |
| TaskStateMachineTest | 37/37 |
| EngineArgsTest | 35/35 |
| KernelUpdaterTest | 18/18 |
| CookieStoreTest（新增） | 71/71 |
| NativeImageExtractorTest（新增） | 91/91 |
| PreviewModelTest（新增） | 36/36 |
| **合计** | **523/523，0 失败** |

过程说明：并行期间曾出现一次全量测试编译失败（图片模块在途的语法错误，属并行写入的中间态），各模块先隔离验证、落定后全量重跑通过；最终 523/523 由协调员独立复跑确认。

## 7. P0 checklist 状态

| P0 项（计划书第 4 章） | 状态 |
|---|---|
| 链接入口（粘贴/分享/剪贴板/批量导入） | 🟡 路由层完成；UI 接壳未做 |
| 解析预览 | 🟡 预览模型 + 图片网格完成；真实 probe 接 youtubedl-android 待壳工程做 |
| 格式选择 | 🟡 参数映射完成；UI 未做 |
| 图片下载（方案 B） | 🟡 提取器 + 引擎骨架完成；OkHttp 真实下载待壳工程做 |
| 任务队列 | 🟡 模型 + 调度器 + 渐进式集成决策完成；Room 落地与接壳待做 |
| 文件入库 | 🟡 命名模板完成；MediaStore/SAF 接壳待做 |
| 字幕封面 | 🟡 参数映射完成；真实执行待接壳 |
| 内核更新 | 🟡 接口 + 版本比较完成；真实下载/校验/回滚待做 |
| Cookie 加密存储抽象 | ✅ 完成；Keystore 真实实现待壳工程做 |
| 代码盘点 / 重命名清单 | ✅ M0 已完成（`M0_INVENTORY.md`） |
| 构建验证（assembleDebug） | ⛔ 阻塞：本机 Java 回环 TCP 被拦，5 次失败 + 00:24/00:28/00:31/00:34 四次复测均未通；APK 未产出；不是 Seal 代码问题，构建是否通过仍未知 |
| 真机跑通下载闭环 | ⛔ 未开始（依赖构建验证） |

## 8. 未做 / 阻塞项

1. **Gradle assembleDebug**：本机沙箱 `other_tcp` 拦截 JVM 回环 TCP，Gradle 守护进程无法握手。需用户把 `other_tcp` 改为 Ask 并重启会话后重验，或在有正常 Java TCP 权限的开发机上构建。勿在本机反复重试。
2. **真机验证**：`name=orig` 在当前 X 策略下是否有效、Instagram thumbnails 字段完整度、X/Instagram 混合帖端到端下载，均待真机。
3. **UI 接壳**：首页粘贴、预览页、任务页、媒体库、设置页均未做；接壳按 `M1_INTEGRATION.md` 阶段 0 执行（先只用 `YtDlpEngine` 作参数生成器）。
4. **壳工程 TODO**：`NativeImageEngine.probe/download` 接 OkHttp、`YtDlpEngine` 真实执行接 youtubedl-android、`TaskStore` 接 Room、Keystore `CryptoProvider` 真实实现、WebView 登录改走 `CookieManager` 公开 API、Q-13 参数缺口闭合。
5. **gallery-dl**：按方案 B 冻结在 M1，M2 重返须满足三道门槛（许可证书面结论、真机 fork 原型、自研更新器），见 `M0_GALLERYDL.md` §7。

## 9. 下一步（按优先级）

1. 解决构建环境（用户操作：`other_tcp` → Ask + 重启会话，或换开发机），重跑 assembleDebug 并补 APK 体积。
2. 按阶段 0 接壳：tidedl-core 接入 Seal 壳，先跑通预览 → 入队 → 下载 → 入库的最小闭环（真机）。
3. 闭合 Q-13 参数缺口，进入阶段 1（Room + 调度器接管）。
4. M1 完成前不发布、不上架。

## 附：文件位置

- 本报告：`~/workspace/tidedl/M1_REPORT.md`
- 集成决策：`~/workspace/tidedl/M1_INTEGRATION.md`
- 核心模块：`~/workspace/tidedl/tidedl-core/`（新增 `image/`、`preview/`、`cookie/` 三个模块）
- M0 报告：`~/workspace/tidedl/M0_REPORT.md`、`M0_INVENTORY.md`、`M0_GALLERYDL.md`、`M0_BUILD.md`
