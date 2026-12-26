# TideDL 第十二轮交付报告（FIX_ROUND12）

日期：2026-12-12 CST
状态：已构建并验证，**未发 GitHub Release**，等用户真机确认。
范围：YTDLnis 借鉴第三批下半（alpha.11）：YouTube 反爬套件。
借鉴方式：只借设计思路、自研实现，未引用 YTDLnis / BGUtils 代码。

## 评估结论（父代理实测，本轮未重复实测）

### 现状

- youtubedl-android 0.18.1（io.github.junkfood02 fork），随包
  `lib/arm64-v8a/libqjs.so` QuickJS（alpha.10 APK 实测 916,104 字节），
  内置 yt-dlp 2026.12.06，随包 Python 3.12（实测无 curl_cffi /
  brotli / websockets），Cookie vault 加密 + WebView 登录。
- DownloadUtil 无 player_client 覆盖（仅 `youtube:skip=translated_subs`）。

### 本机实测（同款 yt-dlp 2026.12.06、无 Cookie、经本机代理、桌面无 JS 运行时）

- 4 条公开视频（aqz-KE-bpKQ、dQw4w9WgXcQ、jNQXAC9IVRw、
  e-ORhEE9VVg）全部 probe 成功，最高 2160p，未触发 bot 检测 /
  PO Token 要求；仅警告无 JS 运行时部分格式可能缺失——手机端有
  QuickJS，此警告不应出现。
- **边界**：本机代理 IP 与用户手机网络不同，不能推断手机端不触发
  bot 检测。手机端实际失败形态正是本轮统计要收集的数据。

### player_client 对照（dQw4w9WgXcQ）

- 默认：401+251 / 2160p，最好。
- android_vr：明确警告 https 格式需要 GVS PO Token，只剩 360p。
- web_safari：无可用格式报错。tv：连接被关报错。
- 结论：**不做 player_client 覆盖/自动切换**，默认即最优，
  强行切换只会降画质或直接失败。

### 未做项及原因

- **PO Token 本地生成**：BGUtils 式本地服务需 Node/Deno 跑
  BotGuard JS 生成 token；TideDL 随包只有 QuickJS（非 Node 兼容
  运行时），无 Node/Deno。引入需新增运行时（体积数十 MB 级）、
  常驻服务、跟随上游 BotGuard 变动维护，且 token 与 IP/会话
  绑定、生成失败面大。本轮不落地、不预留假开关。
- **curl-cffi**：随包 Python 3.12 无 curl_cffi，
  `yt-dlp --list-impersonate-targets` 全部 unavailable；要支持需
  重打 youtubedl-android Python 包（上游 fork 维护），本轮不做。
- **player_client 切换**：见上，默认最优，切换有害。

## 本轮落地（做实三件）

### 1. YouTube 失败分类与定向引导

- core 新增 `YoutubeFailureClassifier`
  （`tidedl-core/.../engine/YoutubeFailure.kt`）：输入错误文本，
  输出 10 类枚举 BOT_CHECK / LOGIN_REQUIRED / PO_TOKEN_REQUIRED /
  AGE_RESTRICTED / REGION_BLOCKED / PRIVATE_OR_REMOVED /
  RATE_LIMITED / NETWORK / FORMAT_UNAVAILABLE / UNKNOWN。
  大小写不敏感、弯引号归一化，顺序先具体后通用（PO Token 先于
  伴随的 403；「Sign in to confirm you're not a bot」判 BOT_CHECK
  不判 LOGIN；「Private video. Sign in if…」判 PRIVATE；
  地区先于通用 not available；裸 403 判 UNKNOWN 不误导查网络）。
  只对 YouTube 链接启用（youtube.com 及子域含 music.、youtu.be、
  youtube-nocookie.com，复用 SiteCatalog 判定；X/bilibili/仿冒
  域名不误判）。
- app 定向提示（中文 strings，中英双份）：失败链接卡与任务详情
  弹窗两处，在通用错误外加一行：BOT_CHECK/LOGIN → 去 Cookie 页
  登录 YouTube 并打开 Cookies 开关后重试；PO_TOKEN → 说明要求
  PO Token、导入登录 Cookie 可能绕过、更新 yt-dlp；AGE → 需登录
  且账号满龄；REGION → 地区限制换网络/代理；RATE_LIMITED →
  稍后再试、降低并发；FORMAT → 更新 yt-dlp 或换格式；NETWORK →
  查网络重试；PRIVATE → 私人/已删除无法下载；UNKNOWN 不显示
  定向提示（失败卡回落原有 Cookie 失效提示）。
- 失败链接存储不新增分类字段：展示时由保存的原因摘要再分类
  （原因已脱敏截断 300 字，yt-dlp 关键报错在前段，足够命中；
  统计计数则在记录时用未截断原文分类）。

### 2. 本地失败统计

- 统一入口 `FailedLinkStore.record`：下载/probe/订阅失败都经
  那里，YouTube 链接在此一并计数（图片子任务合成原因不计）。
  只存分类计数 + 最近失败时间到 MMKV，不存链接/标题/凭据，
  不上传；无痕模式开启时不记录（与失败链接同口径）。
- 口径：只记失败（每次失败 +1，同一链接重试再失败再 +1），
  成功不计数，因此无失败率分母，页面只展示次数。
- 故障排查页可见：各分类次数、总计、最近失败时间、清零按钮，
  并注明仅本地不上传、无痕不记。

### 3. 故障排查页 YouTube 环境信息

- 新增 YouTube 区：yt-dlp 版本 + QuickJS 随包说明（签名/n 挑战
  解密开箱可用）；如实一行说明 PO Token 生成与 curl-cffi 未
  内置、当前办法是导入登录 Cookie，避免用户误以为有。

## 现在 YouTube 能下到什么程度、卡点在哪

- 公开视频（无登录态）：评估实测默认客户端可到 2160p，QuickJS
  随包保证签名/n 挑战解密，格式完整性优于桌面无 JS 环境。
- 卡点按概率：① 手机网络 IP 触发 bot 检测（本机代理未触发，
  手机端未知）→ 登录 Cookie 是当前解法，提示已定向引导；
  ② 个别视频/客户端要求 PO Token → 无本地生成，登录 Cookie
  可能绕过，不保证；③ 年龄/会员/地区/私人 → 账号与网络问题，
  非反爬手段可解，提示已说明；④ 限流 → 等待/降并发。
- 本轮统计就是为了把「卡在哪」从猜变成数据：用一段时间后看
  故障排查页各分类次数，再决定是否值得上 PO Token。

## 下一步真上 PO Token 需要什么（供决策，未启动）

- 运行时二选一：(a) 随包引入 Deno/Node（体积数十 MB 级、
  多 ABI 打包、与现有 Python/QuickJS 并存的启动与内存成本）；
  (b) WebView 生成方案（用系统 WebView 跑 BotGuard JS，
  省体积但各 ROM WebView 版本/行为不一、后台生成可靠性差）。
- 常驻/按需服务：token 生成服务生命周期、与 yt-dlp 的
  `--extractor-args youtube:po_token=...` 衔接、token 缓存与
  过期刷新、与 Cookie 登录态的绑定一致性。
- 持续维护：BotGuard/PO Token 协议随 YouTube 上游变动，
  需要跟随 BGUtils/yt-dlp 社区节奏更新，失败时要能降级回
  现有路径而不是整体下不了。
- 前置条件：先看本轮统计——若 PO_TOKEN_REQUIRED / BOT_CHECK
  在用户手机上实际占比高，再投入；若主要是登录/地区/网络，
  上 PO Token 也解决不了。

## 测试与云构建

- tidedl-core 本地测试 **1531/1531**（1475 + YoutubeFailureTest 56：
  每类真实 yt-dlp 英文报错样例、大小写、弯引号、空/未知、
  非 YouTube 不误判、统计记录/编解码/容错）。
- 提交：`66b3b3be`，已推送 Muse-TideDL/TideDL main。
- 云构建 run https://github.com/Muse-TideDL/TideDL/actions/runs/48959515722
  **success**（含 Robolectric 单测；head 66b3b3be）。
- 产物目录：`~/workspace/tidedl/build-check/debug-apk-fix-round12/`

arm64 交付包实测（解析 AndroidManifest/签名块 + openssl 核证书）：

| 项 | 实测值 |
|---|---|
| 文件 | `TideDL-0.1.0-alpha.11-generic-arm64-v8a-debug.apk` |
| 大小 | 89,284,686 字节 |
| SHA-256 | `3f22406c31b73a59d0553d09a6667dac07b6a9196287a2c82bd063823bbc0b00` |
| 包名 | `com.tidedl.app.debug` |
| versionCode | `1000212`（base 1_000_210 + arm64 ABI 2） |
| versionName | `0.1.0-alpha.11-debug` |
| 证书 SHA-256 | `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` |
| 包内 yt-dlp | `res/raw/ytdlp` SHA-256 `72dc239e…b26d`，与 alpha.10 相同，即 2026.12.06 |
| 包内 QuickJS | `lib/arm64-v8a/libqjs.so` 916,104 字节（与评估一致） |

证书与 alpha.10 相同、versionCode 已递增，**可直接覆盖安装**。

## 真机验收步骤

1. 覆盖安装 alpha.11，确认版本 `0.1.0-alpha.11-debug (1000212)`，
   原有任务/设置保留，下载按钮仍粘性可见。
2. 下一个公开 YouTube 视频，应正常下载；设置 yt-dlp 版本仍为
   2026.12.06。
3. 故障排查页（设置 → 故障排查）：应有 YouTube 区，显示
   yt-dlp 版本 + QuickJS 说明、PO Token/curl-cffi 未内置说明、
   失败统计（初始为空或已有计数）。
4. 制造一次 YouTube 失败（如断网下 YouTube 链接，或下私人/
   年龄限制视频）：失败链接卡与任务详情应出现对应中文定向
   提示；故障排查页对应分类计数 +1、最近失败时间更新。
5. 点「清零统计」应清零并 toast；开启无痕模式后再制造失败，
   统计不应增加。
6. 回归：X 图文混合下载、图片网格、快速下载、分享卡、侧边栏、
   暂停/继续、定时、裁剪、订阅、烧录、长标题、备份恢复不受影响。

## 未验证项

- 手机网络下 YouTube 是否触发 bot 检测 / PO Token 要求，
  本机实测不能推断，待用户真机 + 本轮统计数据。
- 定向提示与统计 UI 的真机观感、失败分类对真实手机端报错
  文本的命中率，待真机确认（单测样例为 yt-dlp 英文报错形态）。
- 未发 GitHub Release，等用户真机确认后再决定。
