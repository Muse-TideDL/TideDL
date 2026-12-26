# TideDL 第六轮交付报告（FIX_ROUND6）

日期：2026-12-12 CST
状态：已构建并验证，**未发 GitHub Release**，等用户真机确认。

## 用户反馈

用户 2026-12-12 13:37 CST：「经过这些改进后，我觉得已经很不错了，
就是点击下载，点击按键后响应速度有点慢，希望可以改进一下」。
即 alpha.4 整体获认可，剩下点击下载后的响应慢。

## 诊断：点击后慢在哪

梳理四条点击路径的耗时构成（代码走查，非真机计时；本轮已加
`TideDlPerf` 耗时日志供真机对照）：

| 路径 | 旧流程在等什么 |
|---|---|
| 粘贴链接 → 配置弹窗 | 状态切换即时，无 probe。本就不慢。 |
| 配置页点预设下载（普通视频） | 立刻入队出任务卡，随后任务 fetchInfo 跑一次 yt-dlp probe，再开始下载（下载本身还要再提取一次）。卡出现快、开始下慢一拍。 |
| 配置页点预设下载（X 等混合帖/图集） | **最慢**：入队前先 probe 取格式（第 1 次 yt-dlp 冷启动+网络），预览增强再跑一次相同的 --dump-single-json 抽图（第 2 次），入队后任务 fetchInfo 又跑一次（第 3 次），然后才下载。且点完弹窗立刻消失、任务卡要等两次 probe 完才出现，中间毫无反馈，像没点上。X 链接一律按混合帖分类，所以用户最常用的 X 下载正中此路径——这是第五轮图片入口显性化的副作用：以前预设不 probe（但会静默丢图），现在 probe 两次。 |
| 点自定义/选格式 → 格式页 | probe 取格式 + 预览增强二次 dump 抽图，两次串行；Loading 页只有转圈、无文字。 |
| 格式页点下载 | 入队走 IO、页面立刻返回，本就不慢（任务已带 info）。 |

主线程审计：点击路径无同步 Room/IO（第一轮已修）；配置保存的
MMKV 写只在值变化时发生且很小；yt-dlp 初始化在 App 启动时 IO
线程完成，不在首次点击时。慢的主因是**重复 probe 次数**与
**无即时反馈**，不是主线程卡顿。

yt-dlp 进程冷启动下限：youtubedl-android 每次执行都新起 Python
进程跑 yt-dlp，单次 probe 本身秒级（冷启动+站点网络往返），
应用层消不掉，只能减少次数。本轮把混合帖预设从 3 次 probe
压到 1 次；下载执行本身的那次提取仍在（用 --load-info-json
复用 probe 结果可再省一次，但涉及格式 URL 过期、字幕/赞助
跳过等语义，未经真机验证风险大，本轮不做，列为后续候选）。

## 优化清单（提交 5c0e372c）

1. **单次 probe 同源复用**：`DownloadUtil.probeVideoInfo` 一次
   --dump-single-json 同时产出 VideoInfo 与原始 JSON；格式页、
   预设解析、播放列表（`getPlaylistOrVideoInfoWithJson`）的
   预览抽图全部复用同源原文，不再二次 dump。
2. **probe 短时缓存**：tidedl-core 新增 `ProbeCache`（5 分钟
   TTL、最多 8 条、淘汰最久未访问，16 项新测试）；壳工程缓存
   probe 原始 JSON，键含链接+播放列表序号+偏好哈希（改格式/
   Cookie/代理即不同键）。入队后 fetchInfo、改格式重进、失败
   重试、预设后进自定义，5 分钟内直接命中不再起进程。只缓存
   成功结果，失败不钉死；超 4MB 的 JSON 不缓存防挤内存。
   注意：5 分钟内刚登录某站、Cookie 刚导入时，旧 probe 结果
   可能仍被命中；等几分钟或改一下下载偏好即刷新。
3. **预设带 info 入队**：预设 probe 已拿到 VideoInfo 时任务以
   ReadyWithInfo 入队（与格式页路径一致），跳过入队后
   fetchInfo 的又一次 probe。无格式时保持 Idle，语义不变。
4. **即时反馈**：需要先 probe 才能入队的预设下载（混合帖/
   图集/图片类型），点击当下 toast「正在解析链接，马上开始
   下载…」；普通视频入队即出卡不打扰。格式解析 Loading 页
   转圈下加「正在解析…」文字。
5. **耗时日志**：统一 tag `TideDlPerf`——每次 probe 耗时/
   缓存命中、预设点击→入队、自定义点击→格式页。真机
   `adb logcat | grep TideDlPerf` 即可对照各段。

预期改善：X 混合帖预设下载点击→任务卡由两次 probe 压到一次
且有即时 toast，卡出现后直接开始下载（不再 fetchInfo）；
自定义选格式出页少一次 probe；同链接短时重复操作接近即时。
普通视频预设首次点击变化不大（本来就一次 fetchInfo），
重试/改格式明显变快。

未做及理由：入队先行占位卡（混合帖先建视频任务、图片后台
补）会让纯图片帖多出一个注定失败的视频任务，且与 fetchInfo
并发 probe 需进程级去重、取消语义复杂；本轮用即时 toast +
单次 probe 替代，风险低。--load-info-json 复用见上。

## 测试与云构建

- tidedl-core 本地测试 **1118/1118**（1102 + ProbeCacheTest 16）。
- 云构建 run https://github.com/Muse-TideDL/TideDL/actions/runs/48937490432 **success**（约 8 分钟，含 Robolectric 单测），制品 debug-apk 586,932,155 字节。
- 产物目录：`~/workspace/tidedl/build-check/debug-apk-fix-round6/`

arm64 交付包实测（aapt/apksigner）：

| 项 | 实测值 |
|---|---|
| 文件 | `TideDL-0.1.0-alpha.5-generic-arm64-v8a-debug.apk` |
| 大小 | 88,622,122 字节 |
| SHA-256 | `60bcd66e8f5e65c839cfc7fe63de047b6cb2af965e0b8c01709fa74222fbd254` |
| 包名 | `com.tidedl.app.debug` |
| versionCode | `1000152` |
| versionName | `0.1.0-alpha.5-debug` |
| 证书 SHA-256 | `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` |
| 包内 yt-dlp | `2026.12.06`（`res/raw/ytdlp` SHA-256 `72dc239e…b26d`） |

证书与 alpha.4 相同、versionCode 已递增，**可直接覆盖安装**。

## 真机验收方法

1. 覆盖安装，确认版本 `0.1.0-alpha.5-debug (1000152)`。
2. 粘贴一条 X 视频帖链接 → 预设下载：点击当下应出现
   「正在解析链接」toast；任务卡应在一次解析后出现并直接
   开始下载（不再长时间停在「获取信息」）。对比 alpha.4：
   卡出现明显更早。
3. 同一条链接下载完（或取消后）5 分钟内再点一次预设或
   自定义：应接近即时出卡/出格式页（缓存命中）。
4. 普通视频（如 YouTube）预设下载、自定义选格式、图片
   下载、侧边栏跳转、长标题链接回归不受影响。
5. 慢到什么程度算没修好：X 预设点击后超过约 5 秒仍无
   toast/无任务卡，或任务卡长时间停在「获取信息」不开始
   下载，或同链接 5 分钟内重复点仍要等完整解析。出现时
   抓 `adb logcat -d | grep TideDlPerf` 发回看各段耗时。

## 未验证项

- 真机实际耗时（probe 单次秒数取决于网络与站点）：等用户
  实测；本轮以减少 probe 次数与即时反馈改善体感，未做
  真机计时对照。
- 播放列表路径预览抽图改用 flat probe 原文：单视频链接
  flat 与 full 结果一致；真播放列表不走抽图。等真机回归。
- 未发 GitHub Release，等用户真机确认后再决定。
