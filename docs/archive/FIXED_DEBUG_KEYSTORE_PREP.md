# 固定 debug 签名 + versionCode 递增 — 准备稿（未执行，等用户点头）

准备时间：2026-12-10 13:11 CST（用户本地）。状态：**只准备，未改仓库、未提交、未生成任何密钥**。
背景：2026-12-10 12:20 CST 已发给用户签名不一致的发现（第一轮 arm64 证书
8C365330…BED1D，第二轮 EC868458…8F413；包名同为 com.tidedl.app.debug，
versionCode 同为 1000112，覆盖安装被拒）。当时已说明根治办法需用户点头，
用户尚未回复。本稿把点头后要做的事一次写死，免得再花一轮沟通。

## 已核实的事实（2026-12-10 13:11 CST 查的 seal-copy 工作树）

- 工作流 `.github/workflows/tidedl-debug.yml`：只跑 `assembleGenericDebug`，
  无任何签名步骤，所以每次云端 runner 现生成 debug 证书。
- `app/build.gradle.kts` 已有现成机制：根目录存在 `keystore.properties` 时，
  建 `githubPublish` 签名配置；`debug` 和 `release` 构建类型都会用它。
  **不要复用这条路**：它会同时改掉 release 的签名来源。应另建一个只给 debug 用的配置。
- versionCode 来源：`buildSrc/src/main/kotlin/Version.kt`，
  `currentVersion = Version.Alpha(0, 1, 0, 1)`，code = 0×100_000_000 + 1×1_000_000
  + 0×10_000 + 1×10 + ALPHA(100) = **1_000_110**；`app/build.gradle.kts`
  里 `versionCode = 1_000_110` 并 `check(versionCode == currentVersionCode)`。
  ABI 分包再加码（arm64-v8a +2），所以 arm64 包实际 versionCode 是 1000112。
- 本机无 `keytool`（已查，command not found）；有 `openssl 3.0.13`。
  密钥不要在本机用 openssl 凑合生成——标准做法是在有 JDK 的地方用 keytool
  生成一次、验证指纹后提交；或在一次性的云端步骤里生成后取回。

## 点头后执行清单（按顺序）

1. 生成固定 debug keystore（一次，之后永不换）：
   `keytool -genkeypair -v -keystore debug.keystore -alias androiddebugkey
   -keyalg RSA -keysize 2048 -validity 10000
   -storepass android -keypass android
   -dname "CN=Android Debug, O=Android, C=US"`
   记下 `keytool -list -v -keystore debug.keystore` 的 SHA-256 指纹。
   注意：这是 debug 密钥，密码 android/android 是公开惯例；它只用于测试包，
   绝不能用于 release 签名。Release 仍走现有的 `keystore.properties` /
   `githubPublish` 路径，不动。
2. 把 `debug.keystore` 提交到仓库根目录（与 `keystore.properties` 的
   `githubPublish` 机制无关，不共用文件）。
3. `app/build.gradle.kts` 增加只给 debug 用的签名配置（放在现有
   `signingConfigs` 附近，不改 `githubPublish`）：
   ```kotlin
   signingConfigs {
       create("tidedlDebug") {
           keyAlias = "androiddebugkey"
           keyPassword = "android"
           storeFile = rootProject.file("debug.keystore")
           storePassword = "android"
       }
   }
   ```
   并把 `debug { ... }` 块里的条件签名改为无条件使用它：
   ```kotlin
   debug {
       signingConfig = signingConfigs.getByName("tidedlDebug")
       applicationIdSuffix = ".debug"
       // 其余不变
   }
   ```
   release 块保持原样（仍以 `keystore.properties` 存在为条件）。
4. 递增 versionCode：`Version.kt` 里 `Version.Alpha(0, 1, 0, 1)` → `(0, 1, 0, 2)`，
   code 变为 1_000_120；`app/build.gradle.kts` 里 `versionCode = 1_000_110`
   → `1_000_120`（check 才会通过）。此后 arm64 包 versionCode 为 1000122，
   高于现有的 1000112，可直接覆盖安装。附带变化：versionName 会从
   0.1.0-alpha.1 变为 0.1.0-alpha.2（Alpha 的 name 含 build 号），发包时如实写。
5. 提交并推送，跑一次 `tidedl-debug.yml` 云端构建。
6. 验证（缺一不可再发给用户）：
   - `apksigner verify --print-certs` 新 arm64 包，证书 SHA-256 必须等于
     第 1 步记下的固定 keystore 指纹，且与旧的 EC868458…8F413 不同；
   - `aapt dump badging` 确认 versionCode 为 1000122；
   - 下一次构建也用同一指纹（固定性验证，可在再跑一次构建后比对，或至少
     确认 keystore 文件已进仓库且构建日志无重新生成签名的迹象）。
7. 发给用户时说明：这次可直接覆盖安装旧包（不用先卸载）；但注意，从旧的
   随机签名包（1000112）升级到固定签名包（1000122）这一次仍是签名变化，
   **首次仍需先卸载旧包再装**，固定签名只保证这一次之后的构建都能覆盖安装。
   这点不要含糊：不要让用户以为这次也能直接覆盖。

## 风险与未决点

- 把 debug keystore 提交进公开仓库是 Android 社区的常见做法（debug 密钥
  本来就不是秘密），但毕竟是往公开仓库加签名材料——这就是 12:20 消息里
  说“你点头我再做”的原因，未经用户同意不要做。
- 若用户不愿把 keystore 进仓库，备选方案是把 keystore 以 base64 放进
  GitHub Actions Secret，工作流里还原成文件再签名；该方案需用户在仓库
  Settings 里加 Secret，步骤更长，待用户选。
- 用户若已按 12:20 的消息卸载重装并确认第二轮包可用，固定签名仍有价值
  （避免以后每次测试包都重走卸载流程），但优先级可后移；若用户回复说
  已是卸载重装仍不行，则先查真机问题，固定签名暂缓。

## 来源

- 签名发现与已发消息：2026-12-10 12:20 CST  proactive 消息
  （assistant-msg-42bcab93-58e6-77e1-96df-0742d3e46cb5，
  assistant-msg-3b40213b-2aa0-4429-b3eb-05fb4c9d49cc）。
- 证书与包事实：`~/workspace/tidedl/FIX_ROUND2_REPORT.md` §6
  （arm64 包 88,564,223 字节，SHA-256 20615ecc…ae244c）。
- 代码位置：`~/workspace/tidedl/build-check/seal-copy/` 内
  `.github/workflows/tidedl-debug.yml`、`app/build.gradle.kts`、
  `buildSrc/src/main/kotlin/Version.kt`（2026-12-10 13:11 CST 现场读取）。
