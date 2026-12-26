# TideDL 第十五轮报告（alpha.15 M2-lite）

日期：2026-12-18。用户选择「M2-lite：Pixiv 单作品 + Danbooru 单帖原生图集」。不引入 gallery-dl（许可证/fork/热更新三道门槛未解），不发 Release，等真机确认。aria2c 保留，CONTRIBUTING 草稿未推。

## 做了什么

### Pixiv 单作品
- 识别 `pixiv.net/artworks/{id}`（含语言前缀 `/en/artworks/`）与旧式 `member_illust.php?illust_id=`；`/ajax/illust/{id}` 取标题/作者/页数/类型，`/ajax/illust/{id}/pages` 取每页 original 原图，多页进图片网格勾选（预览用 regular/small），单页直下；pages 传输失败且单页时用 illust 的 original 兜底。
- pximg 下载与网格预览带 `Referer: https://www.pixiv.net/`，传输层按 host 门控只发 pximg 域，跨 host 重定向剥离；pximg 不带 Cookie。
- 登录可见/R-18 复用加密 Cookie（站点键 `pixiv`，WebView 登录定向 `https://www.pixiv.net` 使档案 domain 与 ajax 匹配）；无 Cookie 遇登录墙如实提示导入，不假装成功。
- ugoira（illustType=2）如实提示暂不支持，不下封面。作者/标签/收藏/排行等批量仍延期提示。

### Danbooru 单帖
- 新增站点目录与路由：`danbooru.donmai.us/posts/{id}` → `/posts/{id}.json` 取 `file_url` 原图，网格预览用 large/preview；`file_url` 空（隐藏/受限）如实报错，不拿缩略图冒充；已删/被禁/视频帖分类提示。只下本帖，标签/pool 批量仍延期。Cookie 键 `danbooru`，回退旧 `danbooru.donmai.us` 档案。

### 通用
- core 新增 `GallerySitePolicy` 纯逻辑：URL 分类、ajax 解析、错误分类（登录墙/不存在已删/ugoira/不支持媒体/接口变更/网络）、Referer 策略、文件名「标题 - 作者 - 序号」180 字节预算、重复身份 site+postId。fixture 为按已知接口形态构造的样本。
- app 新增 `SiteGalleryFetcher`（OkHttp，关自动重定向防 Cookie 跟跳，Cookie 按 host 过滤只发站点域，明文只在内存）；ViewModel 三处短路（自定义解析/预设+快速/兜底）排在 yt-dlp 前；失败记录/快速下载/分享卡/重复检查自动覆盖；重启恢复对两站走 ajax 重建且只下勾选集。
- 三语新增 7 条 `tidedl_gallery_*` 文案；无新 UI 结构/动画，复用纯图片勾选页；无 Room schema 改动。

## 接口验证方式（如实）
- 本机网络访问 Pixiv ajax 与 Danbooru JSON 均返回 403（Pixiv 为 Cloudflare 挑战页），未能在此环境实测接口形态；解析按已知形态 + fixture 测试，真机为准。Pixiv 错误 message 语言不定，登录/删除判定用多语种关键词启发式，识别不出报「接口异常」并保留原文。

## 构建与验证
- 提交 `c04012ed` 已推 Muse-TideDL/TideDL main。
- tidedl-core 测试 1852/1852（alpha.14 为 1651，净增 201）。
- 云构建 run 50304778874 success（含 Robolectric）。
- APK：`~/workspace/tidedl/build-check/debug-apk-fix-round15/TideDL-0.1.0-alpha.15-generic-arm64-v8a-debug.apk`（只留 arm64），69,334,992 字节（alpha.14 为 69,307,908，+27,084），SHA-256 `44bad7adea15b8dbf4069b12c09a2fde4799e8fe7dadf2908a7de983ded20073`。
- 包名 `com.tidedl.app.debug`，versionCode 1000252，versionName `0.1.0-alpha.15-debug`，证书 SHA-256 `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` 与 alpha.14 相同可覆盖，包内 yt-dlp 2026.12.12 实测。

## 真机验收短清单
1. 覆盖安装 alpha.14 → 版本 alpha.15，冷启动不闪退；主下载按钮可见（键盘弹起时不遮挡，未改 UI 结构）。
2. Pixiv 多页作品：网格预览图能显示（Referer 生效）、勾选几张下几张、原图落盘、文件名正常。
3. Pixiv 登录/R-18 作品：无 Cookie 时提示导入；导入后能下。ugoira 链接提示暂不支持。
4. Danbooru 单帖：原图下载正常；隐藏帖如实报错不下缩略图。
5. 作者页/标签页链接仍提示批量延期；快速下载 Pixiv 链接能后台入队。
6. 点击路径 probe 次数：Pixiv/Danbooru 自定义解析为 1–2 次 ajax（illust+pages），不跑 yt-dlp probe。

## 未验证
真机全部路径未验；真实 ajax 响应形态、登录墙文案判定、pximg Referer 实效、Danbooru CDN 预览无 Referer 假设均待真机。fetchPlaylist 入口对 Pixiv 仍先 yt-dlp 失败后 ajax 兜底。safebooru 镜像与 Pixiv /i/ 短链未支持。
