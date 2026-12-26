# 图片下载器（M1）报告

日期：2026-12-09
状态：已完成，云端构建通过
相关提交：`132468d0`（图片下载器）、`cd3d438d`（编译修复）；当前 head `f0585115`（含用户删除上游 README/CONTRIBUTING）

## 目标

混合帖拆出的图片子任务此前无执行路径：泵（`TideDlSchedulerAdapter`）跳过非 YTDLP 任务，UI 只显示“暂不支持自动下载”。
本次让图片子任务真正能下载：OkHttp 原生下载（方案 B，不引入 gallery-dl）、断点续传、失败重试、进度回调、去重、按 `{站点}/{作者}/{帖子ID}/{序号}` 命名入库；与视频任务共用 Room 状态机与 3 并发预算；失败单项可单独重试，不拖垮整组。

## 改了哪些文件

### tidedl-core（纯 Kotlin，无新增依赖）

| 文件 | 改动 |
|---|---|
| `tidedl-core/src/main/kotlin/com/tidedl/core/image/ImageHttpClient.kt` | 新增：传输抽象 `ImageHttpClient.get(ImageHttpRequest): ImageHttpResponse`（Range 起点、headers、流式 body、`onClose`）。core 不依赖 OkHttp，壳工程注入实现。 |
| `tidedl-core/src/main/kotlin/com/tidedl/core/image/ImageDownloader.kt` | 新增：`ImageDownloader`。单张下载写 `.part` 文件；服务器支持 Range 时 206 续传，不支持时 200 从头重下；网络错误 / 5xx / 429 按 `maxRetries` 线性退避重试，404 / 403 / 非图片 Content-Type / 其他 4xx 不重试；去重（调用方提供的 dedupKey 集合 + 已存在非空目标文件 + 当次运行内去重）；进度回调 200ms 节流聚合；取消保留 `.part`；图集目录由 `NamingTemplate.render("{site}/{author}/{postId}")` 解析。`ImageDownloadResult`（completed / skippedDedup / failed / cancelled / outputDir；`allSucceeded = failed.isEmpty() && !cancelled`）。 |
| `tidedl-core/src/main/kotlin/com/tidedl/core/image/NativeImageEngine.kt` | `NativeImageEngine` 现接受可选 `ImageHttpClient`；新增 `downloadImages(task, requests, outputRootDir, headers, alreadyDownloadedDedupKeys, options, listener)`：按 `task.mediaItemIds` 非空时过滤请求、跟踪在途句柄供 `cancel(taskId)` 用。旧 `download()` 现抛 `IllegalStateException`，指引调用方用 `downloadImages`（请求列表不在 `DownloadTask` 里）。 |
| `tidedl-core/src/main/kotlin/com/tidedl/core/engine/MixedPostSplitter.kt` | `single()` 细化：图片任务只带图片媒体项（不再含 `video-0`）；图片任务无图片项时返回空计划 + 警告。 |
| `tidedl-core/src/test/kotlin/com/tidedl/core/image/ImageDownloaderTest.kt` | 新增：13 组 44 项（单张下载、206 续传、200 回退、500 重试、404 不重试、去重跳过/已存在文件、取消保留 `.part`、进度单调至总量、非图片 Content-Type 失败、部分失败、命名目录净化、引擎 mediaItemIds 过滤 + `download()` 误用报错 + 取消语义、引擎取消在途下载）。已注册进 `TestMain.kt`。一项期望在运行中修正：`NamingTemplate.render` 把缺失作者映射为“未知作者”占位符，属既定设计。 |

### 壳工程（seal-copy，app 模块）

| 文件 | 改动 |
|---|---|
| `app/src/main/java/com/junkfood/seal/tidedl/OkHttpImageHttpClient.kt` | 新增：`ImageHttpClient` 的 OkHttp 薄封装（Range 头、流式 body、close 关 response；重定向默认跟随）。 |
| `app/src/main/java/com/junkfood/seal/tidedl/TideDlImageExecutor.kt` | 新增：`ImageTaskRunner` 接口（`run` / `cancel` / `rebuildRequests` / `completeToLibrary`）+ 实现。Chrome User-Agent 恒带；Cookie 头只在 vault 有该站 profile 且 cookie 域名后缀匹配图片 URL host 时才带，不向无关 CDN 泄漏登录态；`rebuildRequests` 重跑 yt-dlp dump + 提取（直链图片 siteId 为 null 时直接由链接重建）；`completeToLibrary` 每张图写一条 `DownloadedVideoInfo` 经 `DatabaseUtil.insertInfo`（按路径去重）+ `MediaScannerConnection.scanFile` 入媒体库。 |
| `app/src/main/java/com/junkfood/seal/tidedl/TideDlSchedulerAdapter.kt` | 新增可选构造参数 `imageRunner: ImageTaskRunner? = null`（null 时保持旧跳过行为，旧 Robolectric 测试不受影响）；`pendingImageRequests` + `activeImageJobs`；`enqueueImageTask(task, requests)`（engine 必须为 NATIVE_IMAGE，去重经 `findNonTerminal`，Room 入队，登记请求，触发泵）；泵按 engine 分支：NATIVE_IMAGE 走 `runImageTask`（异步 Job，与视频任务共用 3 并发预算），不再跳过；`runImageTask`（无登记请求时 `rebuildRequests`；重建失败 → FAILED“图片清单已丢失，请删除任务后重新下载”；进度经 `scheduler.onProgress`；全成功 → 入库 + COMPLETED 带输出目录；部分失败 → FAILED“图片 N 张成功、M 张失败，可重试补下”，重试只补缺失文件；已取消/暂停的 Room 状态跳过结算）；`stopImageExecution` 接入 `pauseTask` / `cancelTask` / `removeTask`。 |
| `app/src/main/java/com/junkfood/seal/tidedl/TideDlBridge.kt` | `buildPreview` 对 GALLERY 也生成 SplitPlan（此前只对 MIXED_POST）；新增 `buildImageRequests(previewModel, postId, siteId)`，按预览模型当前勾选生成请求。 |
| `app/src/main/java/com/junkfood/seal/ui/page/downloadv2/configure/DownloadDialogViewModel.kt` | 新增 Actions `ToggleImageSelection(index)` / `SelectAllImages` / `DeselectAllImages`（经 `PreviewModel.toggleImage` / `selectAllImages` / `deselectAllImages` 更新 `FormatSelection.previewModel`）；`downloadWithPreset`：图片子任务只认与当前链接匹配的拆分计划（`parentUrl == route.normalizedUrl`，多链接防串）；纯图集只下图片（不建 yt-dlp 视频任务）；混合帖在视频任务入队后再入队图片子任务（`enqueueImageSubtask`：无预览模型或零勾选时只记日志、不阻塞视频任务）。 |
| `app/src/main/java/com/junkfood/seal/ui/page/downloadv2/configure/FormatPage.kt` | 格式页新增可选参数 `splitPlan` / `previewModel`；下载按钮在视频任务入队后，同样按匹配的拆分计划入队图片子任务。 |
| `app/src/main/java/com/junkfood/seal/ui/page/downloadv2/configure/DownloadDialogV2.kt` | 混合帖备注由“图片 N 张暂不支持自动下载”改为“视频 N 个、图片 N 张将随本次下载”；新增 `TideDlImageSelection`（每张图一行：序号/分辨率/原图或缩略图/扩展名 + 勾选框；全选/反选；已选数量与大小预估；无图片时不渲染）；`FormatPage(state, …)` 包装新增 `onActionPost` 参数并透传 `splitPlan` / `previewModel`。 |
| `app/src/main/java/com/junkfood/seal/ui/page/downloadv2/DownloadPageV2.kt` | `FormatPage` 调用传入 `onActionPost = { dialogViewModel.postAction(it) }`。 |
| `app/src/main/java/com/junkfood/seal/App.kt` | Koin：`single<ImageHttpClient> { OkHttpImageHttpClient() }`、`single { NativeImageEngine(get()) }`、`single<ImageTaskRunner> { TideDlImageExecutor(...) }`，并把执行器传给 `TideDlSchedulerAdapter`（按接口类型注册，否则 `get()` 解析不到）。 |

### 测试（壳工程）

| 文件 | 改动 |
|---|---|
| `app/src/test/java/com/junkfood/seal/tidedl/TideDlSchedulerAdapterTest.kt` | 新增 5 项（假 `ImageTaskRunner`，不碰网络与文件系统）：图片入队经泵执行并完成（入库回调被调一次）；同 URL 二次入队去重返回既有任务；部分失败 → FAILED 且不入库、错误文案可重试；执行中取消 → 执行器 `cancel` 被调、Room 置 CANCELLED；重启后泵经 `rebuildRequests` 重建请求并完成。去重测试用 latch 阻塞执行以消除竞态。 |

## 图片下载如何跑通

```
粘贴链接 → LinkRouter 路由 → TideDlBridge.buildPreview
  → PreviewModel（图库 + 勾选）+ SplitPlan（视频→YTDLP，图片→NATIVE_IMAGE，同 groupId）
  → 格式页：图片勾选（全选/反选、已选数量与大小预估）
  → 下载：
      纯图集：只入队图片子任务
      混合帖：视频任务（yt-dlp）+ 图片子任务同组入队
  → TideDlSchedulerAdapter.enqueueImageTask（Room 去重、登记请求）
  → 泵 takeNext（最老 QUEUED，与视频共用 3 并发）→ runImageTask
  → TideDlImageExecutor.run → NativeImageEngine.downloadImages
      → OkHttpImageHttpClient.get（Range 续传、重试、进度）
      → 落盘 {站点}/{作者}/{帖子ID}/{序号}.{ext}（.part 续传）
  → 全成功：completeToLibrary（insertInfo + 媒体库扫描）→ Room COMPLETED
    部分失败：FAILED“图片 N 张成功、M 张失败，可重试补下”，重试只补缺失文件
    取消/暂停：停执行器 + 协程，Room 保持进度，.part 保留可续传
  → 重启后恢复：泵对 QUEUED 图片任务调 rebuildRequests（重跑 yt-dlp dump，
    直链图片直接由链接重建），按 mediaItemIds 过滤回原勾选
```

关键设计点：

- core 保持纯 Kotlin、无 OkHttp 依赖；OkHttp 只活在壳工程（Seal app 模块已有 OkHttp 5.0.0-alpha.10）。
- Cookie 安全：Cookie 头只发给域名匹配的图片 host；vault 解密在内存中，不落盘明文。
- 去重三层：同一 URL 不重复建任务（Room `findNonTerminal`）；同一 dedupKey 不重复下载；已存在非空目标文件跳过。
- 失败隔离：单张失败只记 `FailedImage`，整组按部分失败结算，不拖垮已成功的图；404/403/非图片不重试，500/429/网络错误才重试。

## 测试数字

- tidedl-core `run_tests.sh`：**1060/1060 通过，0 失败**（基线 1016 + 新增 44），跑过两次（MixedPostSplitter 细化后第二次仍全过）。
- 壳工程 Robolectric：新增 5 项图片泵测试，云端工作流的 Room 单测步骤通过（此前 28 项 + 新增 5 项 = 33 项）。
- 真机验证仍排除在外（用户决定）：真实下载、断点续传、取消/恢复均未在真机上验证，只有构建 + 逻辑测试。

## 云端构建

- 工作流 `.github/workflows/tidedl-debug.yml`（`assembleGenericDebug` + Room 单测）。
- 第一次构建 run **48337632394**（head `132468d0`）失败：`:app:compileGenericDebugKotlin`，`TideDlImageExecutor.rebuildRequests` 对跨模块公开属性 `task.siteId` / `extraction.failure` 做智能转换，Kotlin 不允许。修复于 `cd3d438d`（先存局部变量再判空）。
- 随后用户删除仓库根目录上游 `README.md` / `CONTRIBUTING.md`（提交 `f0585115`，已在 main 上）；本地 main 与 origin/main 已一致，无需额外推送。`f0585115` 与 `cd3d438d` 之间只差两个文档文件的删除，代码相同；为验证最终 head，重新触发构建。
- 最终构建 run **48339048790**（head `f0585115`）：**成功**（约 6 分钟）。Artifact `debug-apk` 已确认存在（418,005,548 字节，未过期，仅查列表，未下载）。
- 旧的 run 48338415756（head `cd3d438d`，已被取代）不再轮询；其验证内容已被最终构建覆盖。

## 还剩什么（不在本次范围，只列出来）

- 收尾：`TideDlPreviewNotes` 等中文硬编码文案抽 `strings.xml`；格式页参数检查自动化；批量导入 / 二维码入口。
- 换牌发版：R-01–R-28 换牌清单（包名、应用名、图标、关于页等）、GPL-3.0 合规、README、GitHub Release。
- M2 强化（1–2 周）：订阅、媒体库、后处理、Pixiv 等更多站点、gallery-dl 接入评估。
- 真机验证（用户已排除）：真实下载、断点续传、取消/恢复、Keystore 轮换/备份规则。
