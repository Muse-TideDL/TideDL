# M0 · gallery-dl 可行性评估 — TideDL（拾潮）

> 日期：2026-12-06 · 状态：**已决策（见 §0）** · 评估范围：只做调研与决策，不改代码、不发布、不上传账号/Cookie/密钥
> 依据：计划书 `~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`（v1.0，2026-12）；
> 上游 Seal 快照 `~/workspace/tidedl/upstream-seal/`（只读参考）；gallery-dl / youtubedl-android / Chaquopy 官方文档与 PyPI（2026-12-06 核实）。
> 本文件中的“实测”一词只用于已核实的上游事实；**凡未在真机上跑过的数字均明确标注为“估算 / 待 M0 实测”**，不得当作承诺。

---

## 0. 决策（先说结论）

### 最终方案：**B — 降级方案**

**M1（MVP，第 2–5 周）不做 gallery-dl。先用 yt-dlp 覆盖混合帖子 + 原生图站提取器补充；gallery-dl 延后到 M2，并以 §7 的三道门槛作为重返条件。**

| 选项 | 内容 | 结论 |
|---|---|---|
| A. 同运行时双引擎 | gallery-dl 与 yt-dlp 共用 youtubedl-android 的 Python 环境 | **本次否决（M1 不做）**，M2 设为有条件候选 |
| **B. 降级方案** | **yt-dlp 管混合帖子的视频部分 + 解析其 JSON 的图片字段，原生 Kotlin/OkHttp 补图片下载；图站批量延后** | **采纳，作为 M1 方案** |

### 否决 A 的三条决定性理由（按权重排序）

1. **许可证不兼容，分发即有风险 —— 最重。** gallery-dl 是 **GPL-2.0-only**（PyPI 元数据，见 §2.1）；TideDL 按计划书复用 Seal 代码，须为 **GPL-3.0**。GPLv2-only 的代码与 GPLv3 代码合并进同一个分发的 APK，属于两个不兼容的 copyleft 许可证的组合，无法用其中任一许可证单独覆盖。把 gallery-dl“打进 APK 一起发”这条路在法务澄清前不能走。运行时由用户自行下载的规避说法同样未经验证，不能作为 M1 的立项依据。**M2 重返 A 之前必须先拿到书面结论**（见 §7 门槛 1）。
2. **Seal 的运行时没有“跑任意 Python”的入口，A 不是“加个包”而是“改运行时”。** youtubedl-android 的公开 API 只有 `YoutubeDL.execute(YoutubeDLRequest)`（硬编码跑内置 yt-dlp 脚本）和 `updateYoutubeDL()`；它**不暴露 Python 解释器路径、不提供通用 `runPython(script, args)`**。要跑 gallery-dl，必须 fork youtubedl-android（或在 TideDL 内复刻其解压/初始化逻辑、用 `ProcessBuilder` 直接调其私有的 Python 二进制）。这是一条需要长期跟随上游的分叉维护线，不是配置项。
3. **gallery-dl 没有 yt-dlp 式的热更新，A 要自研更新器 + 自研进度通道。** yt-dlp 靠 `updateYoutubeDL(STABLE/NIGHTLY/MASTER)` 在应用内换二进制；gallery-dl 上游只提供 PyPI wheel / Codeberg tarball，没有应用内更新协议。A 需要自研“下载 wheel → 校验哈希 → 解压到内部存储 → 加入 `PYTHONPATH` → 失败回滚上一个版本”的更新器，以及解析 gallery-dl 日志/JSON 输出做预览与进度的通道（它没有 yt-dlp 那种结构化进度回调）。这两件都是 M1 关键路径之外的新系统。

其余因素（包体积、启动、内存）本身**不足以否决 A**——gallery-dl 体积很小（§3）——但上述三条叠加后，A 的真实成本是“**2–4 周额外工作 + 一条长期 fork + 一个待澄清的法律问题**”，会直接挤占 M1 的 P0 闭环。B 则把 M1 的图片能力收敛到“已验证的 yt-dlp + 少量原生代码”，3–5 天可落地（§8）。

### B 能覆盖什么、不能覆盖什么（诚实边界）

| 场景 | B 的覆盖 | 备注 |
|---|---|---|
| X / Twitter 混合帖（视频 + 图片） | ✅ 视频走 yt-dlp；图片走原生提取（见 §8.1） | yt-dlp 对纯图片推文会报 `Media #N is not a video` / `No video could be found in this tweet`，这是预期行为，B 靠 JSON 的 `thumbnails` 字段兜底，不是修 yt-dlp |
| Instagram 单帖 / 轮播（公开） | ⚠️ 部分：封面与首图可用 `--dump-json` 的 thumbnails 兜底；**完整轮播原图不可靠** | 需登录内容同样依赖 Cookie；M1 界面必须如实标注“可能不完整”，不得承诺全量 |
| 直接图片链接（jpg/png/webp/gif、图床直链） | ✅ 原生 OkHttp 直接下载 | 无需任何 Python |
| 视频帖子的封面/缩略图 | ✅ `--write-thumbnail`（Seal 已有） | 已有能力，复用 |
| **Pixiv 作者主页 / 标签 / 收藏批量、Danbooru/Gelbooru、DeviantArt、ArtStation、MangaDex、Reddit 图集等** | ❌ **M1 不覆盖** | 这正是 gallery-dl 的 100+ 站点价值所在，**明确延后到 M2，不伪装成已支持**；M1 对这类链接应给出可读提示 + “M2 支持”说明，而不是静默失败或下缩略图冒充原图 |

---

## 1. 先纠正一个前提：Seal 用的不是 Chaquopy

计划书 §6 与本次任务描述中的“youtubedl-android 内嵌 Python（如 Chaquopy 或类似）”这一表述**不准确**，评估以实测代码与上游文档为准：

| 项目 | 实际情况（已核实） |
|---|---|
| Seal 依赖 | 上游快照 `gradle/libs.versions.toml`：`youtubedlAndroid = "0.17.3"`，坐标已改为 JunkFood02 的 fork：`io.github.junkfood02.youtubedl-android:library / :ffmpeg / :aria2c`（原 `com.github.yausername.youtubedl-android`）。`App.kt` 启动时依次 `YoutubeDL.init()`、`FFmpeg.init()`、`Aria2c.init()` |
| Python 实现 | **Termux 项目交叉编译的 CPython**，非 Chaquopy。0.17.1（2024-10）起从 Python 3.8 升到 **3.11.10**；上游 README 仍写着 “python 3.8”，是**过期文档**，以 release 说明为准 |
| 打包形态 | 每 ABI 一份 `jniLibs/<abi>/libpython.zip.so`（stdlib 压缩包）+ `libpython.so`（解释器）；yt-dlp 以 `library/src/main/res/raw/ytdlp` 的脚本形态内置；执行方式是 **Java `ProcessBuilder` 拉起 Python 子进程跑 yt-dlp 脚本**，不是进程内 JNI 调用 Python |
| yt-dlp 形态 | 使用 **lazy extractors 构建（`ytdlp-lazy`）**，目的就是减小包体积与启动开销；不要把它当成完整版 yt-dlp 来估算启动时间 |
| 与 Chaquopy 的关系 | **Seal 完全没有用 Chaquopy。** Chaquopy（17.2.0，2026-10-26；Python 3.10–3.15，默认 3.10）是一条**另一条**路线：Gradle 插件 + 构建期 `pip install` 打进 APK，**无运行时更新能力**。把它作为“第二运行时”引入意味着 APK 里有两份 Python，是最差的选项（见 §4.3） |
| 清单要求 | `AndroidManifest.xml` 已有 `android:extractNativeLibs="true"`；`app/build.gradle.kts` 有 `jniLibs.useLegacyPackaging = true` 与 ABI 分包（arm64-v8a / armeabi-v7a / x86 / x86_64，另出通用包） |

**结论：所谓“复用 Seal 同款 Python 运行时”，复用的是“Termux CPython 3.11 + 子进程执行”这一整套机制，而不是一个可任意调用的 Python API。** 任何 A 方案设计都必须从这个事实出发。

---

## 2. gallery-dl 本体：核实的关键事实

核实时间 2026-12-06；版本以 PyPI 为准。

### 2.1 身份与版本

| 事实 | 数值 / 来源 |
|---|---|
| 最新稳定版 | **gallery-dl 1.32.22**（2026-12-04 发布，PyPI）；开发已迁移到 Codeberg（`codeberg.org/mikf/gallery-dl`），GitHub 为镜像 |
| 许可证 | **GPL-2.0-only**（PyPI 元数据 `License: GPL-2.0-only`；源码头同样为 GPLv2）——与 TideDL 的 GPL-3.0 存在组合分发冲突风险（见 §0 理由 1） |
| 语言与形态 | 纯 Python 命令行程序；wheel 为 `py3-none-any`（纯 Python，无平台轮子） |
| Python 要求 | **Python ≥ 3.8**（支持到 3.14）——youtubedl-android 的 Python 3.11.10 满足要求，无版本障碍 |
| 唯一运行时依赖 | **`requests >= 2.11.0`**（PyPI `Requires-Dist` 唯一必填项） |
| 依赖的依赖（requests 的依赖） | `urllib3`、`certifi`、`idna`、`charset-normalizer`，均为纯 Python wheel（`charset-normalizer` 有编译轮子可选，但纯 Python 回退可用，不构成原生依赖障碍） |
| 可选依赖 | yt-dlp/youtube-dl（HLS/DASH 视频与 `ytdl` 集成）、FFmpeg（Pixiv ugoira 转码）、PySocks（SOCKS 代理）、brotli/zstandard（压缩）、PyYAML/toml（配置）、SecretStorage（仅 GNOME keyring，Android 无关）、truststore、Jinja |
| 站点覆盖 | 官方口径 **100+ 站点**：Pixiv、DeviantArt、ArtStation、Danbooru/Gelbooru/e621、Flickr、Imgur、Reddit、Tumblr、Instagram、X/Twitter、Mastodon/Bluesky、MangaDex、Webtoon、Patreon、Kemono 等；第三方汇总称 200+，以官方 100+ 为准，不采信夸大口径 |
| 预览能力（对 TideDL 很重要） | `-g/--get-urls`（只打印 URL 不下载）、`-G/--resolve-urls`、`-j/--dump-json`（打印 JSON 元数据）、`-J/--resolve-json`、`-s/--simulate`（模拟提取）、`-K/--list-keywords`、`--no-download`——**预览链路在 CLI 层面是现成的**，与 yt-dlp `--dump-json` 对等 |
| 归档/去重 | `--download-archive`（SQLite/PostgreSQL），与 yt-dlp 的 `--download-archive` 思路相同，可复用 TideDL 的 Room 归档表做统一去重，不必依赖其 SQLite 文件 |
| 编程调用 | 除 CLI 外可作 Python 库使用：`from gallery_dl.job import DownloadJob / DataJob`，`DownloadJob(url).run()`；`DataJob(url, file=None)` 可只取元数据不下载。**但这不是稳定公开 API**（上游未承诺 API 稳定性），且在 Android 子进程模型下仍需经过 Python 入口 |
| 认证 | `--cookies <cookies.txt>`（Netscape 格式）、按站点 `--username/--password`、OAuth（Reddit 等）、配置文件 `gallery-dl.conf`（JSON）。`--cookies-from-browser` 在 Android 上**不可用**（无桌面浏览器 profile 可读，SecretStorage 亦然），必须走 Seal 已有的 WebView 登录导 Cookie 路径 |

### 2.2 与 yt-dlp 的关系（不要重复造轮子）

- gallery-dl 的视频能力是**借 yt-dlp 的**（可选依赖 `ytdl` 集成）：遇到帖子里的视频，它会调 yt-dlp 处理。反过来 yt-dlp 也有图片能力，但只限于“视频的附属图片”（缩略图/封面），**不是图集引擎**。
- 两者是互补不是替代：gallery-dl 擅长“作者主页 / 标签 / 收藏 / 漫画章节”这种**集合型**提取与按作者归档命名；yt-dlp 擅长单条媒体的格式选择与合并。这是计划书坚持双引擎的合理之处——问题只在**何时、以何种集成方式**引入，不在“要不要”。

---

## 3. 三条路径的技术评估

### 3.1 路径 (a) — 复用 youtubedl-android 的 Python 运行时跑 gallery-dl（即方案 A 的技术本体）

**可行性：原理上可行，工程上是一次 fork + 两套新系统。不是“加依赖”。**

它能成立的两个技术前提都满足：

1. gallery-dl 是纯 Python 且只要 Python ≥ 3.8，运行时已有 Python 3.11.10；
2. 其唯一运行时依赖 requests 及其传递依赖全是纯 Python，可以随 wheel 一起解压进应用内部存储。

但从“能跑”到“能作为产品功能交付”，缺三件东西，每件都要新写代码：

| 缺口 | 说明 | 工作量估计 |
|---|---|---|
| **① 通用 Python 执行入口** | youtubedl-android 不暴露 Python 二进制路径，也不提供 `runPython()`。可选做法：(i) **fork 该库**，在其 `YoutubeDL` 类旁加一个 `GalleryDL` 执行器（改动点：初始化时记录 Python 路径、把 gallery-dl 入口脚本作为新的 raw 资源或内部存储文件、复用其 `ProcessBuilder` 与进程销毁逻辑）；(ii) 不 fork 库，而在 TideDL 内用反射/复刻初始化逻辑直接 `ProcessBuilder` 调 `libpython.so`。两种做法都意味着 TideDL 要自己维护“如何启动这份 Python”的知识，一旦上游改打包结构（例如 Python 大版本升级、QuickJS 集成方式变化）就可能静默损坏 | fork + 跟随上游：首版约 1–2 周，之后每次上游升级都要回归 |
| **② gallery-dl 更新器** | yt-dlp 的更新是库内置的 `updateYoutubeDL()`（下载上游 release 的 yt-dlp 二进制替换内置脚本，支持 STABLE / NIGHTLY / MASTER 三通道，`UpdateChannel` 可传任意 URL）。gallery-dl **没有等价物**。要自研：从 PyPI（或 Codeberg release）拉 wheel → 校验哈希（PyPI 本身不签名，须在 TideDL 里硬编码期望哈希或走可信镜像）→ 解压到带版本号的内部目录 → 原子切换 `PYTHONPATH` → 保留上一版本做回滚 → 失败时回退并提示。还要处理“Python 3.11 与新版 gallery-dl 的兼容性”与“requests 版本冲突”（yt-dlp 自带网络栈不依赖 requests，但 gallery-dl 依赖它；两者共用解释器时 `sys.path` 顺序必须受控） | 约 1 周（含回滚与异常测试） |
| **③ 进度与取消通道** | yt-dlp 有 `YoutubeDL.execute(request, callback)` 的进度回调（Seal 的 `DownloaderV2` / `DownloadUtil` 已接好），且 `destroyProcessById()` 可取消。gallery-dl CLI 的进度是人类可读日志行，没有逐文件百分比回调；用 `DownloadJob` 的 Python API 虽可挂钩子，但那要求在 Python 进程内跑自定义包装脚本，进一步加深对运行时内部结构的依赖。无论哪种，都要新写“日志 → 结构化进度事件”的解析层，并处理大图集（上千文件）下的进度粒度与取消语义 | 约 3–5 天 |

**关键纠正：** 路径 (a) 的增量成本**不在包体积**（见 §3.4），而在 fork 维护、更新器与进度通道这三处。

### 3.2 路径 (b) — 独立打包第二份 Python（Chaquopy 或 Termux Python 另一份）

**结论：否决。**

- Chaquopy 17.x 是活跃且 MIT 许可的成熟方案（Python 3.13/3.14，AGP 9 支持），但它与 youtubedl-android 的 Termux Python **完全重复**：APK 里出现两份 CPython、两份 stdlib。按第三方实测，Chaquopy demo APK 本身就约 46–52 MB（仅运行时 + demo）；叠加后 TideDL 的 arm64 包将从约 41–43 MB 冲向 80 MB+ 量级，且 Chaquopy **构建期固化** gallery-dl（`pip install` 在构建机上完成），**运行时无法更新**——这恰恰丢掉了下载工具最需要的“站点规则变了能热修复”的能力。
- 自己再交叉编译一份 Termux Python 与 (a) 本质相同，只是更贵：构建链（NDK 交叉编译 CPython、打包、签名）要从零搭，收益为零。
- 只有一种情况值得重新考虑 (b)：未来某天 TideDL 决定**彻底抛弃 youtubedl-android、统一用 Chaquopy 跑 yt-dlp + gallery-dl**。那是一次架构换代，不是 M1/M2 的增量工作，且会失去 yt-dlp 热更新，必须另有补偿方案。本评估不推荐在 M1 讨论它。

### 3.3 路径 (c) — 其他方案

| 方案 | 评估 |
|---|---|
| **(c1) 运行时按需下载 Python + gallery-dl（首次用图集时下载）** | 思路来自个别 fork（如 bawaviki 的 youtube-dl-android 变体），可把 APK 体积压到最小，但首次使用要下载几十 MB 的 Python，弱网/无网即不可用，且同样绕不开 §3.1 的执行入口与更新器问题，还多了一个“下载的运行时是否可信/完整”的校验问题。**不推荐作为 M1 方案**；可作为 M2 评估 A 时的体积优化变体 |
| **(c2) yt-dlp 独立二进制（yt-dlp 官方 Linux aarch64 standalone）+ `exec()`** | 桌面端常见，但在 Android 上无系统 Python、沙箱与 `exec` 限制多，且该二进制内嵌的 Python 同样需要配套资源；与 youtubedl-android 的收益重叠、风险更高。**否决** |
| **(c3) 服务端代下 / 云端解析** | 违背计划书“本地优先、无账号、无云端转存”的产品定位，且引入服务器成本与隐私/合规风险。**否决** |
| **(c4) 纯 Kotlin/JVM 原生提取器（B 的补充部分）** | 对少量高频站点（X、Instagram、直链）用 OkHttp + JSON 解析手写提取器，见 §8。**这是 B 的组成部分，不是独立路径**；全面铺开到 100+ 站点等于重写 gallery-dl，不可行 |

### 3.4 体积、启动、内存、更新 — 分维度评估表

> 表中“实测/来源”列说明每个数字的出处；“估算”表示尚未在真机验证，M0 必须实测后才能写入验收标准。

| 维度 | 现状基线（yt-dlp / Seal） | 路径 (a) 同运行时 gallery-dl | 方案 B（M1） |
|---|---|---|---|
| **包体积增量（APK，arm64 单 ABI）** | Seal 1.13.1 arm64 约 **41–43 MB**（第三方镜像数据：Uptodown 41.07 MB；e-code 43.1 MB；APKMirror 通用包 138 MB、armv7 38.7 MB——通用包数字仅说明“不分包会很大”，不作基线）。youtubedl-android 0.18.1 引入 QuickJS 后，第三方项目报告其 per-ABI 包从约 33 MB 涨到约 50 MB，**升级 0.17.3 → 0.18.1 本身就有体积代价**，与 gallery-dl 无关，M0 需单独决策 | **APK 增量小：约 +1.5–2.5 MB（压缩后估算）**。gallery-dl wheel 963.7 kB + requests 及其依赖约 0.5 MB（wheel 形态），合计约 1.5 MB；若以源码形态内置则相近。**不要被“体积小”误导为“成本低”** | **+0 MB**。不新增任何 Python 包；原生提取器为 Kotlin 代码，增量可忽略 |
| **安装后体积增量** | — | **约 +10–12 MB（估算）**：Arch Linux 打包数据显示 gallery-dl 安装后约 11.7 MB（含文档等因素，作量级参考）；requests 另计约 1–2 MB。若走运行时下载，则 APK 不变、安装后同增 | +0 |
| **冷启动耗时** | yt-dlp 侧已用 lazy extractors 优化；Seal 计划书要求主流站点 5 秒内出预览（体验目标，非硬承诺）。Python 子进程拉起本身是主要固定成本 | **未知，待实测；预期劣于 yt-dlp**。gallery-dl 没有已验证的 lazy-extractor 构建，其提取器注册表在启动时加载量大；且同一任务若先跑 yt-dlp 再跑 gallery-dl，等于**拉起两次 Python 解释器**，固定成本付两遍。M0 验收线建议：单链接预览 P50 ≤ 5 s（含网络），与 yt-dlp 同口径对比，**不接受“gallery-dl 慢是正常的”这种无数字结论** | 与现状相同。原生提取器无 Python 拉起，X 单帖图片预览预期快于 Python 路径 |
| **内存占用** | 每个 Python 子进程独立 RSS；Seal 未公开数字 | **每并发一个 gallery-dl 进程，额外约 +30–80 MB RSS（估算，待实测）**。yt-dlp 与 gallery-dl 不能共享同一解释器进程（CLI 子进程模型），并发 2 个图集任务即可能多占 60–160 MB，低内存机型需设并发上限（建议 gallery-dl 通道并发 ≤ 2，且与 yt-dlp 通道共享总并发预算） | +0（OkHttp 在应用进程内） |
| **独立更新机制** | yt-dlp：✅ 库内置 `updateYoutubeDL(STABLE/NIGHTLY/MASTER)`，Seal `UpdateUtil.updateYtDlp()` 已接好，更新后可回读版本号并记录更新时间；Python 本体只能随 App 发版更新 | ❌ **无等价机制，需自研**（见 §3.1②）。更新粒度约 1 MB wheel/次；必须做哈希校验与回滚，否则一次坏更新会让整个图集功能停摆且无法像 yt-dlp 那样“一键回退” | ✅ 不适用——B 不引入需要更新的第二引擎；yt-dlp 更新机制不变。图站提取器的修复随 App 发版（发版周期内站点失效即不可用，需在 UI 诚实提示） |
| **站点覆盖** | yt-dlp 1000+ 站点（音视频）；图片仅限缩略图/封面 | gallery-dl 100+ 图站：Pixiv、Danbooru/Gelbooru、DeviantArt、ArtStation、Reddit、Tumblr、Instagram、X、MangaDex 等，含作者主页/标签/收藏/漫画章节 | X 混合帖图片 ✅；Instagram 部分 ⚠️；直链 ✅；其余图站 ❌（M1 明确不支持，见 §0 表格） |
| **登录 / Cookie 处理** | Seal 已有：WebView 登录 → Cookie 存数据库 → 启动时写出 Netscape 格式 `cookies.txt`（`App.kt` / `DownloadUtil.enableCookies()`）→ yt-dlp `--cookies <file>` + 可选 `--add-header User-Agent:`；代理 `--proxy`、限速、归档文件均有现成模式 | **可复用同一份 `cookies.txt`**：gallery-dl 同样接受 `--cookies <file>`（同为 Netscape 格式），且支持按站点用户名/密码与 OAuth。**但 `--cookies-from-browser` 在 Android 上不可用**，不要把桌面端文档的这条路写进 M1 需求。Cookie 按站点隔离与加密存储沿用 Seal 的 `CookieProfile` / 数据库模式；gallery-dl 的配置文件须由 TideDL 生成、不得把用户密码明文写进共享配置文件 | 与现状相同：yt-dlp 的 Cookie 路径不变；原生 X/Instagram 提取器复用同一份 `cookies.txt`（OkHttp 读文件拼 `Cookie` 请求头）或复用 WebView 的 CookieManager；**不得**为图站新建一套账号密码存储 |
| **维护成本** | 跟随 youtubedl-android（0.17.3 → 0.18.1 有 QuickJS 与体积变化）+ yt-dlp 发版节奏 | **高**：fork 的 youtubedl-android 跟随成本 + 自研 gallery-dl 更新器 + 进度解析层 + 两套提取器失效模式（yt-dlp 坏、gallery-dl 坏、两者都坏）的故障分类。粗估 **M2 投入 2–4 周首版，之后每季度约 0.5–1 周**跟随成本 | **低**：原生提取器只覆盖 2–3 个站点模式，失效时随 App 发版修；代码量小，可测试性高 |
| **失败兜底** | yt-dlp 失败 → 提示更新内核 / 换链接（Seal 已有错误分类） | gallery-dl 失败时可回退到“yt-dlp thumbnails + 直链下载”；yt-dlp 失败时 gallery-dl 的 `ytdl` 视频集成同样受影响（它依赖 yt-dlp），**两者不是完全独立的兜底**，不要写“双引擎互为备份”这种过度承诺 | yt-dlp 图片兜底失败 → 明确报错（需登录 / 无图片 / 链接失效）+ 引导用户复制原链接用浏览器打开；不静默吞掉失败 |

---

## 4. 决策的完整论证：为什么不是 A

逐条回应“支持 A 的常见论点”，避免决策被事后推翻时无据可查：

1. **“gallery-dl 只有 1 MB，顺手加上就行。”** —— 错。体积是 A 最便宜的部分；贵的是执行入口、更新器、进度通道与许可证。把“wheel 很小”等同于“集成很便宜”是本次评估要纠正的核心误判。
2. **“Python 运行时已经有了，共用就行。”** —— 错一半。运行时（解释器 + stdlib）确实已存在，但**调用它的接口不存在**。youtubedl-android 是 yt-dlp 的专用壳，不是通用 Python 壳。共用解释器 ≠ 共用调用入口。
3. **“Chaquopy 可以 pip 装 gallery-dl，换 Chaquopy 就行。”** —— 错。Chaquopy 与现有运行时重复，且失去热更新；换运行时等于重做 yt-dlp 链路，M1 承担不起。
4. **“先上 A，许可证以后再说。”** —— 错。GPL-2.0-only 与 GPL-3.0 的组合分发问题在**首次公开发布**时就已产生，不是“以后”的问题。M1 若以 GPL-3.0 发布含 gallery-dl 的 APK，法务风险从第一天就存在。
5. **“B 会让用户觉得图片功能很弱。”** —— 部分成立，但可控。B 的弱是**明确的、有边界的弱**（§0 表格），且覆盖了最高频的场景（X/Instagram 混合帖 + 直链）。A 的“强”是**不确定的强**（要先过 fork、更新器、许可证三关）。MVP 阶段应选确定的弱，不选不确定的强。

---

## 5. 方案 B 的落地步骤（M1，第 2–5 周内）

### 5.1 路由层（复用计划书 §3 的智能路由，增加图片分支）

在现有“域名与路径匹配 → 路由到引擎”的基础上加一张**图片路由表**（Kotlin 常量表，不引入新依赖）：

| 输入 | 路由 | 动作 |
|---|---|---|
| `x.com / twitter.com /status/<id>`（含图片或混合媒体） | yt-dlp（视频）+ 原生图片提取 | 先 `--dump-json` 取视频与 `thumbnails`；若报 `No video could be found` / `Media #N is not a video`，**不视为整体失败**，转图片分支 |
| `instagram.com /p/<id>/、/reel/<id>/` | yt-dlp + 原生图片提取（尽力） | 同上；轮播不完整时在预览页标注“仅能预览 N 张中的 M 张” |
| 直链图片（扩展名 jpg/jpeg/png/webp/gif/avif，或 `Content-Type: image/*`） | 原生 OkHttp | 直接下载，不经过 Python |
| 视频站链接（YouTube、Bilibili 等） | yt-dlp（不变） | 封面仍走 `--write-thumbnail` |
| Pixiv / Danbooru / DeviantArt / ArtStation / MangaDex / Reddit 图集等 | **M1 不支持分支** | 预览页明确提示“该站点图集将于 M2 支持”，提供“复制链接”按钮；**不得**尝试用缩略图冒充原图，也不得静默失败 |

### 5.2 原生图片提取器（§8.1 的实现清单，约 3–5 天）

1. **X/Twitter 图片提取**：解析 yt-dlp `--dump-json` 的 `thumbnails` 数组（每项含 `url`、`width`、`height`）；对 `pbs.twimg.com/media/<id>?format=<fmt>&name=<size>` 的 URL，把 `name=small/medium/large` 改写为 **`name=orig`** 取原图；扩展名跟随 `format` 参数；同一帖子多图按 `thumbnails` 去重后编号。无视频且无 thumbnails 时报“该推文不包含可下载的图片或视频”。
2. **Instagram 图片提取（尽力）**：同法解析 thumbnails；轮播场景下若 thumbnails 数量 < 帖子实际图片数，必须在 UI 标注不完整，不得用单张封面冒充全集。
3. **直链下载**：OkHttp 下载，复用现有任务队列、断点续传（`Range`）、限速与通知栏进度；文件命名沿用计划书模板 `{站点}/{作者}/{帖子ID}/{序号}.{ext}`，非法字符清理与同名加序号复用现有 `FileUtil` 逻辑。
4. **Cookie 复用**：图片请求复用 Seal 的 `cookies.txt`（Netscape 格式 → OkHttp `Cookie` 请求头）与代理设置；**不新建**账号体系，不存用户密码。
5. **预览页**：图片以网格展示（复用 Coil，已有依赖），勾选/全选/反选、数量与大小预估；原图判定标准是“URL 含 `name=orig` 或直链原图”，并在每张图下标注分辨率，**缩略图尺寸的图不得标注为原图**。

### 5.3 任务队列与入库（复用，不新造）

- 混合帖子拆分为“视频子任务（yt-dlp）+ 图片子任务（原生）”，但在任务页显示为**一组**，失败的单项可单独重试（计划书 §3 要求）。
- 归档去重复用 yt-dlp 的 `--download-archive` 模式与 Room 归档表；图片子任务以 `站点 + 帖子 ID + 序号` 作为去重键。
- 文件入库走现有 MediaStore / SAF 路径；图片保存后须在系统相册可见。

### 5.4 验收标准（M1 完成时必须可测）

| 验收项 | 标准 |
|---|---|
| X 纯图片推文（4 图） | 4 张原图（`name=orig`）全部下载，分辨率与原图一致，无缩略图冒充 |
| X 混合帖（2 图 + 1 视频） | 视频与图片各入队、各自可重试，任务页显示为一组 |
| Instagram 公开单图帖 | 封面/原图可下载；轮播不完整时 UI 明确标注 |
| 直链图片 | jpg/png/webp/gif 均可下载，断点续传可用 |
| Pixiv 作者主页链接 | 明确提示“M2 支持”，不崩溃、不静默失败、不下错图 |
| 包体积 | arm64 单 ABI APK 不超过 Seal 基线 + 2 MB（即约 43–45 MB，以 M0 实测基线为准） |
| 回归 | 现有 yt-dlp 视频链路成功率不下降（以 M0 基线为准） |

---

## 6. 风险与回退方案

### 6.1 方案 B 的风险

| 风险 | 可能性 / 影响 | 应对 |
|---|---|---|
| X/Instagram 改版导致 thumbnails 字段缺失或 `name=orig` 失效 | 中 / 高（图片分支整体失效） | 失败时提示“站点规则已变化”，引导用户更新 yt-dlp（热更新仍可用）；原生提取器做成**可独立开关**的模块，失效时一键降级为“仅视频”模式，不拖垮主链路 |
| Instagram 轮播原图长期拿不全，用户投诉“图片功能弱” | 高 / 中 | M1 文案诚实标注；把“Instagram 轮播全量”列为 M2 引入 gallery-dl 的**首要验收用例**，而不是泛泛的“支持图站” |
| yt-dlp 的 X/Instagram 提取器本身失效（如 2026 年多次出现的 TLS/反爬问题） | 中 / 高 | 沿用 Seal 的 yt-dlp 热更新（STABLE/NIGHTLY 通道）；B 不增加新的失效面，这是选 B 的收益之一 |
| 用户把 Pixiv 等链接当作“已支持”来用 | 中 / 中 | 不支持分支的提示文案必须在**预览页第一屏**出现，不得藏在设置里 |

### 6.2 方案 A 若在 M2 重启，其回退方案（预先写好，避免到时再议）

- **回退触发条件**：fork 原型在 M0 级测试中任一核心场景失败（见 §7 门槛 2），或许可证结论为“不可 bundled 分发”。
- **回退动作**：保留 B 的原生提取器作为**永久兜底**；gallery-dl 通道整体下线（功能开关关闭），已下载的 gallery-dl 数据目录保留、不删除用户文件；任务队列中未完成的 gallery-dl 任务自动转为“失败 + 可读原因”，不静默丢任务。
- **数据兼容**：gallery-dl 的 `--download-archive`（SQLite）与 TideDL 的 Room 归档表**不得**互相作为唯一去重源；M2 设计时即规定 Room 为准、gallery-dl archive 为辅，避免回退时去重信息丢失。

---

## 7. M2 重返方案 A 的三道门槛（全部满足才可立项，缺一不可）

| 门槛 | 具体要求 | 负责人 / 产出 |
|---|---|---|
| **① 许可证书面结论** | 就“GPL-2.0-only 的 gallery-dl 与 GPL-3.0 的 TideDL 以何种形态组合分发”取得书面结论（选项包括：整体改许可证的可行性、独立进程/独立分发是否构成“聚合”而非“组合”、运行时下载模式的合规边界）。**口头判断不算通过** | 法务 / 合规复核记录（写入 M2 立项文档） |
| **② M0 级 fork 原型通过** | 在**真机**上跑通：(a) fork 的 youtubedl-android（或等价执行器）能拉起 Python 跑 `gallery-dl -j/-g` 并返回结构化 JSON；(b) 冷启动 P50 与 yt-dlp 同口径对比数字已测出；(c) 并发 2 个图集任务的内存峰值已测出；(d) Pixiv（需登录态）/ Danbooru / X 图集三类各至少 1 条真实链接端到端下载成功 | M2 原型报告 + 真机实测数据表 |
| **③ 自研更新器通过** | gallery-dl 更新器完成：PyPI wheel 下载 → 哈希校验（期望哈希硬编码或可信源）→ 原子切换 → 保留上一版本回滚 → 更新失败自动回退且不影响 yt-dlp 通道；并通过“推送一个坏版本、验证回滚”的故障演练 | 更新器设计文档 + 故障演练记录 |

**M2 的 gallery-dl 首要验收用例**（按优先级）：Pixiv 作者主页批量（登录态）、Danbooru/Gelbooru 标签搜索、X 用户媒体时间线、Instagram 轮播全量、MangaDex 章节。M2 不以“站点数”验收，以这五个用例的端到端成功率验收。

---

## 8. 附录

### 8.1 yt-dlp 图片兜底的技术细节（B 的核心技巧，来源已核实）

- yt-dlp 的 Twitter 提取器**只提取视频/音频**：选中 `:N` 为图片时会报 `Media #N is not a video`（`twitter.py` 的类型检查）；纯图片推文报 `No video could be found in this tweet`。这不是 bug，是 yt-dlp 的设计边界。
- 但同一份 `--dump-json` 里通常带有 `thumbnails` 数组，可据此取图；X 的图片 CDN URL 形如 `https://pbs.twimg.com/media/<id>?format=jpg&name=small`，把 `name=` 改为 `orig` 即为原图（社区通用做法，需在 M0 真机验证 `name=orig` 在当前 X 策略下是否仍有效）。
- `--write-thumbnail` / `--convert-thumbnails` 是 Seal 已有能力（`DownloadUtil` 中 `createThumbnail` 分支），用于视频封面，不应与“图集原图”混为一谈。

### 8.2 上游版本快照（2026-12-06 核实）

| 组件 | 版本 |
|---|---|
| gallery-dl（PyPI） | **1.32.22**（2026-12-04），wheel `gallery_dl-1.32.22-py3-none-any.whl` 963.7 kB，sdist 778.8 kB |
| youtubedl-android（上游最新） | **0.18.1**（2024-11），含 yt-dlp 2025.11.12 + QuickJS；Seal 快照锁定 **0.17.3**（JunkFood02 fork） |
| youtubedl-android 内嵌 Python | **3.11.10**（自 0.17.1 起；README 仍写 3.8，为过期文档） |
| Chaquopy（仅作对比，未采用） | 17.2.0（2026-10-26），Python 3.10–3.15 |
| Seal（上游快照） | 1.13.1 量级；arm64 APK 约 41–43 MB（第三方镜像数据，非官方发布页数字） |
| gallery-dl 许可证 | GPL-2.0-only；Seal / TideDL 计划许可证 GPL-3.0 |

### 8.3 待 M0 实测的数字（本评估未在真机测量，以下均为空白，须补测后填入）

- [ ] youtubedl-android 0.17.3 vs 0.18.1 的 arm64 APK 体积（QuickJS 的增量）
- [ ] Python 子进程冷启动耗时（中端机，冷/热两种状态）
- [ ] gallery-dl 原型（如 M2 立项）的冷启动 P50、并发内存峰值
- [ ] X `name=orig` 与 Instagram thumbnails 在当前站点策略下的有效性
- [ ] yt-dlp `--dump-json` 在 X/Instagram 混合帖上的字段完整度

### 8.4 参考来源

- gallery-dl PyPI：https://pypi.org/project/gallery-dl/1.32.22/ （版本、依赖、许可证、wheel 体积）
- gallery-dl 上游（Codeberg，GitHub 为镜像）：https://codeberg.org/mikf/gallery-dl ；README：https://github.com/mikf/gallery-dl/blob/master/README.rst
- gallery-dl 命令行选项（预览相关 `-g/-j/-s/-K`）：https://github.com/japan04/gallery-dl/blob/HEAD/docs/options.md
- youtubedl-android：https://github.com/yausername/youtubedl-android （README、0.18.1、lazy extractors、热更新说明）
- Chaquopy 变更日志：https://chaquo.com/chaquopy/doc/current/changelog.html （17.2.0 / 17.0.0）
- yt-dlp Twitter 图片行为：https://errors.standardbeagle.com/yt-dlp/yt-dlp/media-selected-index-is-not-a-video/
- Seal 上游快照：`~/workspace/tidedl/upstream-seal/`（`gradle/libs.versions.toml`、`app/build.gradle.kts`、`App.kt`、`util/DownloadUtil.kt`、`util/UpdateUtil.kt`）
- 计划书：`~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`

---

*本文件为 M0 决策记录。M1 执行中若 §5.4 任一验收项失败，或 §6.1 的风险变为现实，须回本文件更新决策状态，不得私下改口径。*
