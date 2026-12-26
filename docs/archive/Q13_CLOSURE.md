# TideDL Q-13 闭合记录

- 日期：2026-12-07
- 背景：`M1_INTEGRATION.md` §3 准入条件 6、§9 Q-13；`M1_REPORT.md` §9 第 3 步。
  Q-13 原文：`YtDlpEngine.buildCommandArgs` 未覆盖 `-S`、`--concurrent-fragments`、
  aria2c、`--download-archive`、SponsorBlock 等参数；缺口闭合是进入阶段 1 的准入条件之一。
- 对照源（只读）：`~/workspace/tidedl/upstream-seal/app/src/main/java/com/junkfood/seal/util/DownloadUtil.kt`
  （`downloadVideo`、`addOptionsForVideoDownloads`、`addOptionsForAudioDownloads`、
  `applyFormatSorter`、`toFormatSorter`、`enableAria2c`、`useDownloadArchive`）
  与 `PreferenceUtil.kt`（`getSponsorBlockCategories` 返回字符串，默认 `"default"`）。
- 状态：**Q-13 命名缺口已闭合**。`buildCommandArgs` 仍不是执行参数的唯一来源：
  下表“仍走 DownloadUtil”一栏的项需要 VideoInfo、文件路径或执行期上下文，
  纯参数映射层没有——按 `M1_INTEGRATION.md` §3 条件 6 的另一半（“显式列为仍走
  `DownloadUtil` 的字段”）处理。阶段 0 的禁令不变：不得把 `buildCommandArgs` 的
  输出直接交给 `YoutubeDL.execute`，执行仍走 `DownloadUtil.downloadVideo`。
- 本次未碰 Gradle、未碰 `other_tcp`（用户 2026-12-07 03:01 已叫停 Gradle/回环重试，
  本次工作全程只用 kotlinc + JDK 21 跑纯 Kotlin 测试）。

## 1. 本次补齐的映射

| Seal 侧（DownloadUtil） | TideDL 侧（DownloadOptions → buildCommandArgs） | 规则 |
|---|---|---|
| `applyFormatSorter`：无 `-f` 时 `-S <排序器>`，排序器由 `toFormatSorter()`（视频格式/分辨率/音频预设）算出 | `formatSorter: String?` → `-S <排序器>` | 仅 `selectedFormatId == null` 时生效，显式 `-f` 优先；空白忽略。排序器字符串由调用方偏好映射层算出，本模块只透传 |
| `enableAria2c()`：`--downloader libaria2c.so` | `useAria2c: Boolean` | 为 true 时传；与并发分片互斥，aria2c 优先（与 Seal 的 if/else 一致） |
| `--concurrent-fragments <N>`（仅 `concurrentFragments > 1` 且不用 aria2c） | `concurrentFragments: Int?` | `>1` 才传；`=1`/null 不传 |
| `useDownloadArchive()`：`--download-archive <归档路径>` | `downloadArchiveFilePath: String?` | 只传路径、不碰文件；Seal 执行前的“归档已含该视频则拒绝”预查仍留在 DownloadUtil |
| `--sponsorblock-remove <分类>` | `sponsorBlockCategories: String?` | 非空白才传；Seal 默认分类字符串为 `"default"` |
| `-r <N>K`（仅限速开启且 `1..1_000_000`） | `maxDownloadRateKbps: Int?` | 超出 1..1_000_000 不传 |
| `--proxy <url>` | `proxyUrl: String?` | 空白忽略 |
| `-4` | `forceIpv4: Boolean` | — |
| `--restrict-filenames` | `restrictFilenames: Boolean` | — |
| `-v`（debug） | `debug: Boolean` | — |
| 视频分支恒加 `--add-metadata --no-embed-info-json --embed-chapters` | 无选项，视频分支恒加 | 与 Seal 视频分支一致（无视频片段时才加 `--embed-chapters`；本模块无片段概念，等价于恒加） |
| `--no-mtime`（恒加） | 无选项，恒加 | — |
| 音频 `--audio-format mp3/m4a` | `audioFormat: String = "mp3"` | 空白回落 mp3 |
| 音频 `embedMetadata`：`--embed-metadata --embed-thumbnail --convert-thumbnails jpg` | `embedMetadata: Boolean` | 仅 audioOnly 时生效；视频不需要（已恒加 `--add-metadata`） |
| `--write-auto-subs` + `--extractor-args youtube:skip=translated_subs`（不含机器翻译时） | `autoSubtitles: Boolean`、`autoTranslatedSubtitles: Boolean` | 仅 `subtitleLangs` 非空时生效 |
| `--convert-subs <格式>` | `convertSubtitleFormat: String?` | 只认 ass/srt/vtt/lrc，其余忽略 |
| `--write-thumbnail --convert-thumbnails png` | `writeThumbnail: Boolean` | — |

## 2. 明确仍走 DownloadUtil 的项（未映射，及原因）

| 项 | 原因 |
|---|---|
| `-P` 输出目录 / `temp:` 临时目录 / SD 卡临时目录 | 需要执行期目录（下载目录、私有目录、SD 卡 URI），纯参数层没有；`buildCommandArgs` 的 `outputDir` 只负责 `-o` 模板 |
| `--playlist-items <n>` / `--no-playlist` | 需要 VideoInfo/播放列表上下文（单条目 vs 整单）；`-I` 范围已映射，两者不是同一选项 |
| `--download-sections` 视频片段、`--split-chapters` 章节切分 | 需要 `videoClips` / 章节切分开关与配套输出模板（`OUTPUT_TEMPLATE_CHAPTERS/SPLIT/CLIPS`），纯参数层没有 |
| `--replace-in-metadata title .+ <新标题>` | 需要用户改标题输入（`newTitle`），属执行期字段 |
| 音频 `--parse-metadata`（发行年/专辑/音轨号） | 需要知道是否播放列表（两套模板二选一），纯参数层没有该上下文 |
| 裁剪封面 `--config <配置文件>` | 需要先把裁剪命令写进临时配置文件，属执行期文件操作 |
| 归档预查（归档已含该视频则拒绝下载） | 执行前读归档文件内容比对 `extractor + id`，不是参数映射 |
| 私有目录 / 私有模式的路径与入库分支 | 执行期路径与入库决策，不在参数层 |

## 3. 改动的文件

- `tidedl-core/src/main/kotlin/com/tidedl/core/engine/Engine.kt`：
  `DownloadOptions` 新增 15 个字段（全部有默认值，默认行为 = M1 原行为，
  另加两项 Seal 恒加项：视频 `--add-metadata/--no-embed-info-json/--embed-chapters` 与全局 `--no-mtime`）。
- `tidedl-core/src/main/kotlin/com/tidedl/core/engine/YtDlpEngine.kt`：
  `buildCommandArgs` 实现上述映射，KDoc 写明映射表与仍走 DownloadUtil 的项。
- `tidedl-core/src/test/kotlin/com/tidedl/core/engine/EngineArgsTest.kt`：
  新增 Q-13 测试 24 项（含边界：`-S` 被显式 `-f` 压住、aria2c 压住并发分片、
  并发分片 `=1` 不传、限速 `0` 与 `2_000_000` 越界不传、非法字幕转码格式不传、
  含机器翻译时不加 `skip=translated_subs`、音频分支不加视频恒加项）。
- 本文件；`M1_INTEGRATION.md` §9 Q-13 行状态更新为已闭合。

## 4. 验证

命令：`PATH=~/workspace/tools/jdk-21.0.13.1+2/bin:~/workspace/tools/kotlinc/bin:$PATH`
`cd ~/workspace/tidedl/tidedl-core && ./run_tests.sh`（kotlinc 2.0.20 + JDK 21）

| 套件 | 通过/总数 |
|---|---|
| LinkRouterTest | 214/214 |
| NamingTemplateTest | 21/21 |
| TaskStateMachineTest | 37/37 |
| EngineArgsTest | 59/59（M1 为 35，新增 24） |
| KernelUpdaterTest | 18/18 |
| CookieStoreTest | 71/71 |
| NativeImageExtractorTest | 91/91 |
| PreviewModelTest | 36/36 |
| **合计** | **547/547，0 失败**（M1 为 523/523） |

## 5. 下一步（仍按 M1_REPORT.md §9）

1. 构建环境仍阻塞（Gradle assembleDebug 未跑通，用户已叫停本机重试）——
   换有正常 Java TCP 权限的开发机，或用户确认 `other_tcp` 设置生效并重启会话后重验。
2. 按阶段 0 接壳：tidedl-core 接入 Seal 壳，先跑通预览 → 入队 → 下载 → 入库最小闭环（真机）。
   接壳时 `DownloadPreferences` → `DownloadOptions` 的一次性映射（M0_INVENTORY I-14）
   可直接用本次新增字段；Q-13 不再是接壳的前置缺口。
3. 阶段 1 准入条件 6 现已满足；其余 5 条（Room 建表、状态映射纯函数、id 映射表、
   `enqueueFromBackup` 开关、并发数 3）仍待做。
