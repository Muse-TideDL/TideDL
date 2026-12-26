# TideDL 第三轮修复交付报告（FIX_ROUND3）

日期：2026-12-12 CST
状态：已构建并验证，**未发 GitHub Release**，等用户真机确认。
用户授权：2026-12-12 08:20 CST 明确选 A（debug.keystore 提交进公开仓库），要求现在就构建。

## 做了什么

同批三件事，一次云构建：

1. **R3 导航补丁**（`R3_NAV_FIX.patch`，2 文件 +15/-2）
   - `DownloadDialogViewModel.hideDialog()`：状态为 `Configure` 时重置为 `InputUrl`。
   - `AppEntry.kt`：回 HOME 守卫移入 `LaunchedEffect(sheetState)`，只在进入 `Configure` 时执行一次，不再每次重组弹回导航。
   - 针对症状：下载一次后侧边栏有动画/水波纹但不跳转（预设下载后 `sheetState` 粘在 `Configure`，组合期守卫把导航弹回 HOME）。
2. **固定 debug 签名（方案 A）**
   - 用 JDK keytool 生成一次性固定 `debug.keystore`（仓库根目录，已提交）：alias `androiddebugkey`，RSA 2048，validity 10000，storepass/keypass 均为 `android`，dname `CN=Android Debug, O=Android, C=US`。这是 debug 密钥，绝不用于 release。
   - 固定 keystore 证书 SHA-256 指纹：`1C2990D386E2AA0E2D2EF0CD8D98B008C69C23D5A128AFDEF19AA6FAEDBC981B`
   - `app/build.gradle.kts` 新增只给 debug 用的 `tidedlDebug` 签名配置，debug 块无条件使用它；release 块和 `githubPublish` 机制保持原样，未复用。
3. **版本递增**
   - `Version.Alpha(0,1,0,1)` → `(0,1,0,2)`；`versionCode 1_000_110` → `1_000_120`（arm64 实际 1000122）。

## 提交与构建

- 提交 `837036ee` — Fix drawer navigation stuck after preset download
- 提交 `5d04a62c` — Fixed debug signing (committed debug.keystore) and bump to 0.1.0-alpha.2
- 已推送到 `Muse-TideDL/TideDL` main（`e6f15855..5d04a62c`）。
- 云构建：https://github.com/Muse-TideDL/TideDL/actions/runs/48905347743
  - 工作流 `tidedl-debug.yml`，`assembleGenericDebug`，success，约 6 分钟（job build-debug 6m0s）。
  - 制品 `debug-apk`，586,683,896 字节。
- tidedl-core 本地测试：1060/1060 通过，0 失败。

## APK 验证（arm64，交付包）

文件：`~/workspace/tidedl/build-check/debug-apk-fix-round3/TideDL-0.1.0-alpha.2-generic-arm64-v8a-debug.apk`

| 项 | 实测值 |
|---|---|
| 大小 | 88,564,583 字节 |
| SHA-256 | `5373dc0e490fb2c172cefa30942035026516994ff6893e2cf137f00396f73f07` |
| 包名 | `com.tidedl.app.debug` |
| versionCode | `1000122` |
| versionName | `0.1.0-alpha.2-debug` |
| compileSdk / minSdk / targetSdk | 35 / 24 / 35 |
| 证书 SHA-256 | `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` |
| 证书 DN | `CN=Android Debug, O=Android, C=US` |
| 包内 yt-dlp | `2026.12.06`（`res/raw/ytdlp` SHA-256 `72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d`，与第二轮一致） |

证书指纹等于固定 keystore 指纹，且不同于第二轮 `EC868458…8F413` 和第一轮 `8C365330…BED1D`。

同目录另有 armeabi-v7a / x86 / x86_64 / universal 包（均为 0.1.0-alpha.2）。

## 安装说明（重要）

- **这一次仍需先卸载旧包再装**：从旧随机签名包（1000112）升到固定签名包（1000122）是签名变化，直接覆盖会被拒（“应用未安装”）。卸载会清空应用内任务、下载记录和 Cookie；下载目录里的文件一般还在。
- 这一次之后，测试包都用同一固定签名 + 递增 versionCode，可直接覆盖安装，不用再卸载。

## 真机验收步骤

1. 卸载现有 TideDL Debug，再装上面的 arm64 包。
2. 设置里确认 yt-dlp 显示 `2026.12.06`，应用版本 `0.1.0-alpha.2-debug`（证明装的是新包）。
3. 用 Meta 链接 https://x.com/Meta/status/2104418965586116707?s=20 走预设下载一次（电脑端同款 yt-dlp 无 Cookie 已完整下下，48.9 秒 / 3.7 MB）。
4. 下载中和下载后分别点侧边栏各页面，应正常跳转、不被弹回首页。
5. 再粘贴一条链接打开配置弹窗，确认弹窗照常出现；取消/关闭后再点侧边栏，仍应正常跳转。
6. 第一条敏感 X 链接 https://x.com/ywQ888Q/status/2127706391280517628 仍预期游客身份下不了（登录态/Cookie 路径），与本补丁无关，不要据此判定失败；加 X Cookie 并打开 Cookies 开关后再试。

## 未验证项

- 真机导航修复效果、Meta 链接手机端下载结果：等用户实测。
- 固定签名的“下一次构建同指纹”：keystore 已进仓库且本包指纹已核对，下一次云构建可再比对确认。
- 未发 GitHub Release，等用户真机确认后再决定。
