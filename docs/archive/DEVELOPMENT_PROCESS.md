# 拾潮 TideDL 开发流程文档

> 记录截至 2026-12-12，alpha.11 已正式发布。本文是长期开发手册：项目是什么、怎么构建、怎么发版、踩过哪些坑、下次动手前先看什么。逐轮细节见 `~/workspace/tidedl/` 下各报告，本文只留可复用的流程与结论。

## 1. 项目定位

- **拾潮 TideDL**：Android 视频 / 音频 / 图片下载器，基于 Seal（JunkFood02/Seal，GPL-3.0）二次开发，独立项目，不使用 Seal 名称与图标。
- 引擎：yt-dlp（视频/音频）+ 原生 Kotlin/OkHttp 图片下载器；gallery-dl 延期 M2（方案 B，用户已定，不重开）。
- 差异化（不能丢）：图文混合帖视频+图片一次下、图片缩略图网格勾选与原图、纯图片帖兜底、中文长文件名字节预算、流程简洁。
- 已定事项（不重开）：名称拾潮 TideDL、GPL-3.0 开源、Android 优先 iOS 延后、gallery-dl M2。
- 仓库：https://github.com/Muse-TideDL/TideDL 。
- 本地副本：`~/workspace/tidedl/build-check/seal-copy/`；核心库：`~/workspace/tidedl/tidedl-core/`；上游只读克隆：`~/workspace/tidedl/upstream-seal/`（勿改、勿推）。
- 当前版本：v0.1.0-alpha.11 已发布（arm64 + universal）；README 已更新到 alpha.11；CONTRIBUTING（R-26）仍缺失，可选补。
- Contributors 很多是因保留 Seal 完整提交历史（约 1488 个提交，上游作者占大头），按 GPL 保留署名，不删历史。

## 2. 构建与发包流程（核心）

本地 Gradle `assembleDebug` 结构性阻塞（沙箱拦截回环 TCP，daemon 握手失败），**不要重试本地 Gradle / other_tcp**。全部编译验证走 GitHub Actions 云构建。

每轮标准流程：

1. **定范围**：一轮一个 alpha，范围先说清；大批次拆两个 alpha，用户批准后连续推进。
2. **改代码**：在 seal-copy 改 app，纯逻辑放 tidedl-core 并加测试。同步 core 到 seal-copy 时只 rsync `src/`，**不要覆盖仓库内 `tidedl-core/build.gradle.kts` 变体**（曾因此构建失败）。
3. **本地测试**：跑 tidedl-core 测试（alpha.11 时 1531/1531），新逻辑必须加测试。
4. **升版本**：`Version.Alpha(0,1,0,N)` 递增 + `app/build.gradle.kts` versionCode 同步（check 会校验）；arm64 实际 versionCode = base + 2。
5. **提交推送**：推 Muse-TideDL/TideDL main，绝不推上游。git push 用 gh CLI 登录（带 workflow scope）；保存的 PAT 只能走 api.github.com，**不能驱动 git push**。
6. **云构建**：只触发 `.github/workflows/tidedl-debug.yml`（workflow_dispatch，JDK 21 + Android SDK，assembleGenericDebug，上传 debug-apk 制品）。不要跑上游 android.yml / android_ci.yml。
7. **下载验证**（缺一不可再发用户）：制品下载到 `~/workspace/tidedl/build-check/debug-apk-fix-round<N>/`，用 aapt/apksigner 核对包名 `com.tidedl.app.debug`、versionCode 递增、证书指纹等于固定值、记录大小与 SHA-256、包内 yt-dlp 版本。
8. **交付**：发 arm64 包给用户（覆盖安装），说明改了什么、怎么验收、未验证项；写轮次报告 `~/workspace/tidedl/FIX_ROUND<N>_REPORT.md`。
9. **Release**：用户确认真机可用后才发。tag `v0.1.0-alpha.<N>`，资产传 arm64 + universal，发布后核对资产大小，更新 README。

### 签名（血泪教训）

- 早期每轮云构建现生成随机 debug 证书，覆盖安装被拒（INSTALL_FAILED_UPDATE_INCOMPATIBLE），手机停在旧包，症状和没修一样。
- alpha.2 起固定 debug keystore 提交进仓库根目录（用户选方案 A），debug-only `tidedlDebug` 签名配置，release 不动。证书 SHA-256 指纹：`1C2990D3…BC981B`。
- 此后每轮必须同指纹 + versionCode 递增，才能覆盖安装；指纹变了先停下修构建，不要发包。
- 换签名那一次必须先卸载旧包（数据/Cookie 清空），要提前说清。

## 3. 协作与验收流程

- 用户是动手型：计划定了指令短而果断（「选 A，现在就构建」「继续第三批」），出问题给完整日志。报告用直接实用的中文：产物、测试/构建结果、阻塞点、下一步。
- **真机是最终真相**，云构建成功不等于能用。用户手机 Android 12、arm64。只能用户跑的检查合并成短清单，不要逐项催问，不要攒太多轮不验收就一直往前发。
- 诊断先于修复：症状变化先定位根因再开新一轮，不盲修。承认上一轮引入的新问题（如图片显性化导致三连 probe、加元素挤掉下载按钮）。
- 新 UI 元素上线前检查：主按钮可见可点、内容可滚动、键盘不遮挡、安全区 insets。
- 功能借鉴（如 YTDLnis 三批）：先出路线图分批，用户批准一批做一批；只借设计思路自研，不搬代码；与简洁定位冲突或维护爆炸的不借（完整终端、插件包管理、歌词、云上传）。

## 4. 关键技术结论与坑

- **侧边栏点不动**：预设下载后 `sheetState` 粘在 Configure，AppEntry 组合期守卫把导航弹回 HOME。修复：hideDialog 重置为 InputUrl + 守卫移入 LaunchedEffect。抽屉先导航再后台关闭。
- **入队无反应**：主线程同步 Room DAO 抛异常逃逸，协程静默死亡。所有入队/DAO 走 IO，失败要 toast，不要静默。
- **中文长文件名 Errno 36**：文件名上限 255 字节，中文一字 3 字节。标题预算必须预留 `[id]`、格式后缀、`.part-FragN`；`--trim-filenames` 是字符截断，不能用。FilenameBudget 守卫改写自定义模板。
- **点击慢**：重复 probe 是主因。单次 dump 同源复用 VideoInfo + 原始 JSON，ProbeCache 5 分钟缓存，入队跳过二次 fetchInfo，点击立即给反馈。yt-dlp 每次起 Python 进程，单次 probe 秒级是下限。
- **图片入口**：功能藏在格式页等于没有。下载类型显性加「图片」，粘贴即识别横幅，纯图片 probe 失败落图片流程，混合帖预设不静默丢图。
- **X 敏感帖下不了**：游客 token 拿不到敏感视频，与 yt-dlp 版本无关；需登录 Cookie（WebView 登录导入 + 打开 Cookies 开关）。非敏感帖游客可下，已用 Meta 链接对照验证。
- **YouTube 反爬**：内置 yt-dlp 2026.12.06 + QuickJS；player_client 覆盖实测更差不做；PO Token 需 Node/Deno（只有 QuickJS）未内置；curl-cffi 随包 Python 无此库。已做失败分类引导 + 本地失败统计，先攒真实数据再决定重型方案。不留假开关、不假装支持。
- **Cookie 红线**：Keystore AES/GCM 加密存储，明文不落盘、不进备份、不进失败记录；临时 cookies.txt 用后覆盖删除；备份只记档案元数据，恢复后重新登录。
- **数据库**：Room TideDlDatabase 已升 v4（任务/改名/定时/订阅），迁移加列保旧数据，真机升级需验收。
- **后台任务**：定时与订阅用 WorkManager，不申请精确闹钟；厂商省电可延迟但不丢任务，界面明示。

## 5. 版本演进速览

| 版本 | 内容 |
|---|---|
| alpha.1 | 首个预览 Release（重品牌、stage-1、图片下载器） |
| alpha.2 | 侧边栏修复 + 固定签名 + yt-dlp 2026.12.06 |
| alpha.3 | 中文长文件名字节预算 |
| alpha.4 | 图片入口显性化 + 潮汐风界面 |
| alpha.5 | 点击响应优化（去重复 probe + 缓存） |
| alpha.6–7 | YTDLnis 第一批：快速下载、分享卡、失败链接、重复检查、备份恢复、文件名预览、Cookie 过期、更新检查 |
| alpha.8–9 | 第二批：队列滑动/真暂停、播放列表批量、改名、定时、裁剪、自动化 Intent（+下载按钮修复） |
| alpha.10–11 | 第三批：订阅源、字幕烧录、YouTube 失败分类与统计 |

## 6. 下次动手前检查单

1. 读本文 + 最近一轮报告 + `~/MEMORY.md` 的 TideDL 摘要。
2. 确认 seal-copy HEAD、工作区干净、版本号与指纹预期。
3. 范围与用户确认（一轮一个 alpha），真机待验项先合并清单。
4. 按第 2 节流程走完：测试 → 升版本 → 推送 → 云构建 → 下载验证 → 交付报告。
5. 用户确认后才发 Release 并同步 README。
