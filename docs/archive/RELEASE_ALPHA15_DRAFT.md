# TideDL v0.1.0-alpha.15 Release 草稿（待真机确认后发布）

状态：2026-12-19 备好，未发布。发布前置条件：用户真机确认 alpha.15 验收包，重点是 Pixiv 多页作品预览能显示、勾选下载为原图，Danbooru 单帖能下原图。确认后按此稿发 Release，并同步 README。

## Release 标题

拾潮 TideDL v0.1.0-alpha.15

## Release 正文（可直接粘贴）

本版是 M2-lite 图集轮，不引入 gallery-dl，走原生图片链路新增两个站点：

- **Pixiv 单作品**：多页作品进图片网格，勾选几张下几张原图；预览与下载带 Referer 且只发 pximg 域。登录可见 / R-18 作品复用应用内加密 Cookie，没导入会如实提示
- **Danbooru 单帖**：下载原图；隐藏或受限帖如实报错，不拿缩略图冒充；已删、被禁、视频帖分开提示
- **如实延期**：Pixiv / Danbooru 作者与标签批量、ugoira、safebooru、Pixiv /i/ 短链暂未支持，不假装能下

下载：arm64 包适合绝大多数手机，可直接覆盖 alpha.14（包名与签名不变）。内置 yt-dlp 2026.12.12。

已知边界：敏感帖子需先在应用内导入对应站点 Cookie；Cookie 加密存储，明文不落盘、不进备份。

## 附件

- `TideDL-0.1.0-alpha.15-generic-arm64-v8a-debug.apk`（69,334,992 字节）
- SHA-256：`44bad7adea15b8dbf4069b12c09a2fde4799e8fe7dadf2908a7de983ded20073`（2026-12-19 复核一致）
- versionCode 1000252，证书与 alpha.14 相同，可覆盖安装
- universal 包默认不推；用户要求再附

## README 同步（发布时一并推）

- 下载段版本更新到 alpha.15，包大小约 69.3 MB
- 功能列表新增一行：Pixiv 单作品多页原图勾选、Danbooru 单帖原图（作者/标签批量与 ugoira 暂未支持）
