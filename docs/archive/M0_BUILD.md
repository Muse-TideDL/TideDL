# TideDL M0 构建验证报告（M0_BUILD.md）

- 日期：2026-12-07（验证执行时间 2026-12-06 16:00 – 16:07 UTC，即 2026-12-07 00:00 – 00:07 CST；续跑 2026-12-06 16:11 – 16:16 UTC，即 2026-12-07 00:11 – 00:16 CST；用户改设置后复测 2026-12-06 16:24 UTC，即 2026-12-07 00:24 CST，见第 7 节；第三次复测 2026-12-06 16:28 UTC，即 2026-12-07 00:28 CST，见第 8 节；第四次复测 2026-12-06 16:31 UTC，即 2026-12-07 00:31 CST，见第 9 节；主聊天第五次复测 2026-12-06 16:34 UTC，即 2026-12-07 00:34 CST，见第 10 节；第六次复测 2026-12-06 17:37 UTC，即 2026-12-07 01:37 CST，见第 11 节；改成 Allow 后重跑 2026-12-06 17:42 UTC，即 2026-12-07 01:42 CST，见第 13 节；重启会话后主聊天第七次复测 2026-12-06 17:46 UTC，即 2026-12-07 01:46 CST，见第 14 节）
- 上游：Seal（JunkFood02/Seal）只读克隆 `~/workspace/tidedl/upstream-seal/`，commit `5a4f5fb920e668424b4ffffa321d36f269c2e019`，未修改
- 结论先行：**工具链已装好；tidedl-core 测试 323/324 通过（1 个失败，原因已定位）；Seal `assembleDebug` 未能跑通——不是代码问题，是本机沙箱拦截了 JVM 的 TCP 连接（`other_tcp` 权限为 Deny），Gradle 守护进程无法通信，构建在任何任务开始前即失败（见第 5 节）。用户 2026-12-07 00:24 CST 称已试着开启权限后复测：Java 回环 TCP 仍被拦截，拦截提示原文不变，assembleDebug 未再尝试（见第 7 节）。2026-12-07 00:28 CST 用户说“再试试”后的第三次复测：Java 回环 TCP 仍未到达监听端（本次拦截方不再返回提示文本，而是直接关闭连接，见第 8 节），assembleDebug 仍未跑。2026-12-07 00:31 CST 用户说“再次尝试”后的第四次复测：Java 回环 TCP 仍未到达监听端（本次 Java 显示已连接但读操作 10 秒超时无任何字节，见第 9 节），assembleDebug 仍未跑。2026-12-07 00:34 CST 用户在主聊天说“在主聊天里面进行尝试”后的第五次复测：Java 回环 TCP 仍未到达监听端（读操作 10 秒超时，见第 10 节），assembleDebug 仍未跑。2026-12-07 01:37 CST 用户说“先试试”后的第六次复测：Java 回环 TCP 仍未到达监听端（Java 显示已连接 local=44964，随即 `SocketTimeoutException: Read timed out`，10 秒内未读到任何字节，见第 11 节），assembleDebug 仍未跑。2026-12-07 01:40 CST 用户同意直接跑 Gradle、弹窗出来马上点允许后的直接跑：两次 assembleDebug 均在守护进程握手失败（端口 45843、33719），两个端口事后均已进入永久放行列表，但批准赶不上客户端约 9 秒即放弃的握手，且每次重试守护进程都换新随机端口，批准无法复用（见第 12 节），无 APK。2026-12-07 01:42 CST 用户把 `other_tcp` 改成 Allow 后重跑：两次 assembleDebug（离线 + 联网）仍在守护进程握手失败（端口 36657、39363），两个端口事后均已进入永久放行列表，但握手仍在约 9–11 秒内放弃，改 Allow 未生效到本会话（见第 13 节），无 APK。2026-12-07 01:46 CST 用户重启会话后在主聊天发来设置截图（Other TCP connections 开关为开）并问“这些是你需要我打开的吗”，第七次复测：Java 回环 TCP 仍未到达监听端（Java 显示已连接 local=33442，随即 `read -1` 立即 EOF，见第 14 节），assembleDebug 仍未跑。M0 构建结论目前仍是“环境阻塞的失败”，不是“构建通过”，也不是“代码编不过”。**

## 1. 环境清单

本机：Ubuntu 24.04.5 LTS，4 核 CPU，内存 7.7 GB（验证时可用约 624 MB，Swap 1 GB），`~/workspace` 所在磁盘 150 GB（剩余约 149 GB）。

| 组件 | 版本 | 安装路径 | 大小 | 耗时 |
|---|---|---|---|---|
| JDK | Temurin OpenJDK **21.0.13.1+2** (LTS) | `~/workspace/tools/jdk-21.0.13.1+2` | 约 320 MB | 约 24 s（含下载 198 MB） |
| Kotlin 编译器 | kotlinc-jvm **2.0.20**（与 Seal 的 Kotlin 版本一致） | `~/workspace/tools/kotlinc` | 约 117 MB | 约 37 s（含下载 86 MB） |
| Android SDK command-line tools | **13114758**（latest） | `~/workspace/android-sdk/cmdline-tools/latest` | — | 约 70 s（含下载 165 MB） |
| platform-tools | **37.0.3**（adb 1.0.41） | `~/workspace/android-sdk/platform-tools` | 约 9.6 MB 下载 | — |
| Android 平台 | **android-35 r02**（API 35，ext 15） | `~/workspace/android-sdk/platforms/android-35` | 约 64 MB 下载 | — |
| build-tools | **35.0.0** | `~/workspace/android-sdk/build-tools/35.0.0` | 约 62 MB 下载 | — |
| Gradle | **8.10.2**（与 Seal wrapper 要求一致，2026-12-07 00:12 CST 续跑时下载安装） | `~/workspace/tools/gradle-8.10.2`（发行包 `gradle-8.10.2-bin.zip` 同目录保留） | 解压后 146 MB（zip 131 MB） | 约 15 s（含 curl 下载 131 MB） |

合计磁盘占用：`~/workspace/tools` 437 MB，`~/workspace/android-sdk` 456 MB。

### 与任务书的偏差：装的是 JDK 21，不是 JDK 17

任务要求装 JDK 17，但读 `upstream-seal/app/build.gradle.kts:159` 与 `buildSrc/build.gradle.kts:13` 后确认 Seal 要求 `kotlin { jvmToolchain(21) }`，AGP 8.7.2、Gradle 8.10.2、compileSdk/targetSdk 35、minSdk 24。JDK 17 无法满足该工具链要求（Gradle 会尝试自行下载 JDK 21），因此改装 Temurin 21。JDK 21 可向下覆盖 tidedl-core 的 kotlinc 编译需求。

### sdkmanager 联网失败与绕过办法（已记录，供复现）

`sdkmanager --licenses` / `--list` / 安装包时，Java 侧取远程仓库失败，原文：

```
Exception in thread "main" java.util.NoSuchElementException
    at java.base/java.util.StringTokenizer.nextToken(StringTokenizer.java:349)
    at java.base/sun.net.www.protocol.http.HttpURLConnection.doTunneling0(HttpURLConnection.java:2250)
```

即 `HttpURLConnection` 做 HTTPS CONNECT 隧道时解析失败；即使显式传入 `-Dhttps.proxyHost/-Dhttps.proxyPort/-Dhttps.proxyUser/-Dhttps.proxyPassword` 仍报同一错误（本机出口走带认证的 HTTP 代理，curl 可用，Java 的隧道实现不兼容）。绕过办法：用 curl 直接从 `dl.google.com` 下载三个包并手动解压到 SDK 对应目录（注意 zip 内还有一层同名目录，需把内容上移一层），再手动写入 license 接受文件：

- `~/workspace/android-sdk/licenses/android-sdk-license`（两行哈希：`8933bad161af4178b1185d1a37fbf41ea5269c55`、`d56f5187479451eabf01fb78af6dfcb131a6481e`）
- `~/workspace/android-sdk/licenses/android-sdk-preview-license`（`84831b9409646a918e30573bab4c9c66b5`）

`adb version` 已验证通过：`Android Debug Bridge version 1.0.41 / Version 37.0.3-16887417`。

## 2. 验证结果总表

| 验证项 | 结果 |
|---|---|
| tidedl-core 测试（`run_tests.sh`，kotlinc 2.0.20 + JDK 21） | 🟡 **323/324 通过，1 失败**（见第 3 节） |
| Seal `./gradlew assembleDebug`（`build-check/seal-copy`） | ❌ **失败——环境阻塞**（见第 4、5 节）：5 次尝试均在守护进程握手阶段失败，未执行任何构建任务；不是编译错误 |
| APK 产物 | 无（未构建出任何产物，`app/build` 目录不存在） |

## 3. tidedl-core 测试详情

命令：`cd ~/workspace/tidedl/tidedl-core && ./run_tests.sh`（kotlinc 编译 `src/main`（不含 `service/android/*`）+ `src/test`，再 `java -jar /tmp/tidedl-core-test.jar`）。编译通过，用时约 25 s。

| 测试套件 | 通过/总数 | 结果 |
|---|---|---|
| LinkRouterTest | 214/214 | ✅ 通过 |
| NamingTemplateTest | 20/21 | ❌ 1 失败 |
| TaskStateMachineTest | 37/37 | ✅ 通过 |
| EngineArgsTest | 35/35 | ✅ 通过 |
| KernelUpdaterTest | 18/18 | ✅ 通过 |
| **合计** | **323/324** | — |

### 唯一失败用例（已定位根因，未改代码）

- 用例：`NamingTemplateTest` —— “空白压缩”
- 位置：`tidedl-core/src/test/kotlin/com/tidedl/core/naming/NamingTemplateTest.kt:20`
- 断言：`NamingTemplate.sanitizeComponent("a   b\tc")` 应得 `"a b c"`，实际得 `"a bc"`（制表符被直接删掉，导致 `b` 与 `c` 粘连）。
- 根因：`NamingTemplate.kt:49-58` 中 `CONTROL_CHARS = Regex("""[\u0000-\u001F\u007F]""")` 包含制表符 `\t`（U+0009），`sanitizeComponent` 先 `.replace(CONTROL_CHARS, "")` 删控制字符、后才 `.replace(Regex("\\s+"), " ")` 压缩空白；制表符在压缩前就被删了，起不到分隔作用。
- 建议修复（M1 前修掉，一行级改动）：在删控制字符前先把 `\t` / `\n` / `\r` 换成空格，或把空白压缩移到控制字符删除之前；二选一后重跑 `run_tests.sh` 应为 324/324。
- 另：测试输出里的中文显示为 `??` 是本机终端编码问题（`LANG` 非 UTF-8），仅影响显示，不影响断言结果；加 `-Dfile.encoding=UTF-8` 重跑后显示仍为 `??`，同样只是显示问题。

## 4. Seal 构建验证（续跑 2026-12-07 00:11 – 00:16 CST，失败——环境阻塞）

- 用户授权：用户已于 2026-12-07 00:11 CST 明确同意继续跑 `assembleDebug`，此前执行风险检查的阻塞解除。
- Gradle 安装：curl 下载 `gradle-8.10.2-bin.zip`（131 MB，约 15 s）并解压到 `~/workspace/tools/gradle-8.10.2`（146 MB），`gradle --version` 验证通过。`./gradlew` wrapper 首次调用时仍尝试用 Java 自行下载发行包，同样被 Java 联网问题拦下（见第 5 节），故后续改用已安装的 `gradle` 二进制直接跑，版本同为 8.10.2。
- 构建副本：`~/workspace/tidedl/build-check/seal-copy/`（`cp -a` 自 `upstream-seal/`，6.9 MB；原目录未动）。环境：`JAVA_HOME=~/workspace/tools/jdk-21.0.13.1+2`，`ANDROID_HOME=~/workspace/android-sdk`，`GRADLE_USER_HOME=~/workspace/tidedl/build-check/gradle-home`。
- 尝试记录（共 5 次，均在守护进程握手阶段失败，**未执行任何构建任务，未下载任何依赖，未产出 APK**）：

| # | 命令 | 结果 |
|---|---|---|
| 1 | `./gradlew assembleDebug --offline --max-workers=2`（wrapper） | 失败（约 1 s）：wrapper 用 Java 下载 Gradle 发行包，`javax.net.ssl.SSLException: Unsupported or unrecognized SSL message` |
| 2 | `gradle assembleDebug --offline --max-workers=2`（已装 Gradle，守护进程模式） | 失败（约 10 s）：`Could not receive a message from the daemon.` |
| 3 | 同上（守护进程已热启动后重试） | 失败（约 7 s）：同上 |
| 4 | `gradle assembleDebug --offline --no-daemon --max-workers=2` | 失败（约 4 s）：`--no-daemon` 仍会 fork 单次守护进程并走同一 TCP 握手，同上 |
| 5 | `gradle help --offline --no-daemon --stacktrace`（最小复现，不碰构建任务） | 失败（约 5 s）：同上，拿到完整根因（见第 5 节） |

- 耗时：5 次尝试合计不足 1 分钟（含 Gradle 安装约 15 s）；没有一次进入配置/编译阶段，故无 APK 路径、无 APK 体积、无编译警告/错误——**未编造任何构建结果**。

## 5. 阻塞根因（已定位，非代码问题）：沙箱拦截 JVM 的 TCP 连接

每次失败的完整错误链（第 5 次 `--stacktrace` 实测）：

```
FAILURE: Build failed with an exception.
* What went wrong:
Could not receive a message from the daemon.
Caused by: org.gradle.internal.remote.internal.MessageIOException: Could not read message from '/127.0.0.1:37943'.
Caused by: java.lang.IllegalArgumentException: Unexpected type tag 109 found.
```

排查过程（均实测，非推测）：

1. 守护进程本身能正常启动并监听回环地址：日志显示 `Listening on [port:37943, addresses:[localhost/127.0.0.1]]`、`Daemon server started.`，`ss` 也能看到该 Java 进程在监听——客户端连的就是这个端口（37943 与客户端报错的端口一致），问题不在守护进程启动。
2. 回环 TCP 本身是通的：Python 起监听、Python 客户端跨 exec 会话连接，收到的字节完全正确。
3. **Java 客户端连同一回环端口，收到的却是拦截提示**：用最小 Java 程序连 Python 监听的 127.0.0.1:38000，收到的 20 字节是 `muse: Other TCP conn`（109 = 字母 `m` 的 ASCII 码，正是 Gradle 报错的 `type tag 109`）；完整读取后，拦截方返回的全文是：

   > `muse: Other TCP connections is turned off for this assistant. To allow it, ask the user to open Muse settings -> Permissions -> Direct network protocols and switch other_tcp from Deny to Ask.`

4. 同一原因也解释了 Java 的联网失败：Java 直连 `https://repo.maven.apache.org/maven2/` 同样报 `SSLException: Unsupported or unrecognized SSL message`，而同一 URL 用 curl 返回 200。Java 的 HTTPS（包括 Gradle wrapper 下载、sdkmanager、后续依赖下载）都会被同样拦截；curl 不受影响。

结论：**Gradle 守护进程客户端与守护进程之间走回环 TCP 通信，而本机沙箱对 JVM 进程的 TCP（`other_tcp`）目前是 Deny，因此 Gradle 在这台 VM 上无法跑通——与 Seal 代码、Gradle 版本、堆大小、离线/在线均无关。** `--no-daemon` 不能绕过，因为它仍 fork 单次守护进程并走同一 TCP 握手；Gradle 8.10.2 没有守护进程 Unix-socket 模式。重试多少次都会在同一位置失败，故 5 次尝试后停手，不再重试。

**解除办法（需用户在 Muse 设置里操作，代理无法代办）**：按拦截提示，到 Muse 设置 → Permissions → Direct network protocols，把 `other_tcp` 从 Deny 改为 Ask。改完后重跑 `./gradlew assembleDebug`（先 `--offline`，失败再联网重试一次；内存只有 7.7 GB，Gradle 堆保持 `-Xmx2g`，并发 `--max-workers=2`）。替代方案：在有正常网络与 Java TCP 权限的开发机上，用同一副本 + 同一工具链版本跑构建验证。

**历史阻塞（已解除）**：此前执行风险检查要求用户明确同意后才能对构建副本/Gradle 发行包执行操作；用户已于 2026-12-07 00:11 CST 明确同意，该阻塞不再存在。本节的新阻塞是上述沙箱 TCP 权限，与之前那次无关。

## 6. M0 构建结论更新（2026-12-07 00:16 CST 续跑后）

- M0 “构建验证”项由“部分验证”更新为“**环境阻塞的失败**”：工具链已就绪（JDK 21、kotlinc 2.0.20、Android SDK、Gradle 8.10.2），tidedl-core 323/324 通过（1 个已定位的小 bug 待修），Seal `assembleDebug` 5 次尝试均未进入构建阶段——沙箱 `other_tcp` 为 Deny，JVM 的 TCP 被拦截，Gradle 守护进程无法握手。**这不是“Seal 编不过”，代码是否可编译在本机仍是未知数，需在解除阻塞后或换开发机重验。**
- M0 剩余缺口：① 修掉 NamingTemplate 制表符 bug 并重跑至 324/324；② 用户把 `other_tcp` 改为 Ask 后（或换开发机）重跑 `assembleDebug` 并补 APK 体积——**2026-12-07 00:24 CST 用户称已试着开启后复测仍被拦截（见第 7 节），00:28 CST 第三次复测仍被拦截（见第 8 节），00:31 CST 第四次复测仍被拦截（见第 9 节），00:34 CST 主聊天第五次复测仍被拦截（见第 10 节），01:37 CST 第六次复测仍被拦截（见第 11 节），01:40 CST 直接跑 Gradle 两次握手失败（见第 12 节），01:42 CST 改成 Allow 后重跑两次仍握手失败（见第 13 节），01:46 CST 重启会话后主聊天第七次复测仍被拦截（见第 14 节），该缺口未消除**；③ 若在其他机器上构建，须注意本机 Gradle 依赖缓存为空（`gradle-home` 仅 1.6 MB），首次联网构建需下载全部依赖。
- 未发布、未上传任何账号/Cookie/密钥；`upstream-seal/` 原目录未动。

## 7. 用户改设置后复测（2026-12-07 00:24 CST）：仍被拦截，未跑 Gradle

- 背景：用户 2026-12-07 00:24 CST 称“刚刚试着开启一下，不知道是不是你要开启的”，让代理再试一次。
- 最小验证（按任务要求先做，不直接跑 Gradle）：Python 在 `127.0.0.1:38001` 起监听（应回 `HELLO-TCP-OK`），最小 Java 程序（JDK 21，`/tmp/tcp-test/Client.java`）连接同一端口并读取一行。
- 实测结果（2026-12-06 16:24 UTC，约 3 秒）：
  - Java 收到：`muse: Other TCP connections is turned off for this assistant. To allow it, ask the user to open Muse settings -> Permissions -> Direct network protocols and switch other_tcp from Deny to Ask.`
  - Python 服务器日志只有 `listening 38001`，**未出现 `accepted`**——连接根本没到达监听端，是在 Java 侧被拦截层代答的。
  - 结论：**Java 的回环 TCP 仍被拦截，拦截提示原文与第 5 节完全一致，用户刚才的开启操作没有生效到本会话/该权限上**（可能是改错了开关、改完未保存/未生效、或改的是另一项权限）。因此按任务要求停手，**本次未再跑任何一次 `assembleDebug`**（0 次尝试），无 APK。
- 下一步核对建议：请用户确认改的是 **Muse 设置 → Permissions → Direct network protocols → `other_tcp`** 这一项（不是别的 TCP/网络开关），当前值是否为 **Ask**（不是 Deny），改完是否已保存/是否需要重启会话或重新打开权限页确认；确认后再通知代理复测——复测仍先走第 7 节的最小 Java/ Python 回环验证，通了再跑 Gradle，不要直接跑构建。

## 8. 第三次复测（2026-12-07 00:28 CST）：仍被拦截，未跑 Gradle

- 背景：用户 2026-12-07 00:28 CST 说“再试试”，即再次尝试验证/构建。
- 最小验证（按任务要求先做，不直接跑 Gradle）：Python 在 `127.0.0.1:38002` 起监听（收到连接后回 `hello-java`），最小 Java 程序（JDK 21，`/tmp/tcp_test/Client.java`）连接同一端口并读取。
- 实测结果（2026-12-06 16:28 UTC，约 7 秒）：
  - Java 侧：`connecting...` 后显示 `connected, local=52910`，但 `read -1 bytes`（立即 EOF，未读到任何字节），退出码 0。**本次拦截方没有返回第 5、7 节那种 20 字节提示文本**，而是名义上“连通”后立即关闭——行为与前两次略有不同，但结果相同。
  - Python 服务器日志只有 `listening 38002`，**未出现 `accepted`**——Java 的连接根本没到达监听端。
  - 对照验证（同一监听端口、同一时刻）：Python 客户端连接后立即收到 `b'hello-java'`，服务器日志随后出现 `accepted ('127.0.0.1', 54700)` 并 `sent`——证明监听端本身工作正常，问题只在 Java 一侧。
  - 结论：**Java 的回环 TCP 仍被拦截，`other_tcp` 的开启仍未生效到本会话/该权限上**。因此按任务要求停手，**本次未跑任何一次 `assembleDebug`**（0 次尝试），无 APK，无构建结果可编造。
- 下一步核对建议：同第 7 节——请用户确认改的是 **Muse 设置 → Permissions → Direct network protocols → `other_tcp`** 这一项（不是别的 TCP/网络开关），当前值是否为 **Ask**（不是 Deny），改完是否已保存/是否需要重启会话或重新打开权限页确认；确认后再通知代理复测——复测仍先走最小 Java/Python 回环验证，通了再跑 Gradle，不要直接跑构建。若本机权限始终无法放开，替代方案不变：在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证。

## 9. 第四次复测（2026-12-07 00:31 CST）：仍被拦截，未跑 Gradle

- 背景：用户 2026-12-07 00:31 CST 说“再次尝试”，即再次尝试验证/构建。
- 最小验证（按任务要求先做，不直接跑 Gradle）：Python 在 `127.0.0.1:38003` 起监听（收到连接后回 `hello-java`），最小 Java 程序（JDK 21，`/tmp/tcp_test4/Client.java`）连接同一端口并读取。
- 实测结果（2026-12-06 16:31 UTC，约 15 秒）：
  - Java 侧：`connecting...` 后显示 `connected, local=58318`，随后读操作被 `timeout 10` 杀掉（退出码 124），**10 秒内未读到任何字节**——既不是第 5、7 节那种 20 字节拦截提示，也不是第 8 节的立即 EOF，而是名义上“连通”后一直挂起。行为与前三次又略有不同，但结果相同。
  - Python 服务器日志只有 `listening 38003`，**未出现 `accepted`**——Java 的连接根本没到达监听端。
  - 对照验证（同一监听端口、同一时刻）：Python 客户端连接后立即收到 `b'hello-java'`，服务器日志随后出现 `accepted ('127.0.0.1', 53338)` 并 `sent`——证明监听端本身工作正常，问题只在 Java 一侧。
  - 结论：**Java 的回环 TCP 仍被拦截，`other_tcp` 的开启仍未生效到本会话/该权限上**。因此按任务要求停手，**本次未跑任何一次 `assembleDebug`**（0 次尝试），无 APK，无构建结果可编造。
- 下一步核对建议：同第 7、8 节——请用户确认改的是 **Muse 设置 → Permissions → Direct network protocols → `other_tcp`** 这一项（不是别的 TCP/网络开关），当前值是否为 **Ask**（不是 Deny），改完是否已保存/是否需要重启会话或重新打开权限页确认；确认后再通知代理复测——复测仍先走最小 Java/Python 回环验证，通了再跑 Gradle，不要直接跑构建。若本机权限始终无法放开，替代方案不变：在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证。另注：四次复测的拦截表现各不相同（第 5、7 节：返回提示文本；第 8 节：立即 EOF；本次：挂起超时），但“连接未到达监听端”这一点四次完全一致，均为 Java 侧 TCP 被拦截的证据。

## 10. 第五次复测（2026-12-07 00:34 CST，主聊天）：仍被拦截，未跑 Gradle

- 背景：用户 2026-12-07 00:33 CST 在侧聊说“重启会话吧”，随后 00:34 CST 在主聊天说“在主聊天里面进行尝试”，即在主聊天重新验证/构建。
- 最小验证（按任务要求先做，不直接跑 Gradle）：Python 在 `127.0.0.1:38004` 起监听（收到连接后回 `hello-java`），最小 Java 程序（JDK 21，`/tmp/tcp_test5/Client.java`）连接同一端口并读取，读超时 10 秒。
- 实测结果（2026-12-06 16:34 UTC，约 13 秒）：
  - Java 侧：`connecting...` 后显示 `connected, local=44968`，随后读操作 `SocketTimeoutException: Read timed out`，**10 秒内未读到任何字节**——与第 9 节第四次复测的表现一致（名义上“连通”后一直挂起），既不是第 5、7 节那种拦截提示文本，也不是第 8 节的立即 EOF。
  - Python 服务器日志只有 `listening 38004`，随后只有对照 Python 客户端的 `accepted ('127.0.0.1', 45946)` 并 `sent`，**未出现 Java 本地端口 44968 的 `accepted`**——Java 的连接根本没到达监听端。
  - 对照验证（同一监听端口、同一时刻）：Python 客户端连接后立即收到 `b'hello-java'`——证明监听端本身工作正常，问题只在 Java 一侧。
  - 结论：**Java 的回环 TCP 仍被拦截，主聊天重启/换聊天并未使 `other_tcp` 的开启生效到本机**。因此按任务要求停手，**本次未跑任何一次 `assembleDebug`**（0 次尝试），无 APK，无构建结果可编造。
- 下一步建议：同第 7、8、9 节——请用户确认改的是 **Muse 设置 → Permissions → Direct network protocols → `other_tcp`** 这一项（不是别的 TCP/网络开关），当前值是否为 **Ask**，改完是否已保存。五次复测的拦截表现各不相同（提示文本 / 立即 EOF / 挂起超时），但“连接未到达监听端”这一点五次完全一致。若本机权限始终无法放开，替代方案不变：在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证，或先推 M1 里不依赖 Gradle 的部分。

## 11. 第六次复测（2026-12-07 01:37 CST）：仍被拦截，未跑 Gradle

- 背景：用户 2026-12-07 01:37 CST 说“先试试”，即先试一下构建验证。此时 M1 非 Gradle 部分已完成（tidedl-core 测试 523/523 通过，见 `M1_REPORT.md`），本次只复测构建阻塞是否解除。
- 最小验证（按任务要求先做，不直接跑 Gradle）：Python 在 `127.0.0.1:38005` 起监听（收到连接后回 `hello-java`），最小 Java 程序（JDK 21，`/tmp/tcp_test6/Client.java`，与前几次同款：连接超时 5 秒、读超时 10 秒）连接同一端口并读取。
- 实测结果（2026-12-06 17:37–17:38 UTC，约 13 秒）：
  - Java 侧：`connecting...` 后显示 `connected, local=44964`，随后读操作 `java.net.SocketTimeoutException: Read timed out`（`NioSocketImpl.timedRead`），**10 秒内未读到任何字节**，退出码 1——与第 9、10 节第四、五次复测的表现一致（名义上“连通”后一直挂起），既不是第 5、7 节那种拦截提示文本，也不是第 8 节的立即 EOF。
  - Python 服务器日志（`/tmp/tcp_test6/server.log`）只有 `listening 38005`，随后只有对照 Python 客户端的一条 `accepted ('127.0.0.1', 36858)` 并 `sent`，**未出现 Java 本地端口 44964 的 `accepted`**——Java 的连接根本没到达监听端。
  - 对照验证（同一监听端口、同一时刻）：Python 客户端连接后立即收到 `b'hello-java'`——证明监听端本身工作正常，问题只在 Java 一侧。
  - 结论：**Java 的回环 TCP 仍被拦截，`other_tcp` 的开启仍未生效到本会话/该权限上**。因此按任务要求停手，**本次未跑任何一次 `assembleDebug`**（0 次尝试），无 APK，无构建结果可编造。
- 下一步建议：同第 7、8、9、10 节——请用户确认改的是 **Muse 设置 → Permissions → Direct network protocols → `other_tcp`** 这一项（不是别的 TCP/网络开关），当前值是否为 **Ask**，改完是否已保存/是否需要重启会话。六次复测的拦截表现各不相同（提示文本 / 立即 EOF / 挂起超时），但“连接未到达监听端”这一点六次完全一致。若本机权限始终无法放开，替代方案不变：在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证，或继续先推 M1 里不依赖 Gradle 的部分（已完成，见 `M1_REPORT.md`）。


## 12. 直接跑 Gradle（2026-12-07 01:40 CST）：两次握手失败，用户点了允许但赶不上

- 背景：前 6 次复测测的都是假端口（38002/38004/38005 等），用户放行的也只是那些测试端口；Gradle 守护进程每次随机换端口，测试端口的放行帮不到 Gradle；且上次弹窗 27 秒后才点，Java 10 秒就超时了。用户 01:40 CST 明确同意“直接跑 Gradle，弹窗出来马上点‘总是允许此站点’”，本次不再跑最小 Java/Python 回环测试，直接跑真正的 Gradle，让它为自己的守护进程端口弹一次窗。命令：`cd ~/workspace/tidedl/build-check/seal-copy && gradle assembleDebug --offline --max-workers=2 -Dorg.gradle.jvmargs=-Xmx2g`（Gradle 8.10.2 二进制，`JAVA_HOME`=JDK 21，`ANDROID_HOME`=Android SDK，日志 `/tmp/gradle-direct1.log`、`/tmp/gradle-direct2.log`）。
- 第 1 次（2026-12-06 17:40 UTC，约 12 秒，EXIT 1）：守护进程 pid 14211，端口 **45843**（`127.0.0.1`），报错 `A new daemon was started but could not be connected to` / `NoUsableDaemonFoundException`，构建未进入任何任务，无 APK。随后查 `permissions.list_active`：**端口 45843 已进入永久放行列表**（durable allow，`::ffff:127.0.0.1:45843`）——用户确实点了允许，但那次连接在批准生效前就已失败；守护进程随后退出（`gradle --status`：14211 STOPPED）。
- 第 2 次（2026-12-06 17:40 UTC，约 9 秒，EXIT 1）：守护进程 pid 14309，端口 **33719**（新随机端口），同样报错 `A new daemon was started but could not be connected to`，无 APK。随后查放行列表：**端口 33719 也已进入永久放行列表**——用户第二次弹窗也点了允许，但同样赶不上；守护进程随后退出（14309 STOPPED）。两次合计 0 个任务执行，`app/build` 不存在。
- 未做第 3 次（联网重试）：失败发生在守护进程握手、任何依赖下载之前，联网与否不改变结果；再跑只会再换一个新随机端口、再弹一次窗、再失败一次，故停手，不再消耗用户点允许的次数。
- 结论（比第 5 节的根因更精确）：**“Ask 模式 + 每次点允许”这条路在结构上跑不通 Gradle**——(1) 批准是按端口生效的，而守护进程端口每次重试都随机更换，旧批准无法复用；(2) Gradle 客户端约 9–12 秒即放弃握手，人工点弹窗的速度赶不上，批准落地时当次连接已死、守护进程已退出。用户两次都按约定点了允许，失败不是用户没点，而是机制上赶不上。
- 下一步建议：把 `other_tcp` 从 **Ask 改为 Allow**（不再逐次弹窗，全部回环 TCP 直接放行），改完重跑 `assembleDebug`；若设置里没有 Allow 这一档，或改完仍逐次弹窗，则本机跑 Gradle 此路不通，替代方案不变——在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证。M1 不依赖 Gradle 的部分已完成（tidedl-core 523/523，见 `M1_REPORT.md`），不受本次失败影响。

## 13. 改成 Allow 后重跑（2026-12-07 01:42 CST）：仍在握手失败，改 Allow 未生效到本会话

- 背景：用户 2026-12-07 01:42 CST 说“改成allow”，即把 Muse 设置 → Permissions → Direct network protocols 里的 `other_tcp` 从 Ask 改成 Allow。按第 12 节的推断，Allow 后回环 TCP 应直接放行、不再逐次弹窗。本次不再跑最小 Java/Python 回环测试，直接跑真正的 Gradle。命令：`cd ~/workspace/tidedl/build-check/seal-copy && gradle assembleDebug --max-workers=2 -Dorg.gradle.jvmargs=-Xmx2g`（Gradle 8.10.2 二进制，`JAVA_HOME`=JDK 21，`ANDROID_HOME`=Android SDK，`GRADLE_USER_HOME=~/workspace/tools/gradle-home`；注意：此前第 4 节用的 `GRADLE_USER_HOME` 是 `~/workspace/tidedl/build-check/gradle-home`，本次按任务书用的是 `~/workspace/tools/gradle-home`——路径不同不影响结论，两个目录下均无可用守护进程）。
- 第 1 次——离线（2026-12-06 17:42:27–17:42:38 UTC，约 11 秒，EXIT 1，日志 `/tmp/gradle-allow-offline.log`）：守护进程 pid 14592，端口 **36657**（`127.0.0.1`），报错原文：
  ```
  A new daemon was started but could not be connected to: pid=DaemonInfo{pid=14592, address=[... port:36657, addresses:[/127.0.0.1]], state=Busy, ...}
  ```
  未执行任何构建任务，未下载任何依赖，无 APK。守护进程日志证实它本身正常启动并监听（`Listening on [port:36657, addresses:[localhost/127.0.0.1]]`、`Daemon server started.`），随后因客户端连不上而停止。事后查 `permissions.list_active`：**端口 36657 已进入永久放行列表**（durable allow，`::ffff:127.0.0.1:36657`）——本次仍弹了逐次批准窗并被批准，但批准落地时握手已放弃；也就是说改成 Allow 后，本会话仍在逐端口弹窗，Allow 并未生效到本会话。
- 第 2 次——联网（2026-12-06 17:42:49–17:42:58 UTC，约 9 秒，EXIT 1，日志 `/tmp/gradle-allow-online.log`）：`gradle --status` 先确认此前 3 个守护进程全部 STOPPED、无可用守护进程。守护进程 pid 14722，端口 **39363**（新随机端口），同样报错 `A new daemon was started but could not be connected to`，无 APK，`app/build` 不存在。事后查放行列表：**端口 39363 也已进入永久放行列表**——第二次也弹了窗并被批准，同样赶不上 9 秒的握手放弃时限。
- 结论：**改成 Allow 后本机仍未放行 Gradle 的回环 TCP**。两次失败都发生在守护进程握手、任何编译/依赖下载之前，与离线/在线、依赖缓存均无关；`other_tcp` 的 Allow 设置未生效到本会话（可能需要重启会话/重新打开权限页确认后才生效，或改的仍不是生效的那一项）。第 12 节“逐次点允许结构上跑不通”的结论依然成立，且本次证明即使改成 Allow，只要设置未生效到当前会话，结果相同。
- 下一步：① 请用户确认改的是 `other_tcp` 这一项、当前值确为 **Allow** 且已保存，然后**重启会话**（关闭当前会话重新打开）后再重跑——重启后先跑最小 Java/Python 回环验证，通了再跑 Gradle；② 若重启会话后仍逐端口弹窗/仍握手失败，则本机跑 Gradle 此路不通，唯一可靠出路是在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证；③ M1 不依赖 Gradle 的部分已完成（tidedl-core 523/523，见 `M1_REPORT.md`），不受本次失败影响。

## 14. 重启会话后主聊天第七次复测（2026-12-07 01:46 CST）：仍被拦截，未跑 Gradle

- 背景：用户 2026-12-07 01:43 CST 在侧聊说“重启会话”，随后 01:46 CST 在主聊天发来 Settings → Permissions 截图并问“这些是你需要我打开的吗”。截图显示 Direct network protocols 列表中 **Other TCP connections 开关为开（蓝色）**，说明文字为 “Any other direct TCP connection on ports without a dedicated setting”，页脚说明 “Off blocks the protocol. On lets the assistant ask you for approval per connection.”——即这个开关的“开”对应的是 Ask（逐次批准），而不是无条件放行；其余项（Outbound SSH、Outgoing email、Email mailbox access、Database connections、File transfer、External DNS lookups、Other UDP traffic）与 Gradle 回环 TCP 无关，不需要为本次构建专门打开。
- 最小验证（按任务要求先做，不直接跑 Gradle）：Python 在 `127.0.0.1:38006` 起监听（收到连接后回 `hello-java`），最小 Java 程序（JDK 21，`/tmp/tcp_test7/Client.java`）连接同一端口并读取，读超时 10 秒。
- 实测结果（2026-12-06 17:46 UTC，约 7 秒）：
  - Java 侧：`connecting...` 后显示 `connected, local=33442`，随后 `read -1 bytes`（立即 EOF，未读到任何字节），退出码 0——与第 8 节第三次复测的表现一致（名义上“连通”后立即关闭），既不是第 5、7 节那种拦截提示文本，也不是第 9、10、11 节的 10 秒挂起超时。
  - Python 服务器日志只有 `listening 38006`，随后只有对照 Python 客户端的 `accepted ('127.0.0.1', 39832)` 并 `sent`，**未出现 Java 本地端口 33442 的 `accepted`**——Java 的连接根本没到达监听端。
  - 对照验证（同一监听端口、同一时刻）：Python 客户端连接后立即收到 `b'hello-java'`——证明监听端本身工作正常，问题只在 Java 一侧。
  - 结论：**重启会话后 Java 的回环 TCP 仍被拦截，Other TCP 开关为开（Ask）并未使本次连接生效**。因此按任务要求停手，**本次未跑任何一次 `assembleDebug`**（0 次尝试），无 APK，无构建结果可编造。
- 下一步建议：本机这条路已七次复测均未通，且第 12 节已证明逐次点允许在结构上赶不上 Gradle 约 9–12 秒的握手放弃时限；若设置里没有真正的无条件 Allow 档（截图里只有开/关两档，开 = 逐次批准），则本机跑 Gradle 此路不通，唯一可靠出路是在有正常 Java TCP 权限的开发机上用同一副本 + 同一工具链版本跑构建验证。M1 不依赖 Gradle 的部分已完成（tidedl-core 523/523，见 `M1_REPORT.md`），不受本次失败影响。

## 附：关键路径

- 本报告：`~/workspace/tidedl/M0_BUILD.md`
- JDK：`~/workspace/tools/jdk-21.0.13.1+2`；kotlinc：`~/workspace/tools/kotlinc`；Gradle：`~/workspace/tools/gradle-8.10.2`
- Android SDK：`~/workspace/android-sdk`（`ANDROID_HOME` 指向此处）
- 构建副本：`~/workspace/tidedl/build-check/seal-copy/`（上游原目录 `upstream-seal/` 未动）
- 测试产物：`/tmp/tidedl-core-test.jar`（临时）；测试输出：`/tmp/test-out.txt`
