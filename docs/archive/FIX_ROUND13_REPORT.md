# TideDL 第十三轮报告（alpha.13）

日期：2026-12-14。用户要求：继续升级、优化 UI、更新 yt-dlp、增加单帧导出功能。本轮不发 Release，等真机确认。

## 1. yt-dlp 更新到 2026.12.12

- 官方来源：https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp
- SHA-256 `64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf`，与官方 SHA2-256SUMS 对应行一致（`sha256sum -c` OK），`python3 yt-dlp --version` 打印 `2026.12.12`。
- 替换 `app/src/main/res/raw/ytdlp`（3,074,680 → 3,080,686 字节，同为 zipapp 形态）。
- 随包下限 `BUNDLED_YT_DLP_VERSION` 2026.12.06 → 2026.12.12，UpdateUtilTest 同步（旧随包版判低于下限）。
- 已知边界（沿用既有机制）：新装直接用随包 2026.12.12；已安装用户磁盘上已有旧二进制，靠更新器绕过节流拉新版（需联网且自动更新开启，或在设置里手动更新）；自动更新关闭的用户不会被强制替换。

## 2. 单帧导出（新功能）

入口（不占主下载流程）：
- 历史页点开视频条目 → 详情卡「导出单帧」（仅视频条目，音频不显示；SAF Uri 非音频也给入口）。
- 下载页已完成视频任务 → 操作卡「导出单帧」（产物为视频扩展名时显示）。

交互：
- 底部卡：预览图（限宽 640，滑杆/输入停稳 400ms 防抖生成）、滑杆选时间、时间输入框（`mm:ss` 或秒数，双向同步，非法输入红字提示）、JPG/PNG 切换（默认 JPG）、导出按钮固定底部（内容独立滚动 + imePadding，键盘弹起仍可达）。
- 默认时间点落在总时长 10% 处避开片头黑帧；总时长由 MediaMetadataRetriever 探测，探测不到时明示并只允许手动输入。
- 导出中按钮转圈禁用；成功 toast 显示保存位置并关卡；失败 toast 如实报错、卡片保留可改时间重试。

实现：
- 纯逻辑在 tidedl-core `FrameExportPolicy`（时间解析/格式化、钳制到时长前 0.1 秒、双 seek ffmpeg 参数、文件名）+ 45 项新测试。
- ffmpeg 双 seek：`-ss` 在 `-i` 前粗跳到目标前 2 秒，`-i` 后精确 seek，兼顾速度与帧精度；JPG `-q:v 2`。
- 输出到相册 `Pictures/TideDL`（API 29+ MediaStore RELATIVE_PATH + IS_PENDING，旧系统写公共 Pictures 后 MediaScanner 入库）。
- 文件名 `<视频名> [<时间戳>].jpg`，非法字符替换、UTF-8 字节预算截断（总长 ≤180 字节），中文长名不超限。
- SAF Uri 输入先拷 cache 临时文件再喂 ffmpeg，用后删除；导出先写 cache 临时文件，成功才入库，失败删半成品（含 MediaStore pending 条目回滚）。
- R8：新代码无反射/序列化，另加 FrameExporter 与 core.frame keep 规则。

限制：
- 预览为 16:9 裁切显示，实际导出为视频原始分辨率/宽高比。
- 竖屏视频预览同样裁切显示，导出不受影响。
- HDR/杜比视界视频导出为普通 JPG/PNG，色调可能与播放时不同。

## 3. UI 优化（潮汐风基础上打磨）

改前问题 → 改法：
- 间距/圆角硬编码散布（14/16/24dp 各写各的）→ 新增 `TideSpacing` 间距 token（4dp 阶梯）；任务卡圆角改 `shapes.large`、缩略图/主页卡片/单帧预览改 `shapes.medium`、主页 logo 改 `shapes.small`，与主题 Shape 一套。
- 任务卡状态只写「下载中」看不出进度（列表项却有百分比）→ 卡片状态标签同步显示百分比。
- 缩略图角标在大小/时长未知时显示空白条（`00:00` 与空大小）→ 未知项隐藏，全未知不渲染角标；角标内边距统一。
- 状态标签贴边距不一致（横 8/内 4）→ 统一横 12、内 6×2。
- 历史页空状态只有一行小字（labelLarge）→ 标题升 titleMedium + 一行引导文案（说明点开可分享/导出单帧），与主页空状态层级一致。
- 订阅页空状态只有一段纯文本 → 图标 + 居中文案的空状态块，与其他页面一致。
- 主页标题字号硬编码覆盖（titleLarge 改 20sp）→ 回归主题字阶。
- 主页空状态会盖住失败链接/队列区、筛选为空误显首次下载文案 → 空状态仅在三区全空时显示，筛选空给一行小字提示。
- SubHeader 两个 32dp 按钮清语义（读屏不可达）、其中一个只弹 "Not implemented yet!" → 未实现按钮移除，视图切换升 40dp 并补 contentDescription；标题左缩进与网格对齐。
- 历史列表 MoreVert 清语义+18dp 图标 → 恢复语义、统一 20dp；缩略图圆角统一 medium；3dp 离群间距改 4dp。
- 卡片中央按钮无障碍标签全写「取消」（与继续/重试/暂停动作相反）→ 改对标签并加 Role.Button；状态角标错误图标浅色模式用浅粉 errorContainer 压黑底辨识低 → 统一 error 色。
- 历史搜索/筛选 0 结果纯白屏 → 居中提示文案。

未动：主下载流程布局、配置弹窗、侧边栏结构、动画（无新增动画）、深色配色（沿用 colorScheme）。

## 构建与验证

- 提交：`6b836173`（主提交）+ `13f8c1aa`（编译修复：VideoInfoLabel 提前返回移出 Surface lambda，首轮云构建因此失败）+ `35ed9b26`（UI 打磨第二批：空状态/触控/语义），已推 Muse-TideDL/TideDL main。
- tidedl-core 本地测试：1576/1576（1531 + 单帧 45）。
- 云构建：run 49288257665 success（含 Robolectric 单测与 UpdateUtilTest；49286413734 为第二批 UI 前的成功构建，已被本包取代）。
- APK：`~/workspace/tidedl/build-check/debug-apk-fix-round13/TideDL-0.1.0-alpha.13-generic-arm64-v8a-debug.apk`，69,273,900 字节（alpha.12 为 69,224,368，+49,532，主要是 yt-dlp 本体变大），SHA-256 `0d4f635e44f4c36421b31ff1826b947a9f2e4aba2e89bf9c5c310f8435fe03b9`。
- 包名 `com.tidedl.app.debug`，versionCode 1000232，versionName `0.1.0-alpha.13-debug`，证书 SHA-256 `1c2990d3…bc981b` 与 alpha.12 相同可覆盖，包内 yt-dlp 实测 2026.12.12 且哈希与官方一致。

## 真机验收短清单

1. 覆盖安装 alpha.12 → 版本显示 alpha.13，冷启动/侧边栏/设置各页不闪退（R8 路径）。
2. 历史页点开一个已下视频 → 导出单帧：拖滑杆预览跟随、输入 `01:23` 跳转、JPG 导出后相册 Pictures/TideDL 能看到、文件名带时间戳。
3. 已完成任务操作卡导出 PNG 一张；故意输超长的时间（如 99:59）确认钳制/报错如实、不留半成品。
4. 下一条 YouTube/bilibili 链接确认 yt-dlp 2026.12.12 正常（设置里看版本号）。
5. 任务卡下载中百分比显示、历史/订阅空状态（如方便清一条看）。

## 未验证

真机全部路径未验（等用户）；SAF 目录视频单帧导出未真机验；旧系统（API <29）Pictures 写入路径未验（用户 Android 12 走 MediaStore）；HDR 视频导出色调未验。
