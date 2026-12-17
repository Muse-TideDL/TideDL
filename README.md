# 拾潮 TideDL

拾潮（TideDL）是一款 Android 手机版视频 / 音频 / 图片下载工具：贴一个链接，剩下的交给工具——智能识别站点、预览可选画质与图集、批量入队、后台下载、自动整理入库。

> 拾潮基于 [Seal](https://github.com/JunkFood02/Seal)（GPL-3.0）二次开发，是独立项目，与 Seal 官方无关，不使用 Seal 的名称、图标与发布渠道。仓库保留了 Seal 的完整提交历史，Contributors 列表里的大部分是 Seal 的上游贡献者。

## 功能

- **视频 / 音频**：基于 yt-dlp，支持 1000+ 站点；画质、编码、容器选择，音视频分离流自动合并
- **图片 / 图集**：原生图片下载器，原图优先，支持图集勾选、全选 / 反选、断点续传
- **混合帖子**：一条含图片与视频的帖子自动拆分子任务，同一预览页勾选，失败单项可单独重试
- **预览与格式**：标题、封面、作者、时长、格式列表、字幕选择、大小预估
- **文件入库**：保存到相册 / Download / 自选目录，规范命名，完成后可在系统相册查看
- **中文长文件名保护**：按字节预算截断标题，避免长中文标题导致落盘失败（Errno 36）
- **快速下载**：跳过预览直接入队；系统分享弹出底部卡片（快速 / 预设 / 图片 / 自定义）
- **任务队列**：并发下载、滑动暂停 / 继续 / 删除、真实暂停保留断点、失败链接保存与重试、重复下载提醒
- **播放列表**：批量编辑类型、画质、子目录与序号前缀；下载前可重命名
- **定时与订阅**：定时下载；订阅频道 / 账号页，后台定期检查并自动下载新内容（首次添加不回溯历史）
- **裁剪**：按时间段下载视频 / 音频片段，支持多段
- **单帧导出**：已下载视频选时间点预览，导出 JPG/PNG 原图到相册
- **字幕**：多语言字幕下载、嵌入或外挂；可选字幕烧录（硬压进画面，需重编码，较慢）
- **登录态**：内置 WebView 登录导入 Cookie，按站点隔离、加密存储，过期提醒
- **备份与恢复**：导出 / 导入设置、历史与模板（Cookie 不进备份，恢复后需重新登录）
- **故障排查**：失败原因分类说明（如 YouTube 机器人检测 / 需登录 / 地区限制）与本地失败统计
- **入口**：粘贴链接、系统分享、剪贴板识别、多链接批量导入、二维码扫码、自动化 Intent
- **内核更新**：yt-dlp 独立更新，站点失效时可快速修复；应用内更新检查

## 下载

在 [Releases](https://github.com/Muse-TideDL/TideDL/releases) 页面下载最新预览版 APK（当前 v0.1.0-alpha.14，arm64 包约 69.3 MB）：arm64 包适合绝大多数手机。

最低支持 Android 7.0（API 24）。

当前为预览版（debug 签名）：alpha.2 之后的包可直接覆盖安装；若装过更早的随机签名包，需先卸载旧包再装。

## 已知边界

- Pixiv 等部分图集站点暂未支持，后续版本再补
- 敏感帖子通常需要登录态：先在应用内导入对应站点 Cookie 再下载
- YouTube 的 PO Token 本地服务未内置；遇到机器人检测时应用会分类提示
- 定时下载与订阅检查受厂商省电策略影响，可能延迟执行

## 从源码构建

需要 JDK 21 与 Android SDK（compileSdk 35）：

```bash
./gradlew assembleGenericDebug
```

产物在 `app/build/outputs/apk/generic/debug/`。也可以直接用仓库里的 GitHub Actions 工作流
`.github/workflows/tidedl-debug.yml`（手动触发）云端构建。

## 开源

本项目以 [GNU General Public License v3.0](LICENSE) 开源。复用 Seal 代码的部分同样遵循 GPL-3.0。

## 致谢

- [Seal](https://github.com/JunkFood02/Seal) —— 本项目基于它二次开发
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) —— 下载内核
- [youtubedl-android](https://github.com/yausername/youtubedl-android) —— Android 上的 yt-dlp 封装
- [Read You](https://github.com/Ashinch/ReadYou)、[Monet](https://github.com/Kyant0/Monet) 等开源项目（完整列表见应用内「关于 → 致谢」）

## 隐私

链接、Cookie 与下载文件默认只保存在本地，不上传服务器。Cookie 按站点隔离并加密存储。
