# 拾潮 TideDL

拾潮（TideDL）是一款 Android 手机版视频 / 音频 / 图片下载工具：贴一个链接，剩下的交给工具——智能识别站点、预览可选画质与图集、批量入队、后台下载、自动整理入库。

> 拾潮基于 [Seal](https://github.com/JunkFood02/Seal)（GPL-3.0）二次开发，是独立项目，与 Seal 官方无关，不使用 Seal 的名称、图标与发布渠道。

## 功能

- **视频 / 音频**：基于 yt-dlp，支持 1000+ 站点；画质、编码、容器选择，音视频分离流自动合并
- **图片 / 图集**：原生图片下载器，原图优先，支持图集勾选、全选 / 反选、断点续传
- **混合帖子**：一条含图片与视频的帖子自动拆分子任务，同一预览页勾选，失败单项可单独重试
- **预览与格式**：标题、封面、作者、时长、格式列表、字幕选择、大小预估
- **任务队列**：并发下载、暂停 / 继续 / 取消、断点续传、失败重试、杀进程后可恢复
- **文件入库**：保存到相册 / Download / 自选目录，规范命名，完成后可在系统相册查看
- **入口**：粘贴链接、系统分享、剪贴板识别、多链接批量导入、二维码扫码
- **登录态**：内置 WebView 登录导入 Cookie，按站点隔离、加密存储
- **字幕与封面**：多语言字幕下载、嵌入或外挂；封面与元数据写入
- **内核更新**：yt-dlp 独立更新，站点失效时可快速修复

## 下载

在 [Releases](https://github.com/Muse-TideDL/TideDL/releases) 页面下载最新预览版 APK（通用包适用于所有架构，另有分架构包）。

最低支持 Android 8.0（API 24）。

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
