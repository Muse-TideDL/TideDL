# TideDL alpha.15 下一轮方案（2026-12-18 晨间备）

现状：alpha.14 已于 2026-12-17 正式发布（仅 arm64，README 已同步）；内置 yt-dlp 2026.12.12 仍是最新稳定版（2026-12-18 核对），这一轮没有「追 yt-dlp 更新」的必要。

## 推荐：M2-lite 原生单作品图集（不引入 gallery-dl）

为什么现在可以做：完整 gallery-dl 的三道门槛（GPL-2.0-only 与 GPL-3.0 组合分发、youtubedl-android 无通用 Python 入口需 fork、无热更新需自研更新器）都还在，不建议硬上。但单作品/单帖这一层可以走现有原生图片链路，不碰那三道门槛：

- **Pixiv 单作品**：作品页链接 → `/ajax/illust/{id}` 取标题/作者，`/ajax/illust/{id}/pages` 取每页 original 原图 URL，多页进现有图片网格勾选；下载 pximg 原图需带 `Referer: https://www.pixiv.net/`，登录可见/R-18 作品复用现有加密 Cookie。ugoira 动图本轮不做，如实提示。
- **Danbooru 单帖**：帖子链接 → `/posts/{id}.json` 取 `file_url`（原图）/`large_file_url`/`preview_file_url`；`file_url` 为空（隐藏帖）时如实报错，不拿缩略图冒充原图。
- 复用：`NativeImageExtractor`、图片预览网格、原图下载、中文长文件名字节预算、失败记录；只把 Pixiv/Danbooru 的「单作品/单帖」从延期提示里放行。
- 仍延期、不假装：作者主页/标签/收藏批量、DeviantArt/ArtStation/Reddit 图集、完整 gallery-dl。
- 风险如实说：Pixiv ajax 是非官方接口，站点改版会失效，修复随 App 发版；真机需验多页作品、登录作品、Referer 403 是否消失。

## 备选一：稳定性验证轮

不加功能，专补 alpha.14 未逐项回报的三项（播放列表选 3 条都下、删运行中任务队列不卡、混合帖图片仍能下）与 Cookie 域名收紧后 X/IG 子域 CDN 图片，审计找新问题再修。适合想先稳一轮。

## 备选二：先停一停

alpha.14 刚发布，也可以先用几天、攒真实问题再开下一轮；我不主动催。

## 不在本轮重提

砍 aria2c、推 CONTRIBUTING 草稿仍等你拍板，这次不重复问；你说做我再做。
