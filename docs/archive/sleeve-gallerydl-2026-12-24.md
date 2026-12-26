# Sleeve v2.4.0：同为 Seal 分支，已嵌入完整 gallery-dl（2026-12-24 核查）

来源：GitHub 仓库 Burry071/sleeve 及其 v2.4.0 Release（2026-12-21 发布），以下功能为该项目自述，未经真机验证。

## 它做了什么
- 同样是 Seal 的 GPL-3.0 分支，yt-dlp 2026.12.12（与拾潮内置相同），另嵌入 gallery-dl 1.32.18，自述覆盖 Pixiv、Instagram、Reddit、Imgur 等 270+ 图片站。
- 实现方式：Chaquopy 带第二套 Python 3.13 跑 gallery-dl（yt-dlp 自带 Python 3.12，两套并存）。
- 还塞了 N_m3u8DL-RE、Ghost 分段下载、Spotify/Audible 匹配等拾潮明确不借的功能。

## 体积代价（实数对比）
- Sleeve arm64 包：84,294,581 字节（约 84.3 MB）。
- 拾潮 alpha.15 验收包：69,334,992 字节（约 69.3 MB）。
- 差约 15 MB，但 Sleeve 的差额里还含 N_m3u8DL-RE 等额外引擎，所以单 gallery-dl + 第二套 Python 的增量小于 15 MB，具体多少要拆包才知道。

## 对拾潮的含义
- 之前「完整 gallery-dl 三道门槛」的判断里，至少「Android 上跑不起来」这一条已被同类项目证伪：Chaquopy 路线是通的。
- 但代价仍在：第二套 Python 运行时、包体积上涨、gallery-dl 的 Cookie/配置面与拾潮加密 Cookie 红线的衔接，都还没评估。
- alpha.15 的 M2-lite 原生路线（Pixiv 单作品 + Danbooru 单帖）不受影响；这条情报只影响将来要不要做作者/标签批量时选哪条路。
- 我的建议：先不动。等真有作者批量需求时，再拿 Sleeve 的 Chaquopy 接法做一次体积与 Cookie 衔接的实测评估，比现在凭空估算准。
