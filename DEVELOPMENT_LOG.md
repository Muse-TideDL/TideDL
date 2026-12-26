# 拾潮 TideDL 开发日志

> 2026-12-25 起暂停开发，2026-12-26 归档。本文是恢复开发时的第一入口；逐轮原始报告在 `docs/archive/`。

拾潮 TideDL 是基于 Seal（JunkFood02/Seal，GPL-3.0）的 Android 视频 / 音频 / 图片下载器：yt-dlp 负责视频与音频，原生 Kotlin/OkHttp 负责图片。差异化是图文混合帖视频+图片一次下、图片缩略图网格勾选与原图、纯图片帖兜底、中文长文件名字节预算、流程简洁。

## 时间线

| 版本 | 日期 | 要点 | Release |
|---|---|---|---|
| alpha.1 | 2026-12-10 | 首个预览：重品牌、Stage-1 任务地基、原生图片下载器 | 已发布 |
| alpha.2 | 2026-12-12 | 侧边栏导航修复、固定 debug 签名、内置 yt-dlp 2026.12.06 | 测试包 |
| alpha.3 | 2026-12-12 | 中文长文件名字节预算（Errno 36 修复） | 测试包 |
| alpha.4 | 2026-12-12 | 图片入口显性化、潮汐风界面 | 测试包 |
| alpha.5 | 2026-12-12 | 点击响应优化：去重复 probe、ProbeCache | 测试包 |
| alpha.6–7 | 2026-12-12 | 快速下载、分享卡、失败链接、重复检查、备份恢复、文件名预览、Cookie 过期提醒、更新检查 | 测试包 |
| alpha.8–9 | 2026-12-12 | 队列滑动/真暂停、播放列表批量、下载前改名、定时下载、裁剪、自动化 Intent、下载按钮修复 | 测试包 |
| alpha.10–11 | 2026-12-12 | 订阅源监控、字幕烧录、YouTube 失败分类与本地统计 | alpha.11 已发布 |
| alpha.12 | 2026-12-13 | 瘦身：R8 + 资源收缩，arm64 包 89.3 MB → 69.2 MB，语言只留英文与简繁中文 | 测试包（并入 alpha.13） |
| alpha.13 | 2026-12-14 | 单帧导出、yt-dlp 2026.12.12、UI 打磨 | 2026-12-16 已发布（仅 arm64） |
| alpha.14 | 2026-12-16 | 体验打磨：播放列表批量修复、队列稳定性、Cookie 安全、进度节流、UI 细节；数据库 v5 | 2026-12-17 已发布（仅 arm64） |
| alpha.15 | 2026-12-18 | M2-lite：Pixiv 单作品 + Danbooru 单帖原生图集 | 未发布，未经真机确认 |

更早的地基阶段（2026-12-06 至 12-09）：M0 清单与 gallery-dl 调研、M1 原生图片提取器与核心库、Stage-0 最小闭环接入、Stage-1 Room 任务库与调度接管、图片下载器（Range 续传、三层去重）。细节见 `docs/archive/` 中 M0/M1/Stage 报告。

## 每轮要点

- **alpha.2 签名**：早期每轮云构建随机 debug 证书导致覆盖安装被拒。alpha.2 起固定 `debug.keystore` 进仓库，debug-only 签名配置；此后每轮同指纹 + versionCode 递增才能覆盖。证书指纹 `1C2990D3…BC981B`。
- **alpha.3 文件名**：文件名上限 255 字节，中文一字 3 字节；标题预算必须预留 id、格式后缀与分片后缀，`--trim-filenames` 是字符截断不能用。
- **alpha.4–5 图片与速度**：图片功能藏在格式页等于没有，入口必须显性；混合帖预设不静默丢图。点击慢主因是重复 probe，单次 dump 同源复用 + ProbeCache 后 3 次降为 1 次。
- **alpha.6–11 借鉴批次**：对照 YTDLnis 分三批借设计思路自研，不搬代码；完整终端、插件包管理、歌词、云上传明确不借（定位冲突或维护成本）。
- **alpha.12 瘦身**：dex 是最大头，debug 开 R8（只删不用代码不改名）+ 资源收缩；FFmpeg/Python/yt-dlp 是必需载荷不动，包体下限约 60 MB 量级。aria2c 是在用功能（外部下载器开关），保留，去留待定（砍掉约省 5 MB）。
- **alpha.13 单帧导出**：历史/已完成任务入口，选时间点预览，JPG/PNG 原始分辨率导出到相册 `Pictures/TideDL`，FFmpeg 双 seek 保帧精度。
- **alpha.14 稳定性**：审计挖出播放列表批量只下第一条、删运行任务卡死队列、解析暂停变取消、重试次数上限、图片截断误判成功等确定性 bug 并修复；Cookie 临时文件与域名注入收紧；进度回调节流。数据库升 v5，覆盖升级无碍，退回旧包打不开库。
- **alpha.15 M2-lite**：不引入 gallery-dl，Pixiv 单作品走 ajax 取每页 original 原图进图片网格，pximg 带 Referer 且只发 pximg 域，登录作品复用加密 Cookie，ugoira 如实提示不支持；Danbooru 单帖取 `file_url` 原图，隐藏帖不拿缩略图冒充。接口形态未经真机验证（开发机网络被两站 403）。

## 架构与关键决策

- **Seal 分叉**：保留 Seal 完整提交历史与署名（Contributors 多源于此），不删历史；不使用 Seal 名称与图标；GPL-3.0 开源。绝不向 上游 JunkFood02/Seal 推送。
- **原生图片链路**：Kotlin/OkHttp 图片下载器与视频共享并发预算与 Room 状态机；Cookie 请求头只发匹配域名，跨域重定向剥离。
- **gallery-dl 延期**：完整引入有许可证组合、Python 入口、热更新三道门槛；M2-lite 先用原生链路覆盖单作品/单帖。2026-12-21 同类项目 Sleeve 用 Chaquopy 嵌入 gallery-dl，证明 Android 可跑，评估记录在 `docs/archive/sleeve-gallerydl-2026-12-24.md`，将来做批量时再实测。
- **Cookie 红线**：Keystore AES/GCM 加密存储，明文不落盘、不进备份、不进失败记录；临时 cookies.txt 用后覆盖删除；备份只记元数据。敏感帖需登录 Cookie，与 yt-dlp 版本无关。
- **YouTube 反爬**：不留假开关。PO Token 需 Node/Deno（只有 QuickJS）未内置，curl-cffi 随包 Python 无此库；已做失败分类引导与本地统计。
- **构建**：本地 Gradle 在原开发环境结构性阻塞，全部编译走 GitHub Actions 云构建（`.github/workflows/tidedl-debug.yml`）。

## 未完成事项

- alpha.15 真机确认（Pixiv 多页预览/原图、登录作品、Danbooru 单帖）与发布决定。
- 作者主页 / 标签 / 收藏批量下载；ugoira 动图；safebooru；Pixiv `/i/` 短链。
- aria2c 去留（砍掉约省 5 MB，代价是外部下载器选项）。
- CONTRIBUTING：草稿在 `docs/archive/CONTRIBUTING_DRAFT.md`，未推到仓库根目录。
- FlClash 借鉴的弹簧动效方案（`docs/archive/UI_MOTION_PLAN_FLCLASH.md` 与动效原型 HTML），未落地。
- PO Token、curl-cffi、完整终端/插件/歌词/云上传：明确不做或未做，不要假装支持。

## 恢复开发指引

1. 克隆本仓库，先读本文、`docs/archive/DEVELOPMENT_PROCESS.md` 与最近一轮报告（`docs/archive/FIX_ROUND15_REPORT.md`）。
2. 一轮一个 alpha：纯逻辑放 `tidedl-core` 并加测试；同步 core 时只同步 `src/`，不要覆盖仓库内 `tidedl-core/build.gradle.kts` 变体。
3. 升 `Version.Alpha(0,1,0,N)` 与 versionCode（arm64 实际 = base + 2），提交推 main。
4. 触发云构建 `tidedl-debug.yml`，下载制品后核对包名 `com.tidedl.app.debug`、versionCode、证书指纹、大小、SHA-256、包内 yt-dlp 版本，再交付真机验收。
5. 真机确认后才发 Release（tag `v0.1.0-alpha.<N>`，arm64 包），并同步 README。
6. 红线：Cookie 明文不落盘；新 UI 查主按钮可见、滚动、键盘遮挡；不恢复已删除的上游 README/CONTRIBUTING 原版；不向 上游推送。
