# TideDL 第四轮修复交付报告（FIX_ROUND4）

日期：2026-12-12 CST
状态：已构建并验证，**未发 GitHub Release**，等用户真机确认。

## 事故与根因

用户 2026-12-12 08:51 CST 在 alpha.2（1000122，Android 12）下载 X 视频
https://x.com/LunayeSSSYW/status/2130907452069876022 失败：
`Errno 36 File name too long`，多个 `.part-FragN.part` 同错，最后
`The downloaded file is empty`。

根因不是标题没截断，而是**预算没算后缀**。当时默认模板
`%(title).200B [%(id)s].%(ext)s`，yt-dlp 的 `.200B` 确实按 UTF-8 字节
把标题截到 200 字节（事故标题正好 200 字节），但落盘名还要拼：

| 部分 | 字节 |
|---|---|
| 标题（.200B 截断后） | 200 |
| ` [2130906662970253312]` | 22 |
| yt-dlp 格式后缀 `.fhls-audio-128000-Audio.mp4` | 28 |
| 分片后缀 `.part-Frag10.part` | 17 |
| **总计** | **267 > 255 上限** |

为什么不用 `--trim-filenames`：用随包 yt-dlp 2026.12.06 实测其源码
（`YoutubeDL._prepare_filename`），它是**字符**截断
（`no_ext[:trim_file_name]`），trim 到 100 字符中文名仍有 226 字节；
压到能保证字节数的值会把 ASCII 标题和末尾 `[id]` 一起截掉。故走
模板字节预算。

## 修复

提交 `26bbbc3c` — Fix long CJK filenames exceeding 255 bytes, bump to 0.1.0-alpha.3
（已推送 Muse-TideDL/TideDL main，5d04a62c..26bbbc3c）

1. **默认标题预算 200B → 140B**（`DownloadUtil.BASENAME`）：事故用例
   总长降到 207 字节（140+22+28+17），余量 48。章节标题
   `%(section_title)` 同步 200B→140B；播放列表子目录
   `%(playlist)s/`（原无上限）→ `%(playlist).150B/`。
2. **自定义模板兜底**（新增 tidedl-core `FilenameBudget.guardOutputTemplate`，
   下载执行前改写 `-o` 模板）：
   - 长文本字段（title/uploader/channel/playlist/section_title 等）
     每路径段总预算 150 字节，扣除段内字面量；其余 105 字节预留给
     ` [id]`、`.f<format_id>`、`.ext`、`.part-FragNNNNN.part`、
     字幕 `.zh-Hans.srt`、缩略图等后追加后缀。
   - 无上限字段加 `.NB` 上限；过大的 `.NB` 压到预算；字符截断 `.Ns`
     换同数值 `.NB`（ASCII 行为不变，中文按字节）。
   - 同段多长字段水位法分摊（如 `%(uploader)s - %(title)s` 不叠加溢出），
     用户设的小上限不反向放大。
   - `[%(id)s]`、`%(ext)s` 等短字段不改，id 完整保留。
   - 旧版已存入偏好的 `%(title).200B [%(id)s].%(ext)s` 会被改写为
     `%(title).146B [%(id)s].%(ext)s`，无需用户改设置。
3. **图片/命名段同风险修复**：图片文件本身是序号命名（`001.jpg`）安全，
   但图集目录段（站点/作者/帖子ID）走 `NamingTemplate`，原按 100
   **字符**截断，100 个中文字符 = 300 字节同样超限。改为按 180
   **字节**截断（`FilenameBudget.truncateUtf8`，不劈开多字节/代理对），
   保留扩展名与省略号。字幕/缩略图与视频共用 `-o` 主干，后缀比
   格式+分片后缀短，已被 105 字节预留覆盖。
4. **Yt-dlp version 为空**：根因是 MMKV 的 `YT_DLP_VERSION` 只在在线
   更新返回 DONE 时写入；新装用内置版、或更新检查返回“已是最新”时
   从不写入，错误报告读它自然空白（yt-dlp 本体正常，下载已跑到写
   文件阶段）。修复：更新检查跑完（DONE 或已是最新）都记录实际版本；
   `YoutubeDL.init` 后若库能报出版本且本地未记录则补记（库报不出时
   不猜写内置版本号，避免掩盖旧二进制残留并挡住低于下限的自动更新）；
   错误报告改为 存储值 → 库实际版本 → `unknown (bundled 2026.12.06)`
   的回落链，不再空白。
5. **版本递增**：Alpha(0,1,0,2)→(0,1,0,3)，versionCode
   1_000_120→1_000_130（arm64 实际 1000132），固定 debug 签名不变。

残留：自定义命令任务（用户自写 yt-dlp 配置）不经过模板守卫，
其 `-o` 若写无上限长标题仍可能超限——属用户显式配置，未改。

## 测试

- tidedl-core 本地测试 **1081/1081** 通过（原 1060 + 新增
  `FilenameBudgetTest` 21 项，含事故真实标题用例：旧模板复现
  267 字节超限、修复后 ≤255 且保留完整 `[id]` 与可读标题前缀、
  双长字段分摊、播放列表段、emoji 截断、长中文作者目录段）。
- 云构建内 Room/Robolectric 单测通过（workflow 步骤 success）。

## 云构建与 APK 验证

- 云构建：https://github.com/Muse-TideDL/TideDL/actions/runs/48909221075
  success，5m15s，制品 `debug-apk` 586,701,800 字节。
- 产物目录：`~/workspace/tidedl/build-check/debug-apk-fix-round4/`

arm64 交付包实测（aapt/apksigner）：

| 项 | 实测值 |
|---|---|
| 文件 | `TideDL-0.1.0-alpha.3-generic-arm64-v8a-debug.apk` |
| 大小 | 88,568,367 字节 |
| SHA-256 | `beb13c99e2a7b3f763c235713f35f98863150f4b98aa4c2556211b9e66524ebd` |
| 包名 | `com.tidedl.app.debug` |
| versionCode | `1000132` |
| versionName | `0.1.0-alpha.3-debug` |
| compileSdk / minSdk / targetSdk | 35 / 24 / 35 |
| 证书 SHA-256 | `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` |
| 包内 yt-dlp | `2026.12.06`（`res/raw/ytdlp` SHA-256 `72dc239e…b26d`） |

证书指纹与 alpha.2 完全相同（固定 keystore），versionCode 已递增，
**可直接覆盖安装 alpha.2，不用卸载**，应用数据/Cookie 保留。

## 真机验收步骤

1. 直接覆盖安装 arm64 包，确认版本 `0.1.0-alpha.3-debug (1000132)`。
2. 重下事故链接 https://x.com/LunayeSSSYW/status/2130907452069876022 ，
   应能完整下载，文件名标题被截短但保留 `[2130906662970253312]`。
3. 顺带确认错误报告/设置里 yt-dlp 版本不再空白（应显示 2026.12.06
   或更新后的版本）。

## 未验证项

- 真机重下事故链接结果、版本显示补记效果：等用户实测。
- 未发 GitHub Release，等用户真机确认后再决定。
