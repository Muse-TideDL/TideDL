# TideDL 第十轮交付报告（FIX_ROUND10）

日期：2026-12-12 CST
状态：已构建并验证，**未发 GitHub Release**，等用户真机确认。
范围：YTDLnis 借鉴第二批下半（alpha.9）：定时下载、视频裁剪、
自动化 Intent；外加紧急真机 bug「下载前设置界面下载按钮卡在
最下面点不到」修复（优先级最高，已并入本包）。
借鉴方式：只借设计思路、自研实现，未引用 YTDLnis 代码。

## 紧急 bug：下载按钮卡在最下面点不到（alpha.8 真机报告）

- 根因：配置弹窗 Configure 页是不可滚动的普通 Column，近几轮
  加入改名框、图片识别横幅、类型选择等元素后内容总高超过底部
  弹窗可视区，底部 ActionButtons（下载按钮）被挤到屏幕外，
  半截卡在最下面；键盘弹起（改名输入）时更严重。
- 修复：中间内容独立滚动（weight + verticalScroll），下载按钮
  粘性固定在底部安全区（navigationBarsPadding + imePadding），
  始终可见可点。多链接配置页同病同修；分享卡补底部安全区；
  格式页为 Scaffold + FAB、播放列表页已有 bottomBar +
  navigationBarsPadding，核查无同病。
- 提交 `255b1da6`。

## 功能（用户视角用法）

### 1. 定时下载

- 配置页新增「定时开始（可选）」：立即 / 15 分钟后 / 1 小时后 /
  今晚 23:00（已过顺延明晚）/ 明天 08:00。默认立即，主流程
  不多一步；快速/预设/图片都可定时，混合帖图片子任务同时间。
  格式页有立即/15 分钟/1 小时 chips。
- 定时任务在下载页「排队 / 图片任务」区可见，显示「已定时
  MM-dd HH:mm 开始」，可点「立即开始」或「改时间 · 1 小时后」
  延后；右滑暂停、左滑删除与普通任务一致。手动继续/重试 =
  立即开始（清定时）。
- 可靠性：任务与定时时刻存 Room（DB v3），WorkManager 持久化
  唤醒，应用被杀、手机重启后到点仍自动开始；调度泵只放行
  到期任务，未到期不堵后面的即时任务，并发/暂停语义不变。
  到点无网络时 WorkManager 网络约束会等联网后自动跑；唤醒
  异常按指数退避重试（30 秒起、封顶约 1 小时）。
- 边界：不申请精确闹钟等敏感权限，厂商省电/强杀后台可能让
  开始延迟几分钟到更久（任务不会丢，列表可见可手动开始）；
  定时上限 30 天。进程被杀后到点重建任务只恢复每任务覆盖
  （改名/裁剪/格式等），全局偏好按当时设置。

### 2. 视频/音频裁剪

- 配置页新增「裁剪时间段（可选）」输入：`0:30-1:00` 格式，
  多段逗号分隔（如 `0:30-1:00, 2:00-2:45`，最多 8 段，
  每段一个文件），纯秒数也可（`30-60`）。格式不对时输入框
  红框提示且下载按钮禁用，不下错片段。视频与音频都可裁。
- 格式页原有滑杆裁剪保留，新增「精确裁剪」开关；配置页填了
  裁剪后也可选精确裁剪。
- 执行走 yt-dlp `--download-sections`；裁剪区间持久化到任务
  （DB v3），暂停/继续/重启后仍生效。
- 精度边界：默认快速裁剪按关键帧切，起点可能提前数秒、
  终点可能略超（界面已明示）；精确裁剪加
  `--force-keyframes-at-cuts`，ffmpeg 在裁剪点重编码，
  精确到帧但慢且耗电。分片流（HLS/DASH）裁剪依赖站点
  分片粒度，个别站点可能整段下载后再切。

### 3. 自动化 Intent

- 对外接口：action `com.tidedl.app.action.DOWNLOAD`，
  组件 `com.tidedl.app.AutomationActivity`（debug 包包名为
  `com.tidedl.app.debug`）。后台触发，不打开主界面，入队后
  toast/任务卡可见。
- extras：
  - `url`（String，必填）：http/https 链接；也可放 data URI。
  - `mode`（String，可选）：`quick`（默认）/ `preset` /
    `image` / `audio`。
  - `schedule_at_millis`（Long，可选）：定时绝对时刻。
  - `delay_minutes`（Long，可选）：延迟分钟（二选一）。
  - `clip`（String，可选）：裁剪区间，如 `0:30-1:00`。
  - `clip_precise`（Boolean，可选）：精确裁剪。
- 示例（adb）：
  `adb shell am start -a com.tidedl.app.action.DOWNLOAD -n com.tidedl.app.debug/com.tidedl.app.AutomationActivity --es url "https://x.com/example/status/123" --es mode quick`
  定时+裁剪：再加 `--el delay_minutes 30 --es clip "0:30-1:00"`。
  Tasker 里用「发送 Intent」动作填同样的 action/extras。
- 安全边界：参数白名单校验，只接受 http/https 链接与四种
  模式；出现 `command`/`template`/`args` 等命令类 extras
  整体拒绝，自定义命令绝不经 Intent 暴露；校验失败只 toast
  明示原因，不建任务。重复下载检查与失败链接保存照常生效。

## 测试与云构建

- tidedl-core 本地测试 **1388/1388**（1323 + Batch2bPolicyTest
  65：定时到期/校验/退避、泵只放行到期、裁剪解析/校验/编码、
  Intent 白名单与安全边界）。
- 提交：`e35c6373`（功能）+ `7ab02b54`/`e01ca0ca`（编译修复）+
  `1afcdb6d`（WorkManager 未初始化守卫，修单测）+
  `255b1da6`（下载按钮粘性底部栏），已推送
  Muse-TideDL/TideDL main。
- 云构建 run https://github.com/Muse-TideDL/TideDL/actions/runs/48950282754
  **success**（含 Robolectric 单测 48 项全过；此前两次失败为
  编译错误与 WorkManager 未初始化拖垮取消/恢复单测，已修复）。
  制品 debug-apk 589,289,179 字节。
- 产物目录：`~/workspace/tidedl/build-check/debug-apk-fix-round10/`

arm64 交付包实测（aapt/apksigner）：

| 项 | 实测值 |
|---|---|
| 文件 | `TideDL-0.1.0-alpha.9-generic-arm64-v8a-debug.apk` |
| 大小 | 89,143,266 字节 |
| SHA-256 | `b23b2f40ccba475c7d4bf5dc9452782ac65d2e78ed12f2b8249442265e0a533b` |
| 包名 | `com.tidedl.app.debug` |
| versionCode | `1000192` |
| versionName | `0.1.0-alpha.9-debug` |
| 证书 SHA-256 | `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` |
| 包内 yt-dlp | `2026.12.06`（res/raw/ytdlp SHA-256 `72dc239e…b26d`，实测 --version） |

证书与 alpha.8 相同、versionCode 已递增，**可直接覆盖安装**
（数据库自动 v2→v3 迁移，任务与设置保留）。

## 真机验收步骤

1. 覆盖安装 alpha.9，确认版本 `0.1.0-alpha.9-debug (1000192)`，
   原有任务/历史还在（DB 迁移无感）。
2. **下载按钮 bug**：粘贴链接进配置页，内容拉满（展开更多
   设置、点改名框弹键盘），下载按钮应始终在底部可见可点；
   中间内容可滚动。多链接配置页同样验证。
3. 定时：选「15 分钟后」下载，任务应在排队区显示定时时间
   且不立即开始；点「立即开始」应马上下载。再设定时后杀掉
   应用（或重启手机），到点应自动开始（省电策略下可能延迟）。
4. 裁剪：配置页填 `0:10-0:20` 下一个视频，产物应只有约
   10 秒片段；填错格式（如 `90-60`）应红框且按钮禁用。
   开精确裁剪再下一段对比起点。音频模式填裁剪同样验证。
5. 自动化：用 Tasker 或 adb 按上文示例发 Intent，应后台
   入队下载；把 mode 改成乱填值应 toast 拒绝、不建任务。
6. 回归：快速下载、分享卡、侧边栏、图片网格、暂停/继续、
   播放列表批量、改名、长标题、失败链接、备份恢复不受影响。

## 未验证项

- 真机定时到点唤醒（杀应用/重启/省电延迟）、裁剪落盘精度、
  自动化 Intent 真机触发、下载按钮粘性栏手感，均待用户实测；
  云构建与单测只证明编译与纯逻辑/状态机正确。
- DB v2→v3 迁移只经 Robolectric 内存库（v3 建库）验证，
  真机旧库升级待覆盖安装实测。
- 未发 GitHub Release，等用户真机确认后再决定。
- 第二批至此全部完成；第三批（订阅监控、YouTube 反爬评估、
  字幕烧录）未启动，等用户决定。
