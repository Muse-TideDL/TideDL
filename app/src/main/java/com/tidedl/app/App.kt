package com.tidedl.app

import android.annotation.SuppressLint
import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.content.getSystemService
import androidx.room.Room
import com.google.android.material.color.DynamicColors
import com.tidedl.app.download.DownloaderV2
import com.tidedl.app.download.DownloaderV2Impl
import com.tidedl.app.tidedl.AndroidKeyStoreCryptoProvider
import com.tidedl.app.tidedl.ImageTaskRunner
import com.tidedl.app.tidedl.OkHttpImageHttpClient
import com.tidedl.app.tidedl.SharedPrefsCookieStore
import com.tidedl.app.tidedl.SharedPrefsRestoreModeStore
import com.tidedl.app.tidedl.NativeInitGate
import com.tidedl.app.tidedl.SiteGalleryFetcher
import com.tidedl.app.tidedl.TideDlBridge
import com.tidedl.app.tidedl.TideDlCookieFiles
import com.tidedl.app.tidedl.TideDlImageExecutor
import com.tidedl.app.tidedl.SubscriptionManager
import com.tidedl.app.tidedl.TideDlSchedulerAdapter
import com.tidedl.app.tidedl.TideDlStage1
import com.tidedl.app.tidedl.TideDlStage1Startup
import com.tidedl.app.tidedl.db.RoomTaskIdMap
import com.tidedl.app.tidedl.db.RoomTaskStore
import com.tidedl.app.tidedl.db.TideDlDatabase
import com.tidedl.core.queue.BackupRestoreGate
import com.tidedl.core.queue.InMemoryQueueScheduler
import com.tidedl.core.queue.QueueScheduler
import com.tidedl.core.queue.RestoreModeStore
import com.tidedl.core.queue.TaskIdMap
import com.tidedl.core.queue.TaskStore
import com.tidedl.app.ui.page.download.HomePageViewModel
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel
import com.tidedl.app.ui.page.settings.directory.Directory
import com.tidedl.app.ui.page.settings.network.CookiesViewModel
import com.tidedl.app.ui.page.videolist.VideoListViewModel
import com.tidedl.app.util.AUDIO_DIRECTORY
import com.tidedl.app.util.COMMAND_DIRECTORY
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.FileUtil
import com.tidedl.app.util.FileUtil.createEmptyFile
import com.tidedl.app.util.FileUtil.getCookiesFile
import com.tidedl.app.util.FileUtil.getExternalDownloadDirectory
import com.tidedl.app.util.FileUtil.getExternalPrivateDownloadDirectory
import com.tidedl.app.util.NotificationUtil
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.util.PreferenceUtil.getString
import com.tidedl.app.util.PreferenceUtil.updateString
import com.tidedl.app.util.SDCARD_URI
import com.tidedl.app.util.UpdateUtil
import com.tidedl.app.util.VIDEO_DIRECTORY
import com.tidedl.app.util.YT_DLP_VERSION
import com.tencent.mmkv.MMKV
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.engine.YtDlpEngine
import com.tidedl.core.image.ImageHttpClient
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        MMKV.initialize(this)

        // alpha.14 明文红线：清扫上次进程残留的临时 Cookie 文件。
        // 必须在任何任务租借之前——故同步放在 onCreate 最前面
        // （adapter 启动前、UI 可交互前），此时本进程无在用租借，
        // 删到的必然是上次被杀/崩溃的残留。文件数极少，同步可接受。
        TideDlCookieFiles.sweepStaleCookieFiles(cacheDir)

        startKoin {
            androidLogger()
            androidContext(this@App)
            modules(
                module {
                    single<DownloaderV2> {
                        val gate = get<BackupRestoreGate>()
                        DownloaderV2Impl(androidContext()) { gate.shouldRestoreFromBackup() }
                    }
                    // TideDL stage-0：Cookie vault（Keystore 加密 + SharedPreferences
                    // 存密文）、参数生成器、桥接层。
                    single<CookieVault> {
                        CookieVault(
                            store = SharedPrefsCookieStore(androidContext()),
                            crypto = AndroidKeyStoreCryptoProvider(),
                        )
                    }
                    single { YtDlpEngine() }
                    single { TideDlCookieFiles(androidContext(), get()) }
                    // alpha.15 原生图集（Pixiv 单作品/Danbooru 单帖）ajax 抓取。
                    single { SiteGalleryFetcher(get()) }
                    single { TideDlBridge(androidContext(), get(), get(), get()) }
                    // TideDL 图片下载器（M1）：OkHttp 传输 + 原生图片引擎 +
                    // 执行器（Cookie 头按域名匹配、入库历史 + 媒体库扫描）。
                    // 按接口类型注册：引擎要 ImageHttpClient、适配器要 ImageTaskRunner。
                    single<ImageHttpClient> { OkHttpImageHttpClient() }
                    // alpha.14：执行器每 run 自建引擎（Cookie 按 host 过滤
                    // 的传输层是按任务定制的），故注入 httpClient 而非共享引擎。
                    single<ImageTaskRunner> {
                        TideDlImageExecutor(
                            context = androidContext(),
                            httpClient = get(),
                            cookieVault = get(),
                            bridge = get(),
                        )
                    }
                    // TideDL stage-1：Room 落地（M1_INTEGRATION.md §3 准入条件 1、3、4）。
                    // 独立 TideDlDatabase v1，不并入上游 AppDatabase v5；状态变更只写
                    // Room，V2 的 taskStateMap 降级为执行期镜像（TideDlSchedulerAdapter）。
                    single {
                        Room.databaseBuilder(
                            androidContext(),
                            TideDlDatabase::class.java,
                            "tidedl_database",
                        ).addMigrations(
                            com.tidedl.app.tidedl.db.TIDEDL_MIGRATION_1_2,
                            com.tidedl.app.tidedl.db.TIDEDL_MIGRATION_2_3,
                            com.tidedl.app.tidedl.db.TIDEDL_MIGRATION_3_4,
                            com.tidedl.app.tidedl.db.TIDEDL_MIGRATION_4_5,
                        ).build()
                    }
                    single { get<TideDlDatabase>().taskDao() }
                    single { get<TideDlDatabase>().legacyIdDao() }
                    single { get<TideDlDatabase>().subscriptionDao() }
                    single<TaskStore> { RoomTaskStore(get()) }
                    single<TaskIdMap> { RoomTaskIdMap(get()) }
                    single<RestoreModeStore> {
                        SharedPrefsRestoreModeStore(androidContext())
                    }
                    single { BackupRestoreGate.load(get()) }
                    single<QueueScheduler> { InMemoryQueueScheduler(store = get()) }
                    single {
                        TideDlSchedulerAdapter(
                            context = androidContext(),
                            scheduler = get(),
                            taskStore = get(),
                            idMap = get(),
                            taskDao = get(),
                            downloader = get(),
                            gate = get(),
                            imageRunner = get(),
                        )
                    }
                    // 第十一轮订阅源监控：管理器 + WorkManager 周期检查。
                    single {
                        SubscriptionManager(
                            context = androidContext(),
                            dao = get(),
                            adapter = get(),
                            bridge = get(),
                        )
                    }
                    viewModel { DownloadDialogViewModel(downloader = get(), tideDlBridge = get(), schedulerAdapter = get()) }
                    viewModel { HomePageViewModel() }
                    viewModel { CookiesViewModel(cookieVault = get(), tideDlBridge = get()) }
                    viewModel { VideoListViewModel() }
                }
            )
        }
        // DownloadUtil 是 object（Koin 外），把 vault 租借器交过去；未设置时
        // leaseCookieFile 返回 null（无 Cookie 模式），不回落明文。
        DownloadUtil.tideDlCookieFiles = GlobalContext.get().get()

        // TideDL stage-1 启动：一次性 MMKV 迁移 + 接管 + 断点恢复。
        // 必须在 Koin 之后、IO 线程上跑；DownloaderV2 的 init 在等
        // TideDlBootstrap 就绪信号，启动失败也 markReady（兜底 LEGACY_RESTORE）。
        // 2026-12-10 修复：markReady 的保证提到整个启动协程的 finally——
        // 之前只在 TideDlStage1Startup.run() 的 finally 里，若 koin.get()
        // 或 adapter.start() 先抛异常，run() 根本没跑到，信号永远发不出，
        // DownloaderV2 的 init 会无限等（现 awaitReady 另有 15s 超时兜底）。
        TideDlStage1.ioScope.launch {
            try {
                val koin = GlobalContext.get()
                val adapter = koin.get<TideDlSchedulerAdapter>()
                adapter.start()
                // 第十一轮：订阅列表刷新 + 周期检查补排（失败不拖垮启动）。
                runCatching { koin.get<SubscriptionManager>().start() }
                    .onFailure {
                        android.util.Log.w(
                            TideDlStage1.TAG, "订阅管理器启动失败（不影响下载）", it,
                        )
                    }
                TideDlStage1Startup.run(
                    context = this@App,
                    store = koin.get(),
                    idMap = koin.get(),
                    gate = koin.get(),
                    adapter = adapter,
                )
            } catch (t: Throwable) {
                android.util.Log.e(
                    TideDlStage1.TAG,
                    "阶段 1 启动协程异常（兜底 markReady，下载不被卡死）",
                    t,
                )
                com.tidedl.app.tidedl.TideDlBootstrap.migrationError = t
            } finally {
                com.tidedl.app.tidedl.TideDlBootstrap.markReady()
            }
        }

        context = applicationContext
        packageInfo =
            packageManager.run {
                if (Build.VERSION.SDK_INT >= 33)
                    getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                else getPackageInfo(packageName, 0)
            }
        applicationScope = CoroutineScope(SupervisorJob())
        DynamicColors.applyToActivitiesIfAvailable(this)

        clipboard = getSystemService()!!
        connectivityManager = getSystemService()!!

        applicationScope.launch((Dispatchers.IO)) {
            try {
                YoutubeDL.init(this@App)
                // 第四轮修复：init 后若库能报出实际版本且本地未记录，补记一次，
                // 避免错误报告/设置页版本为空。库报不出时不猜（不写内置版本号，
                // 免得掩盖旧二进制残留、又挡住低于下限的自动更新）。
                if (YT_DLP_VERSION.getString().isBlank()) {
                    runCatching { YoutubeDL.getInstance().version(this@App) }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { YT_DLP_VERSION.updateString(it) }
                }
                FFmpeg.init(this@App)
                // alpha.14 init 门控：YoutubeDL/FFmpeg 顺序 init 完成
                // 即发信号，probe/下载 execute 前的等待在此放行。
                // aria2c 不再启动时 init，改首次启用懒 init
                // （NativeInitGate.ensureAria2c）。
                NativeInitGate.markReady(success = true)
                // Stage-0 Cookie 清理（R2）：删除旧链路的明文常驻 cookies.txt；
                // 不再从 WebView 私有 SQLite 读 Cookie（禁令）。登录态只走
                // CookieVault（Keystore 加密），首次启动后需重新导入。
                runCatching { getCookiesFile().takeIf { it.exists() }?.delete() }
                UpdateUtil.deleteOutdatedApk()
            } catch (th: Throwable) {
                // init 失败也发信号：等待方放行，execute 报真实错误，
                // 不被门控无限卡住。
                NativeInitGate.markReady(success = false)
                withContext(Dispatchers.Main) { startCrashReportActivity(th) }
            }
        }

        videoDownloadDir = VIDEO_DIRECTORY.getString(getExternalDownloadDirectory().absolutePath)

        audioDownloadDir = AUDIO_DIRECTORY.getString(File(videoDownloadDir, "Audio").absolutePath)
        if (!PreferenceUtil.containsKey(COMMAND_DIRECTORY)) {
            COMMAND_DIRECTORY.updateString(videoDownloadDir)
        }
        if (Build.VERSION.SDK_INT >= 26) NotificationUtil.createNotificationChannel()

        Thread.setDefaultUncaughtExceptionHandler { _, e -> startCrashReportActivity(e) }
    }

    private fun startCrashReportActivity(th: Throwable) {
        th.printStackTrace()
        startActivity(
            Intent(this, CrashReportActivity::class.java)
                .setAction("$packageName.error_report")
                .apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    putExtra("error_report", getVersionReport() + "\n" + th.stackTraceToString())
                }
        )
    }

    companion object {
        lateinit var clipboard: ClipboardManager
        lateinit var videoDownloadDir: String
        lateinit var audioDownloadDir: String
        lateinit var applicationScope: CoroutineScope
        lateinit var connectivityManager: ConnectivityManager
        lateinit var packageInfo: PackageInfo

        var isServiceRunning = false

        private val connection =
            object : ServiceConnection {
                override fun onServiceConnected(className: ComponentName, service: IBinder) {
                    val binder = service as DownloadService.DownloadServiceBinder
                    isServiceRunning = true
                }

                override fun onServiceDisconnected(arg0: ComponentName) {}
            }

        fun startService() {
            if (isServiceRunning) return
            Intent(context.applicationContext, DownloadService::class.java).also { intent ->
                context.applicationContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }
        }

        fun stopService() {
            if (!isServiceRunning) return
            try {
                isServiceRunning = false
                context.applicationContext.run { unbindService(connection) }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val privateDownloadDir: String
            get() =
                getExternalPrivateDownloadDirectory().run {
                    createEmptyFile(".nomedia")
                    absolutePath
                }

        fun updateDownloadDir(uri: Uri, directoryType: Directory) {
            when (directoryType) {
                Directory.AUDIO -> {
                    val path = FileUtil.getRealPath(uri)
                    audioDownloadDir = path
                    PreferenceUtil.encodeString(AUDIO_DIRECTORY, path)
                }

                Directory.VIDEO -> {
                    val path = FileUtil.getRealPath(uri)
                    videoDownloadDir = path
                    PreferenceUtil.encodeString(VIDEO_DIRECTORY, path)
                }

                Directory.CUSTOM_COMMAND -> {
                    val path = FileUtil.getRealPath(uri)
                }

                Directory.SDCARD -> {
                    context.contentResolver?.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    PreferenceUtil.encodeString(SDCARD_URI, uri.toString())
                }
            }
        }

        fun getVersionReport(): String {
            val versionName = packageInfo.versionName
            val page = packageInfo
            val versionCode =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    packageInfo.longVersionCode
                } else {
                    packageInfo.versionCode.toLong()
                }
            val release =
                if (Build.VERSION.SDK_INT >= 30) {
                    Build.VERSION.RELEASE_OR_CODENAME
                } else {
                    Build.VERSION.RELEASE
                }
            return StringBuilder()
                .append("App version: $versionName ($versionCode)\n")
                .append("Device information: Android $release (API ${Build.VERSION.SDK_INT})\n")
                .append("Supported ABIs: ${Build.SUPPORTED_ABIS.contentToString()}\n")
                .append(
                    "Yt-dlp version: " +
                        YT_DLP_VERSION.getString().ifBlank {
                            runCatching { YoutubeDL.getInstance().version(context) }
                                .getOrNull()
                                ?.takeIf { it.isNotBlank() }
                                ?: "unknown (bundled ${UpdateUtil.BUNDLED_YT_DLP_VERSION})"
                        } +
                        "\n"
                )
                .toString()
        }

        fun isFDroidBuild(): Boolean = BuildConfig.FLAVOR == "fdroid"

        fun isDebugBuild(): Boolean = BuildConfig.DEBUG

        @SuppressLint("StaticFieldLeak") lateinit var context: Context
    }
}
