# TideDL 瘦身报告（alpha.12）

日期：2026-12-13。用户反馈安装包太大，要求清理。本轮不发 Release，等真机确认无回归。

## 结果

| 包 | alpha.11 | alpha.12 | 变化 |
|---|---|---|---|
| arm64 APK | 89,284,686 字节 | **69,224,368 字节** | **-20,060,318（-22.5%）** |
| universal APK | 250,950,022 字节 | 230,889,700 字节 | -20,060,322 |

构成对比（arm64，压缩后字节）：

| 构成 | alpha.11 | alpha.12 | 说明 |
|---|---|---|---|
| classes*.dex | 28 个，26,871,953 | 2 个，9,063,531 | R8 摇树主收益 -17.8MB |
| resources.arsc | 2,862,288 | 657,744 | 语言裁剪 -2.2MB |
| lib/（native） | 55,739,472 | 55,739,472 | 未动，见下 |
| res/ | 3,569,130 | 3,538,416 | 资源收缩小幅 |

## 审计结论

- dex 大头：Compose/Material3（含 material-icons-extended 全图标集）、CameraX、Coil、Koin、Room、appcompat/material 等依赖在 debug 未压缩时全量打包，28 个 dex 未压缩 83MB。R8 后只留用到的代码。
- native 大头不可压缩：libffmpeg.zip.so 35.4MB（合并/裁剪/字幕烧录必需）、libpython.zip.so 14.1MB（yt-dlp 运行时）、aria2c 合计约 5.3MB、libqjs.so 0.47MB（YouTube JS 运行时）、libmmkv.so 0.23MB。这些是已压缩的 zip 载荷，strip/再压缩无收益。
- aria2c 核实：在用功能——设置「网络」里有 Aria2 开关，开启后 yt-dlp 用 `--downloader libaria2c.so` 外部下载器。砍掉省约 5.3MB 但删用户可选功能，本轮保守保留；如用户确认不用，可下一轮移除再省 5.3MB（arm64 将降至约 64MB）。
- res/raw/ytdlp 3.1MB 为内置 yt-dlp 2026.12.06，必需。
- universal 包大是四架构 native 叠加（lib 217MB）。建议 Release 只推 arm64（绝大多数手机），universal 按需补传或不推。

## 瘦身手段与风险

1. **debug 开 R8 minify + shrinkResources**（主收益）：包名 `com.tidedl.app.debug`、固定签名、versionName 后缀不变，可覆盖 alpha.11。保留 `-dontobfuscate`（只删不用代码、不改名），WorkManager 已存类名、Room 反射、序列化不受混淆影响；另加 Worker/Room/MMKV/yausername keep 规则。风险：反射路径被误删只能真机暴露，见验收重点。云端 Robolectric 单测已过。
2. **语言裁剪** `resourceConfigurations = en, zh-rCN, zh-rTW`：省 2.2MB。代价：其他语言系统回落英文界面（原有 60 种翻译不再打包）。用户中文使用无影响；若要面向海外用户需恢复。
3. **移除 compose ui-tooling 实现依赖**（预览工具不该进包）：R8 本也会摇掉，属清理。
4. 未动：aria2c、ffmpeg、python、yt-dlp、图标集依赖本身（R8 已摇树）、sample 图（预览占位在用）。

再往下瘦的空间：砍 aria2c -5.3MB；ffmpeg/python 按需下载需重构 youtubedl-android 集成，风险大不建议；其余已是必需载荷，arm64 下限约 60MB 量级。

## 构建与验证

- 提交 `ab214de4`，已推 Muse-TideDL/TideDL main。
- tidedl-core 本地测试 1531/1531。
- 云构建 run 49115459657 success（含 Robolectric 单测，R8 构建约 5.7 分钟无 OOM）。
- arm64 APK：`~/workspace/tidedl/build-check/debug-apk-slim/TideDL-0.1.0-alpha.12-generic-arm64-v8a-debug.apk`，69,224,368 字节，SHA-256 `bf78be31d4ec325cc34244df211105626eeb22e92574f603f11e8f33a8931178`。
- 包名 `com.tidedl.app.debug`，versionCode 1000222，versionName `0.1.0-alpha.12-debug`，证书 SHA-256 `1c2990d3…bc981b`（与 alpha.11 同，可覆盖安装），包内 yt-dlp 2026.12.06 实测。

## 真机验收重点（R8 高风险路径）

覆盖安装后逐项点一遍：冷启动与侧边栏跳转；粘贴链接预设/快速下载；图片网格勾选下载；播放列表；定时任务到点；订阅源立即检查；字幕烧录一条；Cookie 页打开；备份导出；二维码扫码（CameraX）；设置各页打开不闪退。任一闪退请发日志/截图，优先怀疑 R8 误删。

## 未验证

真机全部路径未验（等用户）；其他语言回落英文未真机看；aria2c 开关开启下载未验（本轮未动其代码，仅 R8 影响）。
