# TideDL M0 验证报告

- 日期：2026-12-06
- 项目代号：拾潮 TideDL（Android 先行，GPL-3.0 开源）
- 计划书：`~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`
- 上游：https://github.com/JunkFood02/Seal（GPL-3.0，约 31k star）

## 1. 结论一览

| 项 | 结论 |
|---|---|
| 上游克隆 | 完成，commit `5a4f5fb920e668424b4ffffa321d36f269c2e019`，6.9 MB，未修改 |
| 代码盘点 / 重命名 | 未交付（负责该项的子代理结果未送达，磁盘上无 `M0_INVENTORY.md`）——待补 |
| 构建验证 | 未交付（负责该项的子代理结果未送达，磁盘上无 `M0_BUILD.md`）——构建是否通过目前**未知**，不是“失败”，是“未验证” |
| gallery-dl 决策 | 已定：**方案 B（降级）**，见第 3 节 |
| 核心模块骨架 | 已交付：`tidedl-core/`，25 个文件、约 2800 行 Kotlin，本机未编译通过（无工具链），用 Python 镜像交叉验证通过 |
| 发布 | 未发布到 GitHub / 商店；未上传任何账号、Cookie、密钥 |

## 2. 项目建立

- 位置：`~/workspace/tidedl/`
- `upstream-seal/`：Seal 上游只读克隆（`git clone --depth 1`），未做任何修改。
- `tidedl-core/`：新写的独立 Kotlin 核心模块骨架（见第 4 节）。
- `M0_GALLERYDL.md`：gallery-dl 评估全文（34 KB）。
- **未做的事**：尚未建立 TideDL 正式仓库 / fork，未执行重命名换包（包名、应用名、图标、README 致谢），未发布。

## 3. gallery-dl 决策：方案 B（降级，M1 不做 gallery-dl）

决策已明确，不再是“待定”。M1 先用 yt-dlp 覆盖混合帖子视频部分 + 原生 Kotlin/OkHttp 提取器补图片；gallery-dl 延后到 M2，并设三道重返门槛（许可证书面结论、真机 fork 原型通过、自研更新器 + 回滚演练通过）。

关键依据（2026-12-06 核实）：

- Seal 用的不是 Chaquopy，而是 **youtubedl-android**（快照锁定 JunkFood02 fork 0.17.3，上游最新 0.18.1）内嵌的 Termux 交叉编译 CPython 3.11.10，以 `ProcessBuilder` 子进程跑 yt-dlp 脚本；**该库不暴露通用 Python 执行入口**，要跑 gallery-dl 须 fork youtubedl-android，长期跟随上游成本高。
- gallery-dl 1.32.22（2026-12-04）：纯 Python wheel 963.7 kB，Python ≥ 3.8，唯一运行时依赖 `requests`，100+ 站点。许可证为 **GPL-2.0-only**，与 TideDL 的 GPL-3.0（复用 Seal 代码所要求）在同一 APK 分发时存在组合冲突，**在拿到书面合规结论前不能把 gallery-dl 打进包发布**——这是最大风险。
- 体积估算（未真机实测，已标注为估算）：方案 A 捆绑仅 APK +约 1.5–2.5 MB，安装后 +约 10–12 MB；方案 B 为 +0 MB。Seal 1.13.1 arm64 基线约 41–43 MB。
- 启动/内存估算（未真机实测）：gallery-dl 无 yt-dlp lazy-extractors 的等价优化，且与 yt-dlp 不能共享同一解释器进程，并发内存估算 +30–80 MB/进程。
- 更新：yt-dlp 有库内置 `updateYoutubeDL(STABLE/NIGHTLY/MASTER)` 热更新，Seal 已接好；gallery-dl 无等价机制，方案 A 须自研 wheel 下载→哈希校验→原子切换→回滚的更新器；Chaquopy 方案完全失去热更新且造成双份 Python，已否决。
- 方案 B 的覆盖边界（须在预览页明示，不用缩略图冒充原图）：X 混合/纯图帖可用 `thumbnails` + `pbs.twimg.com name=orig` 兜底（yt-dlp 本身对纯图推文报 `Media #N is not a video`）；Instagram 轮播全量不可靠；Pixiv/Danbooru 等图站批量 M1 明确不支持。X/Instagram 改版可导致 thumbnails 兜底失效，对策是该模块可独立开关降级为“仅视频”模式。

全文见 `~/workspace/tidedl/M0_GALLERYDL.md`。

**与计划书的偏差**：计划书设想双引擎并行，M0 结论是 gallery-dl 不能按原计划在 M1 落地。这是本次 M0 最重要的发现，需在 M1 排期中按方案 B 执行，`tidedl-core` 里的 `GalleryDlEngine` 只保留接口骨架，不得在拿到合规结论前接通真实 gallery-dl。

## 4. 核心模块骨架：`tidedl-core/`（已交付，未在本机编译）

25 个文件、约 2800 行 Kotlin，纯标准库、零第三方依赖，未复制上游 Seal 源码。

| 部分 | 文件（节选） | 内容 |
|---|---|---|
| 路由层 | `router/SiteCatalog.kt`、`router/LinkRouter.kt` | 21 个站点域名表；手写 URL 解析器；分类 VIDEO/AUDIO/GALLERY/MIXED_POST/PLAYLIST/UNSUPPORTED；覆盖 YouTube、Bilibili、TikTok、X、Instagram、Pixiv、Reddit、Vimeo、SoundCloud、niconico、Twitch、Dailymotion、Facebook、微博、小红书、抖音、快手、DeviantArt、ArtStation、Pinterest、Tumblr；未知站给 yt-dlp 通用 probe 兜底 |
| 双引擎抽象 | `engine/Engine.kt`、`YtDlpEngine.kt`、`GalleryDlEngine.kt`、`MixedPostSplitter.kt` | `probe/download/cancel/version/checkForUpdate` 接口；参数映射已实现可单测（`-f/-x/--write-subs/-I/-o` 与 `-d/--range/--download-archive`）；混合帖子按媒体分引擎拆子任务，共享 `groupId`，单项可单独重试 |
| 统一任务队列 | `queue/DownloadTask.kt`、`TaskStateMachine.kt`、`TaskStore.kt`、`QueueScheduler.kt` | 任务实体（重试/断点 `.part`/组 ID/父任务 ID）；六态迁移表；Room DAO 风格接口 + 内存实现；调度器默认并发 2，`recoverAfterRestart`：DOWNLOADING→QUEUED，PAUSED/FAILED 保持 |
| 命名归档 | `naming/NamingTemplate.kt` | 视频 `{作者}/{日期} {标题} [{清晰度}].{ext}`、图集 `{站点}/{作者}/{帖子ID}/{序号}.{ext}`；非法字符清理、100 字符截断保留扩展名、同名加 ` (2)/(3)`、日期归一化 |
| 服务与内核更新 | `service/DownloadServiceContract.kt`、`service/android/DownloadForegroundService.kt`、`update/KernelUpdater.kt` | 前台服务骨架（真实 Android 服务代码，仅壳工程编译）；`checkUpdate/downloadUpdate/applyUpdate/rollback`，双内核独立版本/回滚，支持日期版与语义版比较 |
| 测试 | `test/.../TestHarness.kt`、`TestMain.kt`、`LinkRouterTest.kt`（52 个路由用例）、`NamingTemplateTest.kt`、`TaskStateMachineTest.kt`、`EngineArgsTest.kt`、`KernelUpdaterTest.kt` | 无框架测试，`run_tests.sh` 运行 |

验证情况（重要 caveat）：**本机 VM 无 `kotlinc`/`java`，Kotlin 测试未能在本机编译运行**。替代验证：21 个 `.kt` 文件括号平衡检查通过；路由规则平行移植到 Python 后对 52 个用例逐条核对一致；命名模板关键渲染用 Python 镜像核对通过。交叉检查抓到并修复的 bug：图集模板 `{index}` 与 `001.jpg` 不符（已改为 `{indexPadded}`）、Facebook/抖音/YouTube 频道 postId 提取、shorts 置信度判定、`getRecoverable()` 漏 FAILED 任务、`KernelVersion("1.2")==("1.2.0")` 的 data class 相等性陷阱。

占位 / TODO（均已在代码与 README 标注）：`YtDlpEngine.probe/download/cancel` 接 youtubedl-android；`TaskStore` 接 Room `@Entity/@Dao`；`QueueScheduler` 生产实现跑在前台服务里；`DownloadForegroundService` 需 Manifest 注册与通知 Sink；`LocalKernelUpdater` 需真实下载、sha256 校验、备份替换；`--cookies` 参数目前是占位路径，需接加密 Cookie 存储。

## 5. 本机环境（M0 摸底）

- 无 `java`、无 Android SDK，`ANDROID_HOME` / `ANDROID_SDK_ROOT` 为空。
- 内存 7.7 GB（检查时可用仅约 443 MB）、4 核 CPU；磁盘 `~/workspace` 剩余约 149 GB。
- 构建验证未交付：在有工具链的开发机（或补装 JDK 17 + Android SDK command-line tools 后）重做 `./gradlew assembleDebug` 是 M1 前置阻塞项。

## 6. 风险

1. **构建未验证**：本机无工具链，APK 能否编译、包体积未知。须先补环境再谈 MVP。
2. **许可证冲突**：gallery-dl GPL-2.0-only vs GPL-3.0，未获书面结论前不得打包发布 gallery-dl；方案 B 规避了 M1 的该风险。
3. **图站覆盖缩水**：M1 图片能力只剩 yt-dlp 兜底 + 原生提取器，Pixiv 等批量图集不支持，需在产品文案中诚实说明，避免用户预期落差。
4. **代码盘点与重命名未交付**：Seal 壳的集成点（入口、下载链路、Room/DataStore 位置）尚未形成书面清单，`tidedl-core` 接入 Seal 壳时需先补这一步。
5. **核心模块未编译**：`tidedl-core` 的 Kotlin 测试只做了 Python 镜像交叉验证，未真正编译运行，接壳前必须在有 kotlinc/JDK 的机器上跑通 `run_tests.sh`。

## 7. P0 进度清单

| P0 项 | 状态 |
|---|---|
| 上游克隆（只读） | ✅ 完成 |
| M0：gallery-dl 可行性决策 | ✅ 完成（方案 B） |
| 链接路由层 | 🟡 骨架完成，未编译验证 |
| 双引擎抽象接口 | 🟡 骨架完成；gallery-dl 实现待合规结论 |
| 统一任务队列数据模型 | 🟡 模型 + 内存实现完成；Room 落地待做 |
| 预览解析 | 🟡 接口完成；真实 probe 接 youtubedl-android 待做 |
| 下载前台服务骨架 | 🟡 契约 + 服务骨架完成；Manifest/通知待接 |
| 命名归档模板 | 🟡 工具函数完成，Python 镜像验证通过 |
| 内核独立更新接口占位 | 🟡 接口 + 版本比较完成；真实下载/校验/回滚待做 |
| 代码盘点（Seal 结构） | ⛔ 未交付，待补 |
| 重命名换包 TideDL | ⛔ 未开始，待代码盘点后做 |
| 构建验证（assembleDebug） | ⛔ 未交付，待补；为 M1 前置阻塞 |
| 真机跑通下载闭环 | ⛔ 未开始 |

## 8. 下一步（按优先级）

1. 补 M0 缺口：重做代码盘点与重命名清单、搭建 JDK/Android SDK 环境并跑通 `./gradlew assembleDebug`，记录 APK 体积。
2. 在有工具链的机器上跑通 `tidedl-core/run_tests.sh`，再把核心模块接入 Seal 壳（`tidedl-core/README.md` 有 6 步集成清单）。
3. 按方案 B 实现 M1 图片兜底提取器（X 原图、直链图片），并在预览页明示图站覆盖边界。
4. 启动 gallery-dl 许可证书面合规咨询，作为 M2 重返条件之一。
5. M1 完成前不发布、不上架。

## 附：文件位置

- 本报告：`~/workspace/tidedl/M0_REPORT.md`
- gallery-dl 评估：`~/workspace/tidedl/M0_GALLERYDL.md`
- 核心模块：`~/workspace/tidedl/tidedl-core/`（README、build.gradle.kts、run_tests.sh、src/）
- 上游只读克隆：`~/workspace/tidedl/upstream-seal/`（commit `5a4f5fb920e668424b4ffffa321d36f269c2e019`）
- 缺失（待补）：`~/workspace/tidedl/M0_INVENTORY.md`、`~/workspace/tidedl/M0_BUILD.md`
