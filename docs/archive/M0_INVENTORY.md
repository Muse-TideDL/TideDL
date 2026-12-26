# TideDL M0 代码盘点（Seal 上游结构 + tidedl-core 集成点 + 重命名清单）

- 日期：2026-12-06
- 盘点对象：`~/workspace/tidedl/upstream-seal/`（只读，未修改）与 `~/workspace/tidedl/tidedl-core/`
- 上游：https://github.com/JunkFood02/Seal，commit `5a4f5fb920e668424b4ffffa321d36f269c2e019`（`docs(readme): update sponsor info`，2026-11-25）
- 计划书：`~/workspace/your_files/seal-video-downloader-plan/seal-video-downloader-plan.pdf`
- 状态：本文件只做盘点与清单，**未改任何源码、未执行重命名**。`M0_BUILD.md`（构建验证）仍缺失，见 §7。

## 0. 基线快照

| 项 | 实测值 |
|---|---|
| 上游版本 | `buildSrc/src/main/kotlin/Version.kt`：`Version.Alpha(2, 0, 0, 5)` → versionName `2.0.0-alpha.5`；`app/build.gradle.kts`：versionCode `200_000_150`（与 `currentVersion.code` 一致性校验 `check(versionCode == currentVersionCode)`） |
| Kotlin/AGP | Kotlin `2.0.20`、AGP `8.7.2`、compileSdk/targetSdk `35`、minSdk `24`、JVM toolchain `21`（`gradle/libs.versions.toml`、`app/build.gradle.kts`） |
| ABI | `ABI_FILTERS=arm64-v8a`（`gradle.properties`）；release 默认分 ABI 包 + universal APK，输出名 `Seal-${versionName}-${name}.apk` |
| 代码规模 | `app/src/main/java` 下 **126 个 `.kt` 文件**；包根 `com.junkfood.seal`；另有 `:color` 子模块（命名空间 `com.junkfood.seal.color`，compileSdk 34、minSdk 21） |
| 改名波及面（实测 grep） | 含 `junkfood` 的文件 **151 个**（kt/kts/xml/txt/md）；含 `seal`（不区分大小写）的 `.kt` 文件 **129 个** |
| 许可证 | `LICENSE` 为 GPL-3.0 全文；`README.md` License 节另有**名称使用禁令**（见 §5 开头引用） |
| tidedl-core | 25 文件、约 2247 行 main Kotlin（不含测试），纯标准库零第三方依赖，`group = "com.tidedl"`，version `0.1.0`，Kotlin `2.0.21`、JDK 17 |

## 1. 上游工程结构

### 1.1 顶层与构建

| 文件 | 内容 |
|---|---|
| `settings.gradle.kts` | `rootProject.name = "Seal"`；`include(":app")`、`include(":color")`；仓库 google()/mavenCentral()/mavenLocal()，`FAIL_ON_PROJECT_REPOS` |
| `build.gradle.kts`（根） | 各插件 `apply false`：android.application/library、kotlin.android、kotlin.serialization、ksp、compose.compiler、room |
| `gradle/libs.versions.toml` | 全部版本目录。关键：youtubedl-android `0.17.3`（**JunkFood02 fork**：`io.github.junkfood02.youtubedl-android`，library/ffmpeg/aria2c 三件套；yausername 上游坐标已注释掉）、okhttp `5.0.0-alpha.10`、room `2.6.1`、ksp `2.0.20-1.0.25`、mmkv `1.3.12`（注：pin v1.3.x 为保 32 位支持）、koin `4.0.0`、coil `2.5.0`、compose BOM `2025.03.01`（alpha 通道） |
| `gradle.properties` | `ABI_FILTERS=arm64-v8a`、`android.nonTransitiveRClass=true`、`org.gradle.configuration-cache=true`、JVM `-Xmx2048m` |
| `buildSrc/src/main/kotlin/Version.kt` | 版本唯一来源（见 §0）；`app/build.gradle.kts` 的 versionName/versionCode 均由此派生 |
| `app/build.gradle.kts` | `applicationId = "com.junkfood.seal"`；`namespace = "com.junkfood.seal"`；flavors：`generic`（默认）、`githubPreview`（applicationIdSuffix `.preview`、app_name `Seal Preview`）、`fdroid`；debug：suffix `.debug`、app_name `Seal Debug`；release 开 minify + shrinkResources；`room { schemaDirectory("$projectDir/schemas") }`；`keystore.properties` 存在时用 `githubPublish` 签名 |
| `color/build.gradle.kts` | `:color` 库模块，namespace `com.junkfood.seal.color` |
| `app/schemas/com.junkfood.seal.database.AppDatabase/` | Room schema 导出目录（随 `AppDatabase` 版本走） |

### 1.2 AndroidManifest（`app/src/main/AndroidManifest.xml`）

| 声明 | 内容 |
|---|---|
| Application | `android:name=".App"`；icon/roundIcon `@mipmap/ic_launcher(_round)`；label `@string/app_name`；`requestLegacyExternalStorage=true` |
| MainActivity | LAUNCHER + `ACTION_SEND`（text/plain）+ `ACTION_VIEW`（http/https、video/\*、audio/\*）；`singleTask`；theme `Theme.Seal` |
| QuickDownloadActivity | 分享弹窗入口；`ACTION_SEND` + `ACTION_VIEW`；`singleInstance`、`excludeFromRecents`；theme `Theme.Seal.Dialog` |
| DownloadService | 前台服务，`foregroundServiceType="specialUse"`，exported=false |
| FileProvider | authority `${applicationId}.provider`，`@xml/provider_paths` |
| NotificationActionReceiver | 通知动作广播接收器 |
| 权限 | INTERNET、ACCESS_NETWORK_STATE、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE、POST_NOTIFICATIONS（33+）、REQUEST_INSTALL_PACKAGES、MANAGE_EXTERNAL_STORAGE、WRITE_EXTERNAL_STORAGE（≤29）、REQUEST_IGNORE_BATTERY_OPTIMIZATIONS |

### 1.3 Kotlin 源码清单（`app/src/main/java/com/junkfood/seal/`，126 文件）

#### 入口与应用级

| 文件 | 作用 |
|---|---|
| `App.kt` | `Application` 子类。`onCreate`：MMKV 初始化 → Koin 启动 → `YoutubeDL.init` / `FFmpeg.init` / `Aria2c.init`（IO 协程内，失败进 `CrashReportActivity`）→ 从数据库读 Cookie 写 `cookies.txt` → `UpdateUtil.deleteOutdatedApk()` → 读下载目录偏好 → 建通知渠道。companion：`startService()/stopService()`（bind/unbind `DownloadService`）、`videoDownloadDir/audioDownloadDir`、`getVersionReport()`、`isFDroidBuild()/isDebugBuild()`、`privateDownloadDir` |
| `MainActivity.kt` | `AppCompatActivity` + Compose `setContent`：`SealTheme` → `AppEntry(dialogViewModel)`。`onNewIntent`/`getSharedURL()`：ACTION_VIEW 取 `dataString`，ACTION_SEND 用 `matchUrlFromSharedText()` 抽链接 → `DownloadDialogViewModel.Action.ShowSheet` |
| `QuickDownloadActivity.kt` | 分享/打开链接时的轻量弹窗 Activity，同样 `getSharedURL()`，直出 `DownloadDialog`（`DownloadDialogViewModel` + `FormatPage` + `PlaylistSelectionPage`） |
| `CrashReportActivity.kt` | 未捕获异常兜底页（`App` 设了默认异常处理器 + 内核初始化失败时跳转） |
| `DownloadService.kt` | **名义上的前台服务，类注释写明 "This `Service` does nothing"**：仅在 `onBind` 时 `startForeground(SERVICE_NOTIFICATION_ID, …)` 保活，`onUnbind` 时 stop。自 `App.startService()` 以 bind 方式拉起，任务数为 0 时 `App.stopService()` 解绑 |
| `NotificationActionReceiver.kt` | 通知按钮（取消等）→ 调 `Downloader.onProcessCanceled(taskId)`（走 legacy `Downloader` 对象） |

#### 下载链路（核心）

| 文件 | 作用 |
|---|---|
| `download/DownloaderV2.kt` | **现役下载引擎编排层**。`DownloaderV2` 接口（`enqueue/cancel/restart/remove/getTaskStateMap`）；`DownloaderV2Impl`：`SnapshotStateMap<Task, Task.State>` 内存任务表，`MAX_CONCURRENCY = 3`，`doYourWork()` 按状态排序取 Idle/ReadyWithInfo 推进；`fetchInfo()` → `DownloadUtil.fetchVideoInfoFromUrl`；`download()` → `DownloadUtil.downloadVideo`；`cancelImpl()` → `YoutubeDL.destroyProcessById(taskId)` + 取消协程 Job；`enqueueFromBackup()` 恢复：`PreferenceUtil.decodeTaskListBackup()`，FetchingInfo/Idle→Canceled(FetchInfo)，Running→Canceled(Download)，ReadyWithInfo→Canceled(Download)；每变必 `PreferenceUtil.encodeTaskListBackup()` 写 MMKV（键 `TASK_LIST`）。另有 `FakeDownloaderV2` 空实现（预览用） |
| `download/Task.kt` | `@Serializable data class Task(url, type: TypeInfo, preferences: DownloadPreferences, id)`，id = `"$url_${type.id}_${preferences.hashCode()}"`。`TypeInfo`：`URL` / `Playlist(index)` / `CustomCommand(template)`。`State(downloadState, videoInfo, viewState)`。`DownloadState` 密封接口（8 态）：Idle / FetchingInfo(job, taskId) / ReadyWithInfo / Running(job, taskId, progress, progressText) / Canceled(action, progress?) / Error(throwable, action) / Completed(filePath?)，`Comparable` 按 ordinal 排序（Running=0 … Completed=6）；`Cancelable`/`Restartable` 两个子接口 |
| `download/TaskFactory.kt` | `createWithConfigurations(videoInfo, formatList, videoClips, splitByChapter, newTitle, subtitles…)`：算总大小、拼 formatId（`+` 连接）、处理音频-only/多音轨、字幕语言 → 生成 `Task` + `ReadyWithInfo` 的 `TaskWithState`（供格式选择页确认后直接入队） |
| `util/DownloadUtil.kt` | **下载参数与执行的唯一汇聚点**（约 1000+ 行）。`DownloadPreferences`（约 50 字段的 `@Serializable` data class，`createFromPreferences()` 从 MMKV 读）+ `EMPTY`；`OUTPUT_TEMPLATE_DEFAULT = "%(title).200B.%(ext)s"`、`OUTPUT_TEMPLATE_ID = "%(title).200B [%(id)s].%(ext)s"` 等 yt-dlp `-o` 模板常量；`fetchVideoInfoFromUrl()`（`--dump-single-json`/`--dump-json` + playlist-items，`-R 1`、`--socket-timeout 5`）；`getPlaylistOrVideoInfo()`（`--flat-playlist --dump-single-json`）；`downloadVideo()`：组装 `YoutubeDLRequest`（cookies/proxy/ipv4/限速/aria2c/`--concurrent-fragments`/SponsorBlock/字幕/缩略图/章节切分/视频片段/`-P` 输出目录 + `temp:` 临时目录/`--download-archive` 去重检查）→ `YoutubeDL.getInstance().execute(request, processId=taskId, callback)` → `onFinishDownloading()`（扫媒体库 `FileUtil.scanFileToMediaLibraryPostDownload` 或移 SD 卡 → `DatabaseUtil.insertInfo` 入库；privateMode 则不入库）；`executeCustomCommandTask()` / `executeCommandInBackground()`（自定义命令模板，`--config-locations` 写临时 config）；Cookie：`getCookieListFromDatabase()` 直读 WebView SQLite（`app_webview/Default/Cookies`，`OPEN_READONLY`）→ `toCookiesFileContent()` 生成 Netscape 格式；`enableCookies()` 加 `--cookies <cacheDir/cookies.txt>` + 可选 UA header；`enableAria2c()` 加 `--downloader libaria2c.so` |
| `Downloader.kt`（legacy） | 旧版下载器对象，**仍在使用**：`CustomCommandTask` 状态机（TaskListPage/TaskLogPage 展示）、`downloaderState`（`YtdlpUpdater` 订阅）、`executeCommandWithUrl()`、`onProcessCanceled/onProcessStarted/onTaskStarted…` 等回调。自定义命令任务与 yt-dlp 更新状态走它，常规下载走 `DownloaderV2`。两者并存 |
| `util/VideoInfo.kt` | yt-dlp `--dump-json` 的反序列化模型：`VideoInfo`（id/title/formats/thumbnail/uploader/uploadDate/extractor/extractorKey/webpageUrl/originalUrl/duration/filesize/vcodec/acodec/requestedDownloads…）、`Format`、`PlaylistResult`、`Thumbnail`、`SubtitleFormat`、`Chapter`、`VideoClip` 等 |

#### 持久化：Room + MMKV（无 DataStore）

| 文件 | 作用 |
|---|---|
| `database/AppDatabase.kt` | `@Database(version = 5)`，实体：`DownloadedVideoInfo`、`CommandTemplate`、`CookieProfile`、`OptionShortcut`；autoMigrations 1→2→3→4→5；唯一 DAO：`videoInfoDao()` |
| `database/VideoInfoDao.kt` | 单个 `@Dao` 管全部 4 张表：下载历史（insert/getFlow/getById/getByPath/delete，`insertInfoDistinctByPath` 按 path 去重）、CommandTemplate 全套 CRUD、CookieProfile 全套 CRUD、OptionShortcut 全套 CRUD |
| `database/objects/DownloadedVideoInfo.kt` | `@Entity`：id（自增主键）、videoTitle、videoAuthor、videoUrl、thumbnailUrl、videoPath、extractor（默认 "Unknown"）——**只有已完成下载的历史，没有进行中任务表** |
| `database/objects/CookieProfile.kt` | `@Entity`：id、url、content（**Cookie 内容明文存 Room**，见 §6 R5） |
| `database/objects/CommandTemplate.kt` | `@Entity`：自定义 yt-dlp 命令模板（id/name/template） |
| `database/objects/OptionShortcut.kt` | `@Entity`：下载选项快捷方式 |
| `database/backup/Backup.kt`、`BackupUtil.kt` | 备份/导入导出的数据结构与工具（供设置页 ExportImportDialog 用） |
| `util/DatabaseUtil.kt` | DAO 门面：`insertInfo/getDownloadHistoryFlow/getTemplateFlow/getCookiesFlow/getShortcuts`、各 CRUD、`importBackup/importTemplatesFromJson/deleteInfoList`（可连带删文件） |
| `util/PreferenceUtil.kt` | **MMKV 唯一入口**（`MMKV.defaultMMKV()`）。约 70 个偏好键常量（`VIDEO_DIRECTORY`/`AUDIO_DIRECTORY`/`OUTPUT_TEMPLATE`/`YT_DLP_VERSION`/`YT_DLP_UPDATE_CHANNEL`/`YT_DLP_UPDATE_TIME`/`COOKIES`/`PROXY`/`ARIA2C`/`SPONSORBLOCK`/`TASK_LIST`/`SAVED_LINKS` 等）；`String.getString/getInt/getBoolean/getLong/update*` 扩展；`encodeTaskListBackup/decodeTaskListBackup`（任务表 JSON 序列化进 MMKV）；`getTemplate()/initializeTemplateSample()`；`AppSettingsStateFlow`（深色主题/动态取色/种子色/调色板风格）；`COOKIE_HEADER = "# Netscape HTTP Cookie File\n# Auto-generated by Seal built-in WebView\n"`。**注意：没有使用 DataStore；设置与任务备份都在 MMKV** |

#### 通知与文件

| 文件 | 作用 |
|---|---|
| `util/NotificationUtil.kt` | `CHANNEL_ID="download_notification"`、`SERVICE_CHANNEL_ID="download_service"`、`NOTIFICATION_GROUP_ID="seal.download.notification"`、`SERVICE_NOTIFICATION_ID=123`。`createNotificationChannel()`、`makeServiceNotification()`、`notifyProgress()`、`finishNotification()`、`notifyError()`（含错误报告）、`makeNotificationForCustomCommand()`、`updateServiceNotificationForPlaylist()`、`cancelNotification/cancelAllNotifications/areNotificationsEnabled` |
| `util/FileUtil.kt` | 路径工具：`getCookiesFile()` = `cacheDir/cookies.txt`；`getConfigFile(suffix)` = `cacheDir/config*.txt`；`getArchiveFile()` = `filesDir/archive.txt`；`getExternalTempDir()`、`getSdcardTempDir(id)`、`getInternalTempDir()` = `filesDir/tmp`；`getExternalDownloadDirectory()` / `getExternalPrivateDownloadDirectory()`；`scanFileToMediaLibraryPostDownload/scanDownloadDirectoryToMediaLibrary`；`moveFilesToSdcard`；`getFileProvider()` = `"$packageName.provider"`；`writeContentToFile`；`getRealPath(treeUri)` |
| `util/TextUtil.kt`、`DateTimeUtil.kt`、`LanguageSettings.kt` | 链接抽取（`matchUrlFromSharedText`）、时间格式化、语言切换 |

#### 更新

| 文件 | 作用 |
|---|---|
| `util/UpdateUtil.kt` | `OWNER="JunkFood02"`、`REPO="Seal"`（**App 自更新指向 Seal 仓库**，重命名必改）；`updateYtDlp()`：按 `YT_DLP_UPDATE_CHANNEL`（STABLE/NIGHTLY，默认 NIGHTLY）调 `YoutubeDL.updateYoutubeDL()`，成功后写 `YT_DLP_VERSION` + `YT_DLP_UPDATE_TIME`；`checkForUpdate()`：拉 `api.github.com/repos/JunkFood02/Seal/releases`，按 `Version` 比较；`downloadApk()`：按 `Build.SUPPORTED_ABIS` 首选 ABI 找 asset、`downloadFileWithProgress` 写 `getExternalFilesDir("apk")/latest.apk`；`installLatestApk()`（FileProvider + ACTION_VIEW）；`deleteOutdatedApk()`；自带 `Version` 密封类（Stable/Beta/Alpha/RC）与 `String?.toVersion()`（正则 `v?(\d+)\.(\d+)\.(\d+)(-(\w+)\.(\d+))?`） |
| `ui/page/YtdlpUpdater.kt` | 启动时自动更新 yt-dlp 的 Composable：订阅 legacy `Downloader.downloaderState`，检查 `YT_DLP_AUTO_UPDATE`、`YT_DLP_UPDATE_INTERVAL`（默认 1 周）、网络是否计费 |
| `ui/page/AppUpdater.kt` | App 自更新 Composable（调 `UpdateUtil.checkForUpdate/downloadApk/installLatestApk`） |
| `ui/page/settings/general/YtdlpUpdateDialog.kt`、`ui/page/settings/about/UpdatePage.kt` | yt-dlp 更新通道/设置页、App 更新页 |

#### UI 入口与导航

| 文件 | 作用 |
|---|---|
| `ui/page/AppEntry.kt` | 导航根：`NavHost(startDestination = Route.HOME)` + `NavigationDrawer`；顶级目的地 HOME / TASK_LIST / SETTINGS_PAGE / DOWNLOADS；`settingsGraph()` 含 20+ 子路由；常驻 `AppUpdater()` + `YtdlpUpdater()`；抽屉 footer 显示 `app_name + versionName + 当前路由` |
| `ui/common/Route.kt` | 全部路由常量（HOME/DOWNLOADS/PLAYLIST/SETTINGS/FORMAT_SELECTION/TASK_LIST/TASK_LOG/APPEARANCE/…/COOKIE_GENERATOR_WEBVIEW/AUTO_UPDATE/DONATE/TROUBLESHOOTING 等 22 个） |
| `ui/page/downloadv2/DownloadPageV2.kt` | 首页（V2 版下载页）；`ui/page/download/DownloadPage.kt` 为旧版首页（是否仍被引用未逐一核实，见 §7） |
| `ui/page/downloadv2/configure/DownloadDialogViewModel.kt` | **预览→入队的中枢 ViewModel**（Koin 注入 `DownloaderV2`）。`Action.FetchPlaylist` → `DownloadUtil.getPlaylistOrVideoInfo` → PlaylistResult/VideoInfo；`Action.FetchFormats` → `DownloadUtil.fetchVideoInfoFromUrl`；`Action.DownloadWithPreset` → `urlList.forEach { downloader.enqueue(Task(url, preferences)) }`；`Action.RunCommand` → `Task(TypeInfo.CustomCommand)` 入队；`FormatPage`/`PlaylistSelectionPage`/`InputUrlDialog`/`DownloadDialogV2` 为其配套 UI |
| `ui/page/downloadv2/configure/DownloadDialogV2.kt`、`FormatPage.kt`、`PlaylistSelectionPage.kt`、`InputUrlDialog.kt` | 下载配置弹窗、格式选择、播放列表选择、输入链接 |
| `ui/page/videolist/VideoListPage.kt`、`VideoListViewModel.kt`、`VideoDetailDrawer.kt` | 下载历史页（读 `DatabaseUtil.getDownloadHistoryFlow()`） |
| `ui/page/command/TaskListPage.kt`、`TaskLogPage.kt` | 自定义命令任务列表/日志页（读 legacy `Downloader.mutableTaskList`） |
| `ui/page/settings/…`（约 30 文件） | 设置页：通用/格式/字幕/目录/网络（`CookieProfilesPage`、`CookiesViewModel`、`WebViewPage` 内嵌 WebView 取 Cookie）/外观（`AppearancePreferences`、`DarkThemePreferences`、`LanguagesPage`）/命令模板/关于（`AboutPage`、`CreditsPage`、`SponsorPage`、`UpdatePage`）/排障 |
| `ui/theme/Theme.kt`、`ColorScheme.kt`、`Shape.kt`、`Type.kt` | `SealTheme(darkTheme, isHighContrastModeEnabled)`（Material3 + Monet 动态取色）；`DEFAULT_SEED_COLOR = 0xa3d48d`（绿色种子色，`ColorScheme.kt:159`）；`PreviewThemeLight`（已标注 @Deprecated "Use SealTheme instead"） |
| `ui/svg/`、`ui/component/` | 矢量图标（含 `drawablevectors/`）、通用组件 |
| `util/SponsorUtil.kt`、`util/SponsorData.kt`、`ui/component/SponsorItem.kt`、`ui/page/settings/about/SponsorPage.kt` | 赞助者展示（GitHub Sponsors 数据） |

#### 其他

| 文件 | 作用 |
|---|---|
| `util/PreferenceUtil.kt` 的 `TEMPLATE_EXAMPLE` | 默认自定义命令模板 `--no-mtime -S "ext"` |
| `app/src/main/res/values/strings.xml` | 含 "Seal" 字样的字符串共 **5 处**：`app_name`="Seal"、`service_title`="Seal is downloading…"、`custom_command_usage_msg`（"…Seal makes it easier to use yt-dlp…"）、`sponsor_msg`（"Seal will be always free and open source…"）、`auto_update_disabled_msg`（含 %1$s/%2$s 占位与 "in Seal"）。其余约 70 个 `values-*` 语言目录为翻译 |
| `app/src/main/res/values/themes.xml` | `Theme.Seal`、`Theme.Seal.Dialog`（父 `Theme.Material3.DayNight.NoActionBar`） |
| `app/src/main/res/drawable/seal.xml` | Seal 标志矢量图；`ic_launcher_foreground.xml` / `ic_launcher_monochrome.xml` 为自适应图标前景/单色层 |
| `app/src/main/res/mipmap-{hdpi,mdpi,xhdpi,xxhdpi,xxxhdpi}/` + `mipmap-anydpi-v26/ic_launcher(.round).xml` | 启动图标各密度 PNG + 自适应图标 XML |
| `fastlane/metadata/android/` | **20 个语言目录**（ar-SA、bn、de-DE、en-US、es、fr-FR、hi、hr、id、it、ja、ml、nb-NO、nl-NL、pt-BR、ru、th、uk、vi、zh-CN、zh-TW）；每目录 `title.txt`（en-US 为 "Seal"）、`short_description.txt`（en-US："Video/Audio downloader designed and themed with Material You"）、`full_description.txt`、多版本 `changelogs/*.txt`；`en-US/images/icon.png` + `phoneScreenshots/` |
| `translations/` | README 各语言版（README-zh_Hans.md 等） |

### 1.4 关键链路时序（现状）

1. **启动**：`App.onCreate` → MMKV + Koin（`DownloaderV2Impl` 单例 + 4 个 ViewModel）→ IO 协程 `YoutubeDL.init` / `FFmpeg.init` / `Aria2c.init`（youtubedl-android 内嵌 CPython 3.11.10 + yt-dlp；FFmpeg/aria2c 为 native .so）→ Cookie 入库文件 → 删过期 APK。
2. **分享/粘贴链接**：`MainActivity.onNewIntent` 或 `QuickDownloadActivity` → `matchUrlFromSharedText` → `DownloadDialogViewModel.ShowSheet` → 用户选类型 → `FetchFormats`/`FetchPlaylist` 调 `DownloadUtil` 做 `--dump-single-json` 预览 → `FormatPage` 选格式 → `TaskFactory.createWithConfigurations` → `DownloaderV2.enqueue(Task)`。
3. **下载**：`DownloaderV2Impl.doYourWork`（并发 3）→ `fetchInfo`（Idle→FetchingInfo→ReadyWithInfo）→ `download`（Running，进度回调同时推 `NotificationUtil.notifyProgress`）→ 完成时 `onFinishDownloading` 扫媒体库 + `DatabaseUtil.insertInfo` 写历史 → 失败/取消进 Error/Canceled，可 `restartImpl` 重试。
4. **恢复**：重启后 `enqueueFromBackup` 从 MMKV 的 `TASK_LIST` 读回未完成任务，Running/FetchingInfo 一律降级为 Canceled（**不自动续跑**，靠用户手动 restart；断点续传依赖 yt-dlp 自身 `.part` 文件）。
5. **更新**：应用内 `AppUpdater` 查 Seal GitHub releases；yt-dlp 由 `YtdlpUpdater` 按周自动调库内 `updateYoutubeDL()` 热更新。

## 2. tidedl-core → Seal 壳集成点（共 18 个）

> 约定：Seal 侧为现状文件/类/函数；tidedl-core 侧为 `~/workspace/tidedl/tidedl-core/src/main/kotlin/com/tidedl/core/…` 的接口；“要改什么”指 M1 接壳时的工作量。编号 I-01…I-18。

| # | 集成点 | Seal 现状 | tidedl-core 对应 | 要改什么 | 风险 |
|---|---|---|---|---|---|
| I-01 | 模块引入 | `settings.gradle.kts`（`include(":app")`、`:color`）、`app/build.gradle.kts`（`implementation(project(":color"))` 等） | `tidedl-core/build.gradle.kts`（纯 JVM 库，Kotlin 2.0.21、JDK 17；`service/android/**` 已排除 JVM 编译） | 壳工程 `settings.gradle.kts` 加 `include(":tidedl-core")`；app 加 `implementation(project(":tidedl-core"))`；Kotlin 插件版本以壳工程（2.0.20）为准对齐；`service/android/DownloadForegroundService.kt` 改由 app 模块编译 | 低。注意 tidedl-core 的 `build.gradle.kts` 是独立配置，接入时以壳 Gradle 为准调整 |
| I-02 | 依赖注入 | `App.kt` 的 `startKoin { modules(module { single<DownloaderV2> { DownloaderV2Impl(androidContext()) }; viewModel { DownloadDialogViewModel(get()) } … }) }` | `Engine`、`TaskStore`、`QueueScheduler`、`KernelUpdater` 接口（`Engine.kt`、`queue/TaskStore.kt`、`queue/QueueScheduler.kt`、`update/KernelUpdater.kt`） | 在同一 Koin module 里注册：`YtDlpEngine`（需 Context + youtubedl-android）、`TaskStore` 的 Room 实现、`QueueScheduler` 单例、`KernelUpdater`；`DownloadDialogViewModel` 改为注入 `Engine`/`QueueScheduler`（或保留 `DownloaderV2` 作过渡适配） | 中。Koin module 是唯一装配点，漏注册即运行时崩溃；建议接壳时先并行保留 `DownloaderV2` 再切换 |
| I-03 | 内核初始化 | `App.kt` 的 IO 协程：`YoutubeDL.init(this@App)`、`FFmpeg.init`、`Aria2c.init`；失败 → `startCrashReportActivity` | `YtDlpEngine`（`version()` / `checkForUpdate()`）、`update/KernelUpdater.kt` 的 `LocalKernelUpdater` | 在同一协程内完成 `YtDlpEngine` 初始化并把 `YoutubeDL.version()` 写回 `KernelUpdater.currentVersion()`；初始化失败的兜底策略保持与现有一致（CrashReportActivity） | 低。youtubedl-android 的 init 仍是唯一初始化入口，不可绕过 |
| I-04 | 链接路由 | `MainActivity.getSharedURL()`、`QuickDownloadActivity.getSharedURL()`（`matchUrlFromSharedText`，`util/TextUtil.kt`）、`DownloadDialogViewModel.Action.ShowSheet` | `router/LinkRouter.kt`（`route(url): RouteResult`）、`router/SiteCatalog.kt`（21 站点） | 分享/粘贴入口先过 `LinkRouter.route`：短链（`needsResolve=true`）先解析跳转再路由；`UNSUPPORTED` 仍可走 yt-dlp 通用 probe 兜底（`RouteResult.fallbackNote`）；`MIXED_POST` 分流到 I-16 | 中。`matchUrlFromSharedText` 与 `LinkRouter` 的归一化规则要统一，否则同一链接两处判定不一致 |
| I-05 | 预览 probe | `DownloadDialogViewModel.fetchFormat()` / `fetchPlaylist()` → `DownloadUtil.fetchVideoInfoFromUrl()` / `getPlaylistOrVideoInfo()`（`--dump-single-json` / `--flat-playlist`） | `Engine.probe(url, options): ProbeOutcome`（`Success(ProbeResult)` / `Failure(EngineError)`）、`YtDlpEngine.probe`（TODO：调 `YoutubeDL.getInstance().getInfo(…)` 或 `--dump-single-json` 解析为 `ProbeResult`） | `YtDlpEngine.probe` 内复用 `DownloadUtil.fetchVideoInfoFromUrl` 的请求组装逻辑（或直接调用它再把 `VideoInfo` 映射为 `ProbeResult`/`MediaItem`/`FormatOption`）；`DownloadDialogViewModel` 的 `SelectionState.FormatSelection/PlaylistSelection` 改为消费 `ProbeResult` | 中。`VideoInfo`（Seal 的 yt-dlp JSON 模型）与 `ProbeResult` 是两套模型，映射字段（标题/作者/时长/格式列表/缩略图）须逐字段核对，`formats` 为空、直播、`vcodec=="none"`（纯音频）等边界易丢 |
| I-06 | 下载执行 | `DownloaderV2Impl.fetchInfo()/download()` → `DownloadUtil.downloadVideo(videoInfo, taskId, downloadPreferences, progressCallback)`；`MAX_CONCURRENCY = 3`；取消用 `YoutubeDL.destroyProcessById(taskId)` | `Engine.download(task, options, listener): DownloadHandle`、`YtDlpEngine.download`（TODO：`buildCommandArgs` 已实现，执行接 youtubedl-android）、`DownloadHandle.cancel()`、`queue/QueueScheduler.kt`（默认并发 2，`takeNext/onTaskFinished/onProgress`） | 二选一（见 §6 R1）：要么 `QueueScheduler` 驱动 `YtDlpEngine.download`、逐步替换 `DownloaderV2Impl` 的 `doYourWork`；要么 `YtDlpEngine` 只作参数生成器（`buildCommandArgs`），执行仍走 `DownloadUtil.downloadVideo`。取消必须映射到 `destroyProcessById`；并发数 3 vs 2 要定一个 | **高，见 §6 R1**。这是本次盘点发现的最大集成风险 |
| I-07 | 任务队列持久化 | `DownloaderV2Impl.taskStateMap`（内存 `SnapshotStateMap`，Compose 状态驱动 UI）+ `PreferenceUtil.encodeTaskListBackup/decodeTaskListBackup`（MMKV 键 `TASK_LIST`，整表 JSON）；**Room 里没有进行中任务表**，只有已完成历史 | `queue/TaskStore.kt`（Room DAO 风格接口：`upsert/getById/getByStatus/getByGroupId/getRecoverable/deleteById/deleteTerminal`；`InMemoryTaskStore` 仅供测试）、`queue/DownloadTask.kt`、`queue/TaskStateMachine.kt`（QUEUED/DOWNLOADING/PAUSED/FAILED/COMPLETED/CANCELLED 六态）、`queue/QueueScheduler.kt`（`recoverAfterRestart`：DOWNLOADING→QUEUED，PAUSED/FAILED 保持） | 给 `DownloadTask` 加 `@Entity`、新建 `TaskDao` 与数据库（二选一：并入 `AppDatabase` 则 version 5→6 + AutoMigration；或新建独立 `TideDlDatabase` 从 version 1 起——推荐后者，隔离迁移风险）；`InMemoryTaskStore` 换成 Room 实现；调用方只依赖 `TaskStore` 接口不动 | **高**。状态机是两套：Seal `DownloadState` 8 态（含 FetchingInfo/ReadyWithInfo 两个中间态）vs tidedl-core `TaskStatus` 6 态；`Task.id`（`url_type_prefsHash`）与 `DownloadTask.id` 的生成规则不同，去重键须统一，否则恢复后出现重复任务 |
| I-08 | 命名归档 | `DownloadUtil.OUTPUT_TEMPLATE_*`（`%(title).200B.%(ext)s` 等 yt-dlp 占位符）、`OUTPUT_TEMPLATE` 偏好（默认 `OUTPUT_TEMPLATE_ID`）、`downloadVideo()` 内拼 `-o` 与 `-P`（含 `PLAYLIST_TITLE_SUBDIRECTORY_PREFIX`、`subdirectoryExtractor`、SD 卡分支） | `naming/NamingTemplate.kt`（`render`：视频 `{作者}/{日期} {标题} [{清晰度}].{ext}`、音频 `{作者}/{日期} {标题}.{ext}`、图集 `{站点}/{作者}/{帖子ID}/{序号}.{ext}`；`sanitizeComponent` / `truncateSegment`（单段 100 字符）/ `resolveUniquePath` / `normalizeDate`） | **不能直接替换**：Seal 的 `-o` 是 yt-dlp 运行时占位符，tidedl-core 的模板是下载前纯 Kotlin 渲染。接法二选一：(a) 渲染结果作为 `-o` 的静态前缀/目录部分（如 `{作者}/{日期} {标题}` 拼进 `-o`，扩展名仍留 `%(ext)s`）；(b) 仅用于“设置页实时预览示例”（`NamingTemplate.examples()` 可直接用），实际下载仍用现有 `-o`。`resolveUniquePath` 需调用方传入已存在路径集合 | 中。`%(title).200B` 的 200 字节截断与 `truncateSegment` 的 100 字符截断语义不同，混用会产生双重截断；图集模板只在 I-16 的图片提取器里才真正落地 |
| I-09 | 前台服务与通知 | `DownloadService`（bound 服务，onBind 时 startForeground，本身 "does nothing"）；`App.startService()/stopService()` 按运行中任务数开关；`NotificationUtil`（`SERVICE_NOTIFICATION_ID=123`、`NOTIFICATION_GROUP_ID="seal.download.notification"`、`makeServiceNotification/notifyProgress/finishNotification/notifyError`） | `service/android/DownloadForegroundService.kt`（Android 真身骨架：`startForeground`、通知渠道、恢复、拉取循环、命令分发）、`service/DownloadServiceContract.kt`（`DownloadNotificationSink`：`showForeground/showCompleted/showFailed/hide`；`ServiceCommand`：Pause/Resume/Cancel/CancelAll/StopService；`DownloadServiceHost`） | 把 `DownloadForegroundService.kt` 移入 app 模块 service 包（或直接引用），Manifest 注册（现有 `.DownloadService` 声明要改为新服务或并存过渡），用 `NotificationUtil` 实现 `DownloadNotificationSink`，启动时调 `scheduler.recoverAfterRestart(store.getRecoverable())` | 中。生命周期模型不同：Seal 是 bind 式（任务数为 0 即解绑 stop），tidedl-core 是 startForeground 式常驻拉取循环；切换时 `App.startService/stopService` 的开关条件要重写，否则服务常驻耗电或任务中途被杀 |
| I-10 | 内核更新 | `UpdateUtil.updateYtDlp()`（调库内 `YoutubeDL.updateYoutubeDL(STABLE/NIGHTLY)`，成功写 `YT_DLP_VERSION` + `YT_DLP_UPDATE_TIME`）；`YtdlpUpdater.kt`（按周自动）；`YtdlpUpdateDialog.kt` / `UpdatePage.kt`；App 自更新：`UpdateUtil.checkForUpdate/downloadApk/installLatestApk`（`OWNER="JunkFood02"`、`REPO="Seal"`） | `update/KernelUpdater.kt`（`KernelUpdater` 接口：`currentVersion/checkUpdate/downloadUpdate/applyUpdate/rollback`；`KernelVersion` 支持日期版与语义版比较；`LocalKernelUpdater` 为内存骨架，真实下载/sha256 校验/备份替换在 TODO 里） | yt-dlp 更新：`LocalKernelUpdater` 的 yt-dlp 分支直接委托 `UpdateUtil.updateYtDlp()`（库内热更新已验证可用，不自研）；gallery-dl 分支**按 M0 方案 B 冻结**（`M0_GALLERYDL.md`：无合规结论前不得接通）；App 自更新的 `OWNER`/`REPO` 改为 TideDL 自己的仓库（重命名清单 §5）；设置页接 `checkUpdate` 显示版本与通道 | 低（yt-dlp 分支）。gallery-dl 分支是**冻结项**不是待办，误接通即违反 M0 决策 |
| I-11 | Cookie 存储 | `DownloadUtil.getCookieListFromDatabase()`（直读 WebView SQLite `app_webview/Default/Cookies`）→ `toCookiesFileContent()`（Netscape 格式）→ `FileUtil.getCookiesFile()`（`cacheDir/cookies.txt`，`App.onCreate` 时写入）；`enableCookies()` 给请求加 `--cookies <path>`；`CookieProfile`（Room，content 明文）；`CookiesViewModel` / `WebViewPage`（内嵌 WebView 登录取 Cookie） | `YtDlpEngine.buildCommandArgs` / `GalleryDlEngine.buildCommandArgs` 的 `--cookies` 参数目前是**占位路径**（TODO：接加密 Cookie 存储）；`DownloadTask.cookieProfileId` 字段已预留 | 新增“按站点隔离的加密 Cookie 存储”（M0 报告已列为待做）：替换 `cacheDir/cookies.txt` 明文文件与 `CookieProfile.content` 明文入库；`--cookies` 改为传加密存储解密后的临时文件路径，用后清理；`WebViewPage` 取 Cookie 的流程保留，只改落盘方式 | **高，见 §6 R5**。Cookie 是登录态，`cookies.txt` 明文躺在 cacheDir、`CookieProfile.content` 明文进 Room，换包/备份时存在泄露面；且 `getCookieListFromDatabase()` 直读 WebView 私有 SQLite，WebView 版本升级可能改表结构 |
| I-12 | 下载历史入库 | `DownloadUtil.onFinishDownloading()` → `FileUtil.scanFileToMediaLibraryPostDownload` → `DatabaseUtil.insertInfo(videoInfo.toDownloadedVideoInfo(videoPath))`（`insertInfoDistinctByPath` 按 path 去重）；`VideoListPage` / `VideoListViewModel` 读 `getDownloadHistoryFlow()` | `DownloadTask`（`finalPath`、`status=COMPLETED`）、`TaskStore.upsert` | 完成时双写或单写要定：`DownloadTask` 完成后既要进 `TaskStore`（任务视角），历史页仍读 `DownloadedVideoInfo`（媒体库视角）；建议下载完成时同时 `insertInfo`（保持历史页不动）+ `TaskStore.upsert(COMPLETED)`，`privateMode` 时两者都跳过（与现状一致） | 低。注意 `insertInfoDistinctByPath` 的去重键是 path，与 `NamingTemplate.resolveUniquePath` 的同名加 `(2)` 规则要对齐，否则同名文件入库去重失效 |
| I-13 | 自定义命令 | legacy `Downloader` 对象（`CustomCommandTask` 状态机、`executeCommandWithUrl`、`downloaderState`）+ `DownloadUtil.executeCustomCommandTask/executeCommandInBackground` + `CommandTemplate`（Room）+ `Task.TypeInfo.CustomCommand` + `TaskListPage/TaskLogPage` | tidedl-core **没有**自定义命令模块（`Engine` 接口只覆盖 probe/download/cancel；`TaskFactory` 的 CustomCommand 分支在 Seal 侧） | **保持现状，不动**：自定义命令是 Seal 的特色功能，tidedl-core 不覆盖；`Task.TypeInfo.CustomCommand` 的入队路径（`DownloadDialogViewModel.runCommand`）继续走 `DownloaderV2`，直到 I-06 的替换方案覆盖它；如走替换路线，需先给 `Engine` 加 `executeCustomCommand` 扩展或保留 `Downloader` 专管命令任务 | 中。legacy `Downloader` 与 `DownloaderV2` 并存已是现状，再叠加 `QueueScheduler` 会变成**三套任务模型**；必须在 I-06 决策时一并定下命令任务的归属 |
| I-14 | 设置与偏好 | `PreferenceUtil`（MMKV，约 70 键）+ `DownloadPreferences.createFromPreferences()`（约 50 字段快照）；设置页约 30 个文件 | `Engine.DownloadOptions`（`Engine.kt:115`）、`YtDlpEngine.buildCommandArgs(task, options)`（已实现 `-f/-x/--write-subs/-I/-o/--cookies` 映射） | 建立一次性映射：`DownloadPreferences` → `DownloadOptions`（画质/音频提取/字幕/播放列表范围/输出模板/Cookie 档案 id）；`buildCommandArgs` 生成的参数要与 `DownloadUtil.downloadVideo` 现有参数逐项比对（`-S` 排序器、`--concurrent-fragments`、aria2c、`--download-archive` 等是 `buildCommandArgs` 未覆盖的，见 §7） | 中。`DownloadPreferences` 有约 50 字段，`DownloadOptions` 只覆盖核心子集；全量映射会膨胀接口，建议先映射 P0 字段，其余仍走 `DownloadUtil` |
| I-15 | 播放列表 | `DownloadUtil.getPlaylistOrVideoInfo()`（`--flat-playlist`）、`PlaylistSelectionPage/Dialog`、`Task.TypeInfo.Playlist(index)`、`DownloadUtil.downloadVideo(playlistItem=…)` | `Engine.probe` 返回的 `ProbeResult`（含播放列表项）、`MixedPostSplitter` 不覆盖播放列表；`DownloadTask` 有 `groupId/parentTaskId` 可表达“播放列表组” | 播放列表仍走现有 `getPlaylistOrVideoInfo` + `Task.TypeInfo.Playlist`；如需用 tidedl-core 表达，把播放列表每项拆为共享 `groupId` 的 `DownloadTask`（与混合帖子同款分组模型），任务页折叠显示 | 低。播放列表是 yt-dlp 原生能力，不需要新引擎 |
| I-16 | 图片兜底提取器（M1，方案 B） | **Seal 侧无对应物**：Seal 只下视频/音频；`VideoInfo` 只有单个 `thumbnail` 字段，没有图集模型 | `engine/GalleryDlEngine.kt`（M0 方案 B：**冻结**，只保留接口骨架）、`engine/MixedPostSplitter.kt`（混合帖子按媒体分引擎拆子任务，同 `groupId`，单项可单独重试）、`Engine.MediaItem` / `ProbeResult`（可表达图片项） | **新增**原生 Kotlin/OkHttp 图片提取器（不在 Seal 里找对应代码）：X 混合/纯图帖用 yt-dlp `thumbnails` + `pbs.twimg.com name=orig` 兜底；直链图片走 `LinkRouter` 的 GALLERY 直链分支；`MixedPostSplitter` 的图片子任务改派给新提取器而非 `GalleryDlEngine`；预览页须明示图站覆盖边界（Instagram 轮播全量不可靠、Pixiv/Danbooru 批量不支持，见 `M0_GALLERYDL.md`） | 中。X/Instagram 改版可导致 thumbnails 兜底失效；对策是该模块可独立开关，降级为“仅视频”模式 |
| I-17 | UI 导航与任务页 | `AppEntry.kt`（NavHost + 22 个 `Route` 常量）、`DownloadPageV2`（首页）、`VideoListPage`（历史）、`TaskListPage`（命令任务） | `queue/QueueScheduler` 的 `QueueListener`（任务页订阅用）、`DownloadTask.groupId`（混合帖子/播放列表折叠分组） | 首页粘贴 → `LinkRouter.route` → 预览页调 `Engine.probe` → 混合帖子走 `MixedPostSplitter` → 确认后 `scheduler.enqueue(All)` → 任务页订阅 `QueueListener`（tidedl-core README 6 步清单第 6 步）；分组任务在任务页折叠为一组 | 低。UI 改动集中在 `DownloadDialogViewModel` 与任务页，路由本身不用加 |
| I-18 | 备份/导入导出 | `database/backup/Backup.kt`、`BackupUtil.kt`、`DatabaseUtil.importBackup`、`ui/page/videolist/ExportImportDialog.kt` | `TaskStore`（任务备份）、`DownloadTask`（可序列化实体） | 备份格式要包含新任务表：如新建 `TideDlDatabase`，`Backup` 结构需扩展；如并入 `AppDatabase`，随现有备份走。`TASK_LIST`（MMKV 任务备份）与 Room 任务表并存期间，以 Room 为准，MMKV 备份在切换后废弃 | 低。切换前先确认旧版备份文件能否导入新版（`importBackup` 的 `BackupType` 集合） |

### 集成顺序建议（按依赖）

```
I-01 模块引入 → I-02 Koin 注册 → I-03 内核初始化（先跑通编译）
  → I-07 任务持久化（Room 表先立起来，I-06/I-09 都依赖它）
  → I-05 probe → I-04 路由 → I-06 下载执行（与 I-13 一并决策，见 R1）
  → I-09 前台服务 → I-08 命名 → I-11 Cookie 加密 → I-12 历史双写
  → I-10 内核更新（yt-dlp 分支）→ I-14 设置映射 → I-15/I-16/I-17/I-18
```

## 3. tidedl-core 文件清单（被集成方）

| 文件 | 内容 | Seal 侧对接点 |
|---|---|---|
| `src/main/kotlin/com/tidedl/core/router/SiteCatalog.kt` | 21 站点域名表 | I-04 |
| `src/main/kotlin/com/tidedl/core/router/LinkRouter.kt` | 三级判定（短链/直链/站点），`route(): RouteResult`，52 用例已 Python 镜像核对 | I-04 |
| `src/main/kotlin/com/tidedl/core/engine/Engine.kt` | `EngineId`、`EngineError`/`ErrorCode`、`MediaItem`、`FormatOption`、`ProbeResult`/`ProbeOutcome`、`DownloadProgress`、`DownloadOptions`、`DownloadHandle`、`EngineVersionInfo`、`Engine` 接口（`supports/version/checkForUpdate/probe/download/cancel`） | I-02/I-05/I-06 |
| `src/main/kotlin/com/tidedl/core/engine/YtDlpEngine.kt` | `buildCommandArgs` 已实现；`probe/download/cancel/version/checkForUpdate` 为 TODO | I-05/I-06/I-10/I-11 |
| `src/main/kotlin/com/tidedl/core/engine/GalleryDlEngine.kt` | 参数映射已实现；执行 TODO；**M0 方案 B：冻结，不得接通** | I-10/I-16（冻结） |
| `src/main/kotlin/com/tidedl/core/engine/MixedPostSplitter.kt` | 混合帖子按媒体分引擎拆子任务，同 `groupId` | I-16 |
| `src/main/kotlin/com/tidedl/core/queue/DownloadTask.kt` | 任务实体（id/链接/引擎/类型/状态/进度/重试/断点 `.part`/路径/组 id/父 id/Cookie 档案 id/时间） | I-07/I-12 |
| `src/main/kotlin/com/tidedl/core/queue/TaskStateMachine.kt` | 六态迁移表，非法迁移返回 `Result.failure` | I-07 |
| `src/main/kotlin/com/tidedl/core/queue/TaskStore.kt` | Room DAO 风格接口 + `InMemoryTaskStore`；文件头有 4 步 Room 集成清单 | I-07 |
| `src/main/kotlin/com/tidedl/core/queue/QueueScheduler.kt` | 调度器接口 + 内存实现，默认并发 2，`recoverAfterRestart` | I-06/I-07/I-09 |
| `src/main/kotlin/com/tidedl/core/naming/NamingTemplate.kt` | 三类默认模板 + 清理/截断/同名/日期归一化 | I-08 |
| `src/main/kotlin/com/tidedl/core/service/DownloadServiceContract.kt` | `DownloadNotificationSink`、`ServiceCommand`、`DownloadServiceHost` | I-09 |
| `src/main/kotlin/com/tidedl/core/service/android/DownloadForegroundService.kt` | Android 前台服务骨架（仅壳工程编译），文件头有集成清单 | I-09 |
| `src/main/kotlin/com/tidedl/core/update/KernelUpdater.kt` | `KernelUpdater` 接口 + `KernelVersion` 比较 + `LocalKernelUpdater` 内存骨架 | I-10 |
| `src/test/kotlin/com/tidedl/core/…`（7 文件） | `TestHarness`/`TestMain` + 5 套件（路由 52 用例、命名、状态机、参数映射、内核更新） | —（未在本机编译，见 M0_REPORT §5） |
| `build.gradle.kts` / `settings.gradle.kts` / `run_tests.sh` / `README.md` | 独立 JVM 库配置；README 含 6 步集成清单（与本文件 §2 一致） | I-01 |

## 4. Seal 侧“没有对应物”的清单（tidedl-core 新增能力，壳里找不到现成代码）

| 缺口 | 说明 |
|---|---|
| 进行中任务持久化表 | Room 只有已完成历史（`DownloadedVideoInfo`）；进行中任务只在内存 `SnapshotStateMap` + MMKV 整表 JSON 备份（`TASK_LIST`） |
| 链接路由层 | 没有独立的 URL 分类器；链接有效性判断散在 `matchUrlFromSharedText` 与 yt-dlp 的 `--dump-json` 报错里 |
| 命名模板引擎 | 只有 yt-dlp `-o` 占位符模板，没有“渲染后预览”的纯 Kotlin 模板 |
| 双引擎抽象 | 只有 youtubedl-android 一条链路；gallery-dl / 图片提取器无任何代码 |
| DataStore | 未使用；全部偏好走 MMKV（`PreferenceUtil`） |
| 图片下载 | 无图集模型、无图片下载路径（`VideoInfo` 仅有单个 `thumbnail` 字段） |

## 5. TideDL 重命名换包清单（只列清单，不执行）

### 5.0 为什么不能用 Seal 名——上游的明文禁令

`upstream-seal/README.md` License 节原文（已核实，逐字引用）：

> Except for the source code licensed under the GPLv3 license,
> all other parties are prohibited from using Seal's name as a downloader app,
> and the same is true for Seal's derivatives.
> Derivatives include but are not limited to forks and unofficial builds.

即：GPL-3.0 只覆盖源代码，**"Seal" 这个名字本身禁止任何其他方用作下载器应用名，衍生品（包括 fork 与非官方构建）同样禁止**。TideDL 作为 Seal 的 fork，必须换名。已定新名：**拾潮 TideDL**（计划书定名，见 MEMORY）。以下清单全部围绕“去掉 Seal、换成 TideDL”展开；**上游只读克隆 `upstream-seal/` 一个字都不改**，重命名只在 TideDL 自己的新仓库/fork 里做。

### 5.1 包名与工程标识

| # | 位置 | 现状 | 改为 | 备注 |
|---|---|---|---|---|
| R-01 | `app/build.gradle.kts` | `applicationId = "com.junkfood.seal"` | 新 applicationId（**待定，需用户确认**；建议 `com.tidedl.app`，备选 `com.tidedl.tidedl`） | 换包名即换应用身份：旧版 Seal 的数据（MMKV、Room、Cookie、下载目录）不会自动迁移，需另定迁移方案；FileProvider authority `${applicationId}.provider` 会随之变 |
| R-02 | `app/build.gradle.kts` | `namespace = "com.junkfood.seal"` | 与 R-01 一致的新包名 | 与 applicationId 保持一致最简单 |
| R-03 | `color/build.gradle.kts` | `namespace = "com.junkfood.seal.color"` | 如 `com.tidedl.color`（随 R-01） | 子模块命名空间 |
| R-04 | `settings.gradle.kts` | `rootProject.name = "Seal"` | `"TideDL"` | 工程名 |
| R-05 | 源码目录 | `app/src/main/java/com/junkfood/seal/`（126 文件）及 `app/src/test|androidTest/java/com/…` | 新包路径（如 `com/tidedl/app/`） | 含 `junkfood` 的文件 151 个、含 `seal` 的 `.kt` 文件 129 个，须用 IDE 重构（改包名 + import）而非纯文本替换，避免误伤字符串内容 |
| R-06 | `buildSrc/src/main/kotlin/Version.kt` | `Version.Alpha(2, 0, 0, 5)`（versionName `2.0.0-alpha.5`、versionCode `200_000_150`） | TideDL 自己的版本号起点（建议 `1.0.0-alpha.1` / versionCode 从 1 起，**待定**） | 不要沿用 Seal 的 2.0.0-alpha.5，否则与上游版本线混淆；`app/build.gradle.kts` 的 `check(versionCode == currentVersionCode)` 会强制一致 |
| R-07 | `app/build.gradle.kts` | 输出文件名 `"Seal-${defaultConfig.versionName}-${name}.apk"` | `"TideDL-${defaultConfig.versionName}-${name}.apk"` | |
| R-08 | `app/build.gradle.kts` flavors | `githubPreview` 的 app_name `Seal Preview`；debug 的 `Seal Debug` | `TideDL Preview` / `TideDL Debug` | |
| R-09 | `app/schemas/` | 目录名 `com.junkfood.seal.database.AppDatabase` | 随包名改名；如新建 `TideDlDatabase` 则另建 schema 目录 | Room schema 导出路径与数据库类名绑定 |

### 5.2 应用名、图标、主题

| # | 位置 | 现状 | 改为 |
|---|---|---|---|
| R-10 | `app/src/main/res/values/strings.xml:2` | `<string name="app_name" translatable="false">Seal</string>` | `拾潮`（或 `TideDL`，**待定**：桌面显示名建议中文“拾潮”，与计划书品牌一致） |
| R-11 | `app/src/main/res/mipmap-{hdpi,mdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher*.png`、`mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`、`res/drawable/ic_launcher_foreground.xml`、`ic_launcher_monochrome.xml` | Seal 海豹标志（绿色自适应图标） | 全套重绘 TideDL 新图标（前景/背景/单色层/各密度 PNG）；`ic_launcher_background.xml`（`res/values/ic_launcher_background.xml`）底色随新品牌走 |
| R-12 | `app/src/main/res/drawable/seal.xml` | Seal 标志矢量图（关于页/启动页等处引用） | 删除或替换为 TideDL 标志 |
| R-13 | `ui/theme/Theme.kt` | `SealTheme(…)` 函数名；`PreviewThemeLight` 的 Deprecated 提示文案含 "Use SealTheme instead" | 改名为 `TideDLTheme`（或保留函数名只改文案——建议改名，干净）；`Theme.Seal` / `Theme.Seal.Dialog`（`res/values/themes.xml`）同步改名，Manifest 与 Activity 引用处同步 |
| R-14 | `ui/theme/ColorScheme.kt:159` | `DEFAULT_SEED_COLOR = 0xa3d48d`（Seal 绿） | TideDL 品牌种子色（**待定**，需定一个新色值；动态取色开时影响较小，关时为默认主题色） |
| R-15 | `fastlane/metadata/android/en-US/images/icon.png`、`phoneScreenshots/` | Seal 图标与截图 | 换 TideDL 图标与新截图 |
| R-16 | `app/src/main/res/values/strings.xml` 其余 4 处 | `service_title`（"Seal is downloading…"）、`custom_command_usage_msg`（"…Seal makes it easier…"）、`sponsor_msg`（"Seal will be always free…"）、`auto_update_disabled_msg`（"…in Seal…"） | 全部把 Seal 换成 TideDL；`sponsor_msg` 涉及赞助文案，见 R-24（赞助页去留待定） |

### 5.3 文案、链接与上游致谢（README / 关于页 / 商店文案）

| # | 位置 | 现状 | 改为 |
|---|---|---|---|
| R-17 | `README.md` 全文 + `translations/README-*.md` | 标题 `# Seal`、Seal 图标、F-Droid/GitHub/Telegram/Matrix 徽章全指向 JunkFood02/Seal、`t.me/seal_app`、`#seal-space:matrix.org` | 重写为 TideDL：新标题/图标/简介；徽章指向 TideDL 自己的仓库（建仓后填）；**保留 Credits 节**，明确写“基于 Seal（JunkFood02/Seal，GPL-3.0）二次开发”，并保留对 yt-dlp、youtubedl-android、Read You、Music You、dvd、Monet 的致谢 |
| R-18 | `README.md` License 节 | 上游禁令原文（§5.0）+ GPL-3.0 徽章 | **保留 GPL-3.0 声明与 LICENSE 全文**（复用 Seal 代码的法律要求）；在禁令下方加 TideDL 自己的声明：TideDL 是独立项目，与 Seal 官方无关，不使用 Seal 名称/图标/渠道 |
| R-19 | `ui/page/settings/about/AboutPage.kt:57-64,226` | `releaseURL`/`repoUrl`/`githubIssueUrl` 指向 `github.com/JunkFood02/Seal…`；`weblate = hosted.weblate.org/engage/seal/`；`telegramChannelUrl = t.me/seal_app`；`matrixSpaceUrl = #seal-space:matrix.org`；`githubSponsor = github.com/sponsors/JunkFood02` | 全部指向 TideDL 自己的地址（仓库/releases/issues、新的 Telegram/Matrix 频道如有、新的赞助地址如有）；**没有对应地址的项先去掉，不要留空链接**；Weblate 的 `seal` 工程不属于 TideDL，翻译流程待定（见 §7） |
| R-20 | `ui/page/settings/about/CreditsPage.kt:41-44` | 致谢链接：youtubedl-android、yt-dlp、ReadYou、dvd | 保留并**新增一行对 Seal（JunkFood02/Seal）的致谢**（这是 GPL-3.0 合规与社区礼仪的基本要求）；其余致谢保留 |
| R-21 | `fastlane/metadata/android/*/title.txt`、`short_description.txt`、`full_description.txt`（20 个语言目录） | en-US title "Seal"、short "Video/Audio downloader designed and themed with Material You"、full 描述含 Seal 功能描述；各语言 changelogs 是 Seal 的版本历史 | 标题改为 TideDL；short/full 重写（en-US 与 zh-CN 先行，其余语言可先用英文占位，待翻译）；**changelogs 全部清空重写**（Seal 的历史 changelog 不能冒充 TideDL 的发布记录） |
| R-22 | `util/UpdateUtil.kt:24-25` | `OWNER = "JunkFood02"`、`REPO = "Seal"`（App 自更新拉取地址） | TideDL 自己的 GitHub owner/repo（建仓后填）；在仓库建好前，`AUTO_UPDATE` 默认关闭或去掉自更新入口，避免指向 Seal 仓库 |
| R-23 | `util/NotificationUtil.kt:37` | `NOTIFICATION_GROUP_ID = "seal.download.notification"` | 如 `tidedl.download.notification`（通知分组 id，用户不可见但换包时顺手改） |
| R-24 | 赞助相关：`util/SponsorUtil.kt`、`util/SponsorData.kt`、`ui/component/SponsorItem.kt`、`ui/page/settings/about/SponsorPage.kt`、`PreferenceUtil.SHOW_SPONSOR_MSG`、`strings.xml sponsor_msg` | 展示 JunkFood02 的赞助者名单与“sponsor me on GitHub”文案 | **去留待定**：要么整组删除（最干净），要么换成 TideDL 自己的赞助信息；**禁止保留** JunkFood02 的赞助者名单与赞助链接（会让用户把钱捐给上游作者，且构成冒认） |
| R-25 | `util/PreferenceUtil.kt:COOKIE_HEADER` | `"# Auto-generated by Seal built-in WebView\n"` | `"# Auto-generated by TideDL built-in WebView\n"`（写进 cookies.txt 文件头的注释；旧文件在用户设备上残留时无影响） |
| R-26 | `CONTRIBUTING.md`、`CODE_OF_CONDUCT.md` | Fork/编译指引指向 Seal 上游 | 改为 TideDL 仓库地址与行为准则（可先沿用内容，只改链接与项目名） |
| R-27 | `CrashReportActivity` / `App.getVersionReport()` | 崩溃报告 action 为 `"$packageName.error_report"`（随包名自动变）；报告内含 `Yt-dlp version` 与 App 版本 | 随包名自动变，无需手动改；但崩溃上报如有外发通道（现状为本地 Activity 展示，未找到外发），须确认不发往 Seal 方 |
| R-28 | `app/src/main/res/values-*/strings.xml`（约 70 个语言目录） | 各语言翻译由 Weblate `seal` 工程产出，含 `app_name` 以外的 Seal 字样以各语言形式出现 | `app_name` 设了 `translatable="false"`，只改主 strings 即可；其余翻译在新 Weblate 工程（或改用本地维护）建立前，先以英文 fallback，**不要把 Seal 的翻译记忆直接当成 TideDL 的** |

### 5.4 不能改 / 必须保留的东西

| # | 内容 | 原因 |
|---|---|---|
| K-01 | `LICENSE`（GPL-3.0 全文）原样保留 | 复用 Seal 代码必须以 GPL-3.0 分发；删改许可证即违法 |
| K-02 | 源码文件头的上游版权信息（如有）与 `README.md` / `CreditsPage` 的致谢 | GPL-3.0 要求保留版权声明；社区规范要求注明来源 |
| K-03 | yt-dlp / youtubedl-android 的署名与链接 | 同上；且 TideDL 的下载能力完全依赖它们 |
| K-04 | `upstream-seal/` 只读克隆本身 | 它是盘点基线，不是 TideDL 仓库；重命名在新仓库做，永远不要改它 |
| K-05 | `youtubedl-android` 的 JunkFood02 fork 坐标（`io.github.junkfood02.youtubedl-android:…:0.17.3`） | 那是**依赖库**的 Maven 坐标，不是应用名；换应用名不换依赖坐标（除非将来自己 fork 该库，见 M0_GALLERYDL.md） |

## 6. 风险（按严重程度）

### R1（最大）：两套任务模型并存，状态会分裂 —— I-06 / I-07 / I-13

现状有**三套**任务状态机在跑：(a) `DownloaderV2` + `Task`（8 态，内存 `SnapshotStateMap` + MMKV 整表 JSON 备份）；(b) legacy `Downloader` 的 `CustomCommandTask`（自定义命令专用）；(c) tidedl-core 的 `DownloadTask` + `TaskStateMachine`（6 态）+ `TaskStore`（Room）+ `QueueScheduler`。三者的 id 生成规则、状态名、持久化位置全都不同（`Task.id = url_type_prefsHash` vs `DownloadTask.id`；`DownloadState` 8 态 vs `TaskStatus` 6 态；MMKV JSON vs Room）。

如果接壳时让 `QueueScheduler` 与 `DownloaderV2Impl.doYourWork` 同时驱动下载，同一条下载会出现两个进度源、两次入库、取消只停一半。**必须二选一**：(A) 渐进式——`YtDlpEngine` 只作参数生成器，执行仍走 `DownloadUtil.downloadVideo`，`TaskStore` 先只作“影子记录”，等 Room 跑稳后再切调度；(B) 替换式——`QueueScheduler` 全面接管，`DownloaderV2` 降级为适配层（把 `Task` 映射为 `DownloadTask`），legacy `Downloader` 只保留自定义命令。建议选 (A) 起步、(B) 收尾，并在 I-06 决策时同步定下自定义命令的归属（I-13），不要留第三套。

### R2（次大）：Cookie 明文 + 直读 WebView 私有数据库 —— I-11

`cookies.txt` 明文写在 `cacheDir`，`CookieProfile.content` 明文进 Room，`getCookieListFromDatabase()` 直读 `app_webview/Default/Cookies` 这个 WebView 私有 SQLite 文件。换包后旧 Cookie 不会自动迁移是小事；大的是：任何能读应用私有目录的备份/调试手段都能拿到登录态，且 WebView 升级改表结构会让取 Cookie 直接崩。M1 必须在接入 `--cookies` 之前先落地“按站点隔离的加密 Cookie 存储”（tidedl-core 的 `DownloadTask.cookieProfileId` 已预留字段），并把解密后的临时文件用后即删。

### R3：前台服务模型不同 —— I-09

Seal 的 `DownloadService` 是 bind 式空壳（类注释自承 "does nothing"），靠 `App.startService/stopService` 按运行中任务数开关；tidedl-core 的 `DownloadForegroundService` 是 startForeground 式常驻服务 + 拉取循环。直接替换会改变“无任务时服务即停”的行为，弄不好就是常驻耗电或下载中途被杀。切换时 `App` 的开关条件必须重写，且要在真机上验证杀进程/划掉后台/省电模式下的表现。

### R4：Room 迁移 —— I-07

`AppDatabase` 已到 version 5 且有 1→5 的 autoMigrations 链。把 `DownloadTask` 并进去要升 version 6 + 新 AutoMigration，migration 写错会在用户升级时直接崩库（且 Room 的 autoMigration 对新增实体以外的改动很挑）。推荐新建独立 `TideDlDatabase`（version 从 1 起），与历史库物理隔离，旧库只读。

### R5：命名模板语义错位 —— I-08

Seal 的 `-o` 是 yt-dlp 运行时占位符（`%(title).200B` 按**字节**截断），tidedl-core 的 `NamingTemplate` 是下载前纯 Kotlin 渲染（按**字符**截断 100）。两者不可直接互换；若把渲染结果硬拼进 `-o`，`%(ext)s` 丢失会导致扩展名错误，`%(title)` 里的 `/` 还会穿透成目录。接法只能是 §2 I-08 的 (a)/(b) 二选一，且图集模板只在图片提取器里落地。

### R6：构建仍未验证 —— 见 §7

本机无 JDK/Android SDK，`assembleDebug` 从未跑过。AGP 8.7.2 + Kotlin 2.0.20 + toolchain 21 的组合、ABI splits、Room KSP、ktfmt 插件，都是首次构建时容易失败的点。M1 第一件事仍是先在有工具链的机器上跑通构建，再谈接壳。

## 7. 未决问题

| # | 问题 | 现状 / 建议 |
|---|---|---|
| Q-01 | 新 applicationId 定什么 | 待用户确认。建议 `com.tidedl.app`（备选 `com.tidedl.tidedl`）。定下后 R-01…R-09、R-23 才能动手 |
| Q-02 | 桌面显示名用“拾潮”还是“TideDL” | 待用户确认。建议中文“拾潮”（与计划书品牌一致），副标题/关于页用 TideDL |
| Q-03 | 品牌种子色（`DEFAULT_SEED_COLOR`）与新图标 | 待定，需设计。现值为 Seal 绿 `0xa3d48d`，必须换 |
| Q-04 | 任务模型走渐进式 (A) 还是替换式 (B) | 见 R1。建议 M1 先 (A) 再 (B)，M1 立项会定 |
| Q-05 | Room：并入 `AppDatabase`（v6）还是新建 `TideDlDatabase` | 建议新建独立库（R4）。M1 立项会定 |
| Q-06 | 赞助页/赞助者名单去留 | 见 R-24。建议整组删除，除非 TideDL 自己开赞助 |
| Q-07 | 翻译流程 | Weblate `seal` 工程不能用；TideDL 的翻译是新建 Weblate 工程还是本地维护，待定。M1 先以英文 + 中文（zh-CN）起步 |
| Q-08 | 旧版 Seal 用户数据迁移 | 换包名后 MMKV/Room/Cookie/下载目录都不自动迁移。是否做“检测到旧 Seal 即提示导入”，待定（涉及读另一个应用的私有目录，Android 上通常不可行，大概率只能让用户手动重设） |
| Q-09 | F-Droid flavor 是否保留 | `fdroid` flavor 存在，但 TideDL 是否上 F-Droid 待定；保留 flavor 无成本，可先保留 |
| Q-10 | `ui/page/download/DownloadPage.kt`（旧版首页）是否还在被引用 | 本次盘点未逐一核实引用关系；接壳前 grep 确认是死代码还是备用入口，死代码则删 |
| Q-11 | `DownloadPreferences` 约 50 字段 → `DownloadOptions` 的映射范围 | 见 I-14。建议先映射 P0 字段（画质/音频/字幕/播放列表/输出模板/Cookie），其余仍走 `DownloadUtil` |
| Q-12 | `M0_BUILD.md` 缺失 | 构建验证未做。M1 前置阻塞项：在有 JDK 17 + Android SDK 的机器上跑 `./gradlew assembleDebug` 并记录 APK 体积 |
| Q-13 | `YtDlpEngine.buildCommandArgs` 未覆盖的参数 | `-S` 排序器、`--concurrent-fragments`、aria2c、`--download-archive`、`--sponsorblock-remove` 等在 `buildCommandArgs` 里没有对应项；接壳时要么补映射，要么继续走 `DownloadUtil.downloadVideo` 组装 |

## 8. 盘点方法与核实记录

- 只读本地文件，未修改 `upstream-seal/`（git 状态未动，commit 仍为 `5a4f5fb9`）；未联网、未下载、未发布。
- 逐文件读过：`settings.gradle.kts`、`build.gradle.kts`（根/app/`color`）、`gradle/libs.versions.toml`、`gradle.properties`、`buildSrc/.../Version.kt`、`AndroidManifest.xml`、`App.kt`、`MainActivity.kt`、`QuickDownloadActivity.kt`、`DownloadService.kt`、`download/DownloaderV2.kt`、`download/Task.kt`、`download/TaskFactory.kt`、`util/DownloadUtil.kt`（全文）、`util/UpdateUtil.kt`（全文）、`util/PreferenceUtil.kt`（全文）、`util/NotificationUtil.kt`（函数清单）、`util/FileUtil.kt`（函数清单）、`util/VideoInfo.kt`（字段清单）、`database/AppDatabase.kt`、`database/VideoInfoDao.kt`、`database/objects/*.kt`、`util/DatabaseUtil.kt`（函数清单）、`ui/page/AppEntry.kt`（全文）、`ui/common/Route.kt`（全文）、`ui/page/downloadv2/configure/DownloadDialogViewModel.kt`（fetch/入队段）、`Downloader.kt`（结构清单）、`ui/theme/Theme.kt`、`ColorScheme.kt`（关键行）、`README.md`（License 节逐字）、`fastlane/metadata/android/en-US/*`、`res/values/strings.xml`（Seal 相关 5 处）。
- 数量类结论均来自实测 grep/行数统计：126 个 `.kt`（`find app/src/main/java -name "*.kt" | wc -l`）、151 个含 `junkfood` 的文件、129 个含 `seal` 的 `.kt` 文件、20 个 fastlane 语言目录、约 70 个 `values-*` 目录。
- 凡写“未找到/待核实”的地方：`DownloadPage.kt` 旧版首页引用关系（Q-10）；`Downloader.kt` 的 `downloaderState` 除 `YtdlpUpdater` 外是否还有其他订阅者（未全量追踪）；`AppDatabase` 的 `schemas/` 下具体 migration JSON 未逐个打开（只确认目录存在）。
- tidedl-core 侧的接口签名以 `tidedl-core/src/main/kotlin/com/tidedl/core/` 实际文件为准（`Engine.kt`、`TaskStore.kt`、`DownloadServiceContract.kt`、`KernelUpdater.kt` 的函数清单已在 §3 登记）；`GalleryDlEngine` 按 `M0_GALLERYDL.md` 方案 B 冻结。
