# tidedl-core —— TideDL 独立 Kotlin 核心模块骨架

拾潮 TideDL（Android 先行）的核心逻辑层：链接路由、引擎抽象、
统一任务队列、命名归档、前台服务契约、内核更新。对应计划书
`~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`
第 3、4、6 章。

> 定位：**纯 Kotlin + 标准库**，不依赖 Android、Room、WorkManager、
> 协程与任何第三方库。所有需要 Android / 第三方运行时的地方都留了
> 明确的 `TODO(集成点)`，不在本模块里假装实现。
> 上游 Seal（`~/workspace/tidedl/upstream-seal/`）仅作设计参考
> （包结构、下载链路思路）；本模块代码全部新写，未复制上游源码。

## 模块结构

```
tidedl-core/
├── build.gradle.kts / settings.gradle.kts   # 纯 Kotlin JVM 库；Android 文件被排除编译
├── run_tests.sh                             # kotlinc 编译 + 跑 TestMain（需开发机）
├── README.md
└── src/
    ├── main/kotlin/com/tidedl/core/
    │   ├── router/
    │   │   ├── SiteCatalog.kt       # 站点目录：域名 → 默认分类/引擎（加站只改这里）
    │   │   └── LinkRouter.kt        # 链接路由：归一化 → 短链/直链/站点路径三级判定
    │   ├── engine/
    │   │   ├── Engine.kt            # 引擎接口：probe / download / cancel / version / updateCheck
    │   │   ├── YtDlpEngine.kt       # yt-dlp 骨架：参数映射已实现，执行接 youtubedl-android
    │   │   ├── GalleryDlEngine.kt   # gallery-dl 骨架（M1 延期到 M2，只留接口，不接通）
    │   │   └── MixedPostSplitter.kt # 混合帖子拆分：预览组 → 多引擎子任务（同 groupId）
    │   ├── image/
    │   │   ├── NativeImageExtractor.kt # 原生图片提取：yt-dlp thumbnails 解析 / X 原图改写 / 直链判定
    │   │   ├── NativeImageEngine.kt    # 原生图片引擎骨架（下载执行接壳工程 OkHttp）
    │   │   ├── M1GallerySupport.kt     # M1 图集策略：延期站点 → “该站点图集将于 M2 支持”
    │   │   ├── ImageItem.kt            # 图片模型：url/分辨率/原图标记/勾选
    │   │   └── JsonParser.kt           # 最小 JSON 解析器（解析 yt-dlp --dump-json）
    │   ├── preview/
    │   │   └── PreviewModel.kt      # 预览页模型：标题/封面/格式列表/图片网格勾选/大小预估
    │   ├── queue/
    │   │   ├── DownloadTask.kt      # 任务实体：id/链接/引擎/类型/状态/进度/重试/断点/路径…
    │   │   ├── TaskStateMachine.kt  # 状态机：QUEUED/DOWNLOADING/PAUSED/FAILED/COMPLETED/CANCELLED
    │   │   ├── TaskStore.kt         # 持久化接口（Room DAO 风格）+ 内存实现
    │   │   └── QueueScheduler.kt    # 调度器接口 + 内存实现（含进程重启恢复）
    │   ├── naming/
    │   │   └── NamingTemplate.kt    # 命名模板：视频/音频/图集默认模板 + 清理/截断/同名
    │   ├── cookie/                  # 加密 Cookie 存储（M1，解决 M0 风险 R2）
    │   │   ├── CookieProfile.kt     # 档案模型：只存密文（ciphertext+iv+keyAlias），按 siteKey 隔离
    │   │   ├── CryptoProvider.kt    # 加密接口 + 测试占位实现；Keystore 落地清单与禁令见文件头
    │   │   ├── CookieCodec.kt       # Cookie 明文编解码（仅内存用，编完立即加密）
    │   │   ├── CookieStore.kt       # 持久化接口（Room DAO 风格）+ 内存实现
    │   │   ├── CookieVault.kt       # 唯一出入口：导入/解密/导出/临时文件生命周期/脱敏日志
    │   │   ├── NetscapeCookieFile.kt # Netscape cookies.txt 渲染（只渲染文本，不写文件）
    │   │   ├── CookieSecurityRules.kt # 五条安全禁令（代码可引用，供审查对照）
    │   │   └── Base64Util.kt        # 最小 Base64（纯 Kotlin，不用 java.util.Base64）
    │   ├── service/
    │   │   ├── DownloadServiceContract.kt        # 前台服务契约（纯 Kotlin）
    │   │   └── android/
    │   │       └── DownloadForegroundService.kt  # Android 前台服务骨架（仅壳工程编译）
    │   └── update/
    │       └── KernelUpdater.kt     # 内核更新接口：check/download/apply/rollback + 版本比较
    └── test/kotlin/com/tidedl/core/
        ├── TestHarness.kt / TestMain.kt          # 无框架测试入口（汇总、退出码）
        ├── router/LinkRouterTest.kt              # 50+ 路由用例（全主流站 + 直链 + 短链 + 非法输入）
        ├── naming/NamingTemplateTest.kt
        ├── queue/TaskStateMachineTest.kt         # 状态机 + 调度器并发/恢复
        ├── engine/EngineArgsTest.kt              # 参数映射 + 混合帖子拆分
        ├── cookie/CookieStoreTest.kt             # 加密存储：隔离/密文≠明文/Netscape 格式/--cookies 对接
        └── update/KernelUpdaterTest.kt           # 版本比较 + 更新/回滚流转
```

## 各部分说明

### 1. 链接路由（`router/`）

`LinkRouter.route(url): RouteResult`，三级判定：

1. **短链**（`b23.tv`、`vm.tiktok.com`、`t.co` 等）：不猜，报
   `UNSUPPORTED + needsResolve=true`，调用方解析跳转后再路由一次。
2. **直链媒体**：按后缀分类（`.mp4/.m3u8`→VIDEO、`.mp3/.flac`→AUDIO、
   `.jpg/.webp`→GALLERY），不看域名。
3. **站点路由**：域名命中站点（`SiteCatalog`），再按路径细化。
   覆盖 YouTube（含 Shorts/直播/播放列表/音乐）、Bilibili（含番剧/
   直播/音频/专栏除外）、TikTok、X、Instagram、Pixiv、Reddit、Vimeo、
   SoundCloud、niconico、Twitch、Dailymotion、Facebook、微博、小红书、
   抖音、快手、DeviantArt、ArtStation、Pinterest、Tumblr。

分类：`VIDEO / AUDIO / GALLERY / MIXED_POST / PLAYLIST / UNSUPPORTED`，
每类带建议引擎（`YTDLP / GALLERYDL / BOTH / NONE`）、置信度与失败原因。
`UNSUPPORTED` 不等于“下不了”：未知站仍可由调用方用 yt-dlp 通用 probe
兜底（`RouteResult.fallbackNote`），路由层只是不为其背书。

### 2. 引擎抽象（`engine/` + `image/`）

`Engine` 接口：`supports / version / checkForUpdate / probe / download / cancel`。
`probe` 只解析不写文件；`download` 是同步阻塞调用，由调用方后台线程驱动，
进度走 `ProgressListener` 回调（不用 Flow，保持纯 Kotlin）。

- `YtDlpEngine`：音视频。`buildCommandArgs` 已实现（`-f` 画质、`-x`
  提取音频、`--write-subs` 字幕、`-I` 播放列表范围、`-o` 输出模板、
  `--cookies` 登录态；2026-12-07 闭合 Q-13：另加 `-S` 排序器、aria2c/
  并发分片、`--download-archive`、SponsorBlock、限速、代理等，见
  `~/workspace/tidedl/Q13_CLOSURE.md`）；`probe/download` 为 `TODO`，接
  `youtubedl-android`（Seal 同源路线）。
- `GalleryDlEngine`：图集。`buildCommandArgs` 已实现（`-d` 目录、
  `--range` 范围、`--download-archive` 去重归档、`-f` 模板）；
  但 **M1 延期到 M2，只留接口骨架**（M0_GALLERYDL.md §0：GPL-2.0-only
  许可证冲突 + 无通用 Python 执行入口），`supports` 在 M1 返回 false，
  `probe/download` 为 `TODO`，M2 满足三道门槛后才接 Python 运行时。
  M1 的图片能力由原生图片提取器覆盖（见下）。
- `image/`（M1 方案 B 原生图片提取器，纯 Kotlin 标准库）：
  `NativeImageExtractor` 解析 yt-dlp `--dump-json` 的 `thumbnails`
  数组，把 X 的 `pbs.twimg.com/media/…?name=small` 改写为 `name=orig`
  取原图（扩展名跟随 `format` 参数，多图去重编号），无视频且无图时报
  “该推文不包含可下载的图片或视频”；Instagram 轮播拿不全时在模型里
  标注 `totalCount vs extractedCount`；直链图片按后缀或 `Content-Type:
  image/*` 判定；`ImageItem` 含 url/分辨率/`isOriginal`/勾选/站点，
  只有 `name=orig` 或直链才算原图。下载执行（OkHttp）留 TODO 给壳工程。
  `M1GallerySupport`：Pixiv/Danbooru/DeviantArt/ArtStation/MangaDex/
  Reddit 图集等路由到“不支持”分支，提示“该站点图集将于 M2 支持”并
  提供复制链接，不静默失败、不拿缩略图冒充原图。
- `preview/PreviewModel`：预览页模型（标题、封面、作者、站点、视频格式
  列表、图片网格勾选、全选/反选、数量与大小预估占位），图片下标注分辨率，
  原图/缩略图明确区分；轮播不完整时带 `incompleteNote`。
- `MixedPostSplitter`：一条混合帖子按媒体分引擎拆子任务（图片→原生图片
  提取器，视频→yt-dlp，不再默认走 gallery-dl），子任务共享 `groupId`，
  任务页折叠为一组，单项失败可单独重试。

### 3. 统一任务队列（`queue/`）

- `DownloadTask`：id、源链接、归一化链接、引擎、类型、站点、标题、作者、
  状态、进度、已下/总字节、媒体项数、重试次数/上限、断点临时文件路径、
  最终文件路径、错误码/信息、组 ID、父任务 ID、Cookie 档案 ID、创建/更新时间。
- `TaskStateMachine`：六态迁移表，非法迁移返回 `Result.failure` 而不是
  静默乱跳；`retry` 带上限检查，`fail/complete` 带原因与路径写回。
- `TaskStore`：Room DAO 风格的纯 Kotlin 接口 + `InMemoryTaskStore`
  （测试/演示用）。Room 集成点写在文件头：`@Entity/@Dao` 注解、
  `TideDlDatabase`、去重表，接入时按清单做。
- `QueueScheduler`：`enqueue / pause / resume / cancel / retry / takeNext /
  onTaskFinished / onProgress`，默认最大并发 2。`recoverAfterRestart` 是
  P0 验收点“杀进程后任务可恢复”的规则：DOWNLOADING→QUEUED（断点靠引擎
  `.part` 续传），PAUSED/FAILED 保持原样，终态不动。

### 4. 命名归档（`naming/`）

默认模板（计划书原文）：

| 类型 | 模板 | 示例 |
|---|---|---|
| 视频 | `{作者}/{日期} {标题} [{清晰度}].{ext}` | `Kurzgesagt/2026-12-06 宇宙的尽头 [1080p].mp4` |
| 音频 | `{作者}/{日期} {标题}.{ext}` | `播客小站/2026-12-01 第 42 期：深夜电台.mp3` |
| 图集 | `{站点}/{作者}/{帖子ID}/{序号}.{ext}` | `pixiv/米山舞/12345678/001.jpg` |

工具函数：`sanitizeComponent`（非法字符→`_`、去首尾空格与点）、
`truncateSegment`（单段最长 100 字符，截断保留扩展名）、
`resolveUniquePath`（同名加 ` (2)`、` (3)`……）、`normalizeDate`
（`20261206`→`2026-12-06`）。不碰文件系统，同名判断靠调用方传入的
“已存在路径集合”。

### 5. 前台服务与内核更新

- `service/DownloadServiceContract.kt`：纯 Kotlin 契约（通知 Sink、
  `ServiceCommand`、服务生命周期）。
- `service/android/DownloadForegroundService.kt`：Android 真身骨架
  （`startForeground`、通知渠道、恢复、拉取循环、命令分发），
  **不参与本模块 JVM 编译**，只由壳工程编译；集成清单写在文件头。
- `update/KernelUpdater.kt`：`checkUpdate / downloadUpdate / applyUpdate /
  rollback`，yt-dlp 与 gallery-dl 各自独立版本、独立回滚；
  `KernelVersion` 同时支持日期版（`2026.12.01`）与语义版（`1.28.0`）比较；
  `LocalKernelUpdater` 是内存骨架（状态流转可跑通），真实下载/替换/校验
  在 TODO 里。

### 6. 加密 Cookie 存储（`cookie/`，M1，解决 M0 风险 R2）

上游 Seal 的 Cookie 是明文链路（`cacheDir/cookies.txt` 明文文件、
`CookieProfile.content` 明文进 Room、直读 WebView 私有 SQLite），
本模块从设计上堵死这三条路：

- **只存密文**：`CookieProfile` 只有 `ciphertextBase64`、`ivBase64`、
  `keyAlias`（密钥引用），没有任何明文字段；Cookie 值只在内存里的
  `CookieEntry` 中出现。
- **按站点隔离**：`siteKey` 是隔离键，查询一律按站点过滤；解密时把
  `siteKey` 作 GCM 的 AAD，跨站复用密文会解密失败。
- **唯一出入口**：调用方只跟 `CookieVault` 说话——`importCookies`
  （WebView 登录后经 `CookieManager` 公开 API 取回再加密入库）、
  `loadCookies` / `exportNetscape`（解密到内存，用完即弃）、
  `withTemporaryCookieFile`（解密 → 写临时 cookies.txt → 交给 yt-dlp →
  用后删除，`finally` 里删，失败也删）、`deleteSite` / `clearAll`
  （退出登录 / 一键清除）。
- **`--cookies` 对接**：`YtDlpEngine.buildCommandArgs(..., cookieFilePath)`
  只接受 `CookieVault` 导出的临时文件路径；只传 `cookieProfileId`
  不传路径时直接抛 `IllegalArgumentException`，绝不默认指向明文
  `cacheDir/cookies.txt` 或占位符。
- **真实加密在壳工程**：`CryptoProvider` 的 Keystore 实现（AES/GCM、
  256 位、每次加密换新 12 字节 IV、AAD 绑定 siteKey、应用卸载密钥失效）
  见 `CryptoProvider.kt` 文件头的 7 步落地清单；本模块的
  `TestOnlyXorCryptoProvider` 只是测试占位，**禁止用于生产**。
- **禁令**（`CookieSecurityRules`，共 5 条）：禁止明文存 Cookie、
  禁止读 WebView 私有 SQLite、禁止存账号密码、禁止把 Cookie 写进
  日志/崩溃报告（日志只允许 `CookieVault.safeDescription` 的脱敏形式）、
  临时 cookies.txt 用后必须删除。

## 验证

本机 VM 没有 `kotlinc`/`java`，**本次未在本机编译运行测试**；
以下验证在有 Kotlin 工具链的开发机（或 Android Studio 自带 kotlinc）上做：

```bash
cd ~/workspace/tidedl/tidedl-core
./run_tests.sh   # kotlinc 编译 main+test → java -jar 跑 TestMainKt
```

预期输出：全部套件 PASS，并打印命名示例。任一失败时退出码非零，
失败用例逐条列出。测试不用 JUnit，全部是 `check/eq` 自检，
新增规则时先在对应 `*Test.kt` 里加用例。

本机已做的静态检查：逐文件括号平衡、测试用例与路由规则的交叉核对
（见任务报告），以及对 `KernelVersion` 相等性等 Kotlin 语义陷阱的修正。

## 集成到 Seal 壳的步骤

1. **作为模块引入**：把 `tidedl-core/` 拷到 Seal 工程旁（或 Git submodule），
   在壳工程 `settings.gradle.kts` 加 `include(":tidedl-core")`，
   app 模块 `dependencies { implementation(project(":tidedl-core")) }`。
   本模块的 `build.gradle.kts` 是独立 JVM 库配置，接入时以壳工程的
   Gradle 版本为准调整 Kotlin 插件版本（当前 `2.0.21`、JDK 17）。
2. **接 Room**：按 `queue/TaskStore.kt` 文件头的 4 步清单，
   给 `DownloadTask` 加 `@Entity`、新建 `TaskDao` 与 `TideDlDatabase`
   （version 从 1 起），把 `InMemoryTaskStore` 换成 Room 实现；
   调用方代码不动（只依赖 `TaskStore` 接口）。
3. **接引擎**：app 模块引入 `youtubedl-android`，在 `YtDlpEngine.probe/
   download/cancel` 里填入真实调用（参数用现成的 `buildCommandArgs`）；
   原生图片提取器按 `NativeImageEngine` 的 TODO 接 OkHttp 下载
   （`NativeImageExtractor.buildDownloadRequests` 给请求模型）；
   gallery-dl 延期到 M2（M0_GALLERYDL.md §7 三道门槛），不要在 M1 接入。
4. **接前台服务**：把 `service/android/DownloadForegroundService.kt`
   移入 app 模块的 service 包（或直接引用），按文件头清单完成
   Manifest 注册、依赖注入、通知 Sink、拉取循环；启动时调
   `scheduler.recoverAfterRestart(store.getRecoverable())`。
5. **接内核更新**：按 `update/KernelUpdater.kt` 的 TODO 实现
   `LocalKernelUpdater` 的下载/替换/校验/备份（yt-dlp 走 release 包替换，
   gallery-dl 走运行时内升级），设置页接 `checkUpdate` 显示版本与通道。
6. **接 Cookie 加密存储**：按 `cookie/CryptoProvider.kt` 文件头的 7 步
   清单实现 Keystore `CryptoProvider`（AES/GCM、256 位、AAD=siteKey），
   按 `cookie/CookieStore.kt` 文件头清单给 `CookieProfile` 加 `@Entity`、
   新建 `CookieDao`（独立 `TideDlDatabase`，不并入 Seal 的明文表）；
   WebView 登录页用 `CookieManager` 公开 API 取 Cookie 后走
   `CookieVault.importCookies`；下载时走 `CookieVault.withTemporaryCookieFile`
   拿到临时路径再调 `YtDlpEngine.buildCommandArgs(..., cookieFilePath)`；
   旧版明文 `CookieProfile.content` 与 `cacheDir/cookies.txt` 在新版首次
   启动时删除并提示重新登录（不做“加密迁移”）。禁令见
   `cookie/CookieSecurityRules.kt`。
7. **接 UI**：首页粘贴 → `LinkRouter.route` → 预览页调对应 `Engine.probe`
   → 混合帖子走 `MixedPostSplitter` → 确认后 `scheduler.enqueue(All)` →
   任务页订阅 `QueueListener`。命名模板设置页用 `NamingTemplate.render`
   做实时预览示例（`examples()` 可直接用）。

## 占位 / TODO 清单（下一步集成点）

| 位置 | 内容 | 接入方 |
|---|---|---|
| `YtDlpEngine.probe/download/cancel` | 接 youtubedl-android | 壳工程 |
| `NativeImageEngine.probe/download/cancel` | 接 OkHttp 下载（请求模型见 `NativeImageExtractor.buildDownloadRequests`）+ yt-dlp `--dump-json` 取图 | 壳工程 |
| `GalleryDlEngine.probe/download/cancel` | M2 才接 Python 运行时 + M0 真机验证（M1 不接） | 壳工程（M2） |
| `TaskStore.kt` 文件头 | Room `@Entity/@Dao/Database` + 去重表 | 壳工程 |
| `QueueScheduler.kt` | 生产调度跑在前台服务里（协程/线程池驱动引擎） | 壳工程 |
| `service/android/DownloadForegroundService.kt` | Manifest、注入、通知 Sink、拉取循环 | 壳工程 |
| `LocalKernelUpdater.downloadUpdate/applyUpdate/rollback` | 下载、sha256 校验、备份替换 | 壳工程 |
| `YtDlpEngine.buildCommandArgs` | `--cookies` 已接加密存储：只接受 `CookieVault` 导出的临时路径，无路径时抛异常 | 完成（M1） |
| `GalleryDlEngine.buildCommandArgs` | `--cookies` 仍是占位路径；gallery-dl 冻结中（M2 才接），届时照 YtDlpEngine 同款改法 | 壳工程（M2） |
| `cookie/CryptoProvider.kt` 文件头 | Keystore 真实实现（AES/GCM、AAD=siteKey、密钥失效处理、备份排除） | 壳工程 |
| `cookie/CookieStore.kt` 文件头 | Room `@Entity/@Dao`（独立 `TideDlDatabase`）+ 旧明文数据删除 | 壳工程 |
| `build.gradle.kts` | Room/WorkManager/协程依赖在壳工程加，不在本模块加 | 壳工程 |

## 不做的事

不发布、不上传账号/Cookie/密钥、不做下载之外的网络请求；
Cookie 只按站点隔离加密存本地，不收集账号密码；不承诺绕过付费墙、
DRM 或地区限制；日志导出前脱敏（去掉 Cookie、Token、完整链接参数）。
