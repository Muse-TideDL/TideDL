package com.tidedl.core.service.android

// ============================================================================
// 注意：本文件不在 tidedl-core 的 JVM 编译范围内（见 build.gradle.kts 的
// sourceSets exclude）。它引用 android.app.*，只能由 Seal 壳的 Android
// app 模块编译。
//
// 设计参考：上游 Seal 的 DownloadService（仅作思路参考，未复制源码）。
// Seal 的 DownloadService 本身只做 startForeground 占位，真正下载在
// Downloader/DownloaderV2 里；TideDL 的服务要反过来：服务持有调度器，
// 驱动引擎执行，并在通知栏显示进度。
// ============================================================================

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.tidedl.core.queue.InMemoryQueueScheduler
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.queue.TaskStore
import com.tidedl.core.service.DownloadNotificationSink
import com.tidedl.core.service.DownloadServiceHost
import com.tidedl.core.service.ServiceCommand

/**
 * 下载前台服务骨架。
 *
 * TODO(集成点清单——接入 Seal 壳时按顺序做)：
 * 1. 依赖与注册：app 模块引入 tidedl-core；AndroidManifest 加
 *    `<service android:name=".service.DownloadForegroundService"
 *             android:foregroundServiceType="dataSync" />`，
 *    Android 14+ 处理 FOREGROUND_SERVICE_DATA_SYNC 权限。
 *    Application.onCreate 里建单例：TaskStore(Room) + 调度器 +
 *    YtDlpEngine/GalleryDlEngine + KernelUpdater，不要每个 Activity 各建一套。
 * 2. 注入：下面的 store / scheduler / notificationSink 目前是 lateinit，
 *    由壳工程注入（Hilt / 手动单例），不要在服务里 new Room 数据库。
 * 3. onStartCommand 收到 START 后立即 startForeground（5 秒内必须完成，
 *    否则系统 ANR/杀服务），再启动“拉取循环”（协程/线程池）：
 *    while 有 QUEUED 任务且 active < maxConcurrent：
 *    scheduler.takeNext() → engine.download(task, outputDir, options, listener)
 *    → scheduler.onTaskFinished(...)。执行线程数 = maxConcurrent，不要超。
 * 4. 通知动作按钮（暂停/取消）用 PendingIntent 发回服务，转调 onCommand；
 *    实现参考 Seal 的 NotificationActionReceiver 思路，但用 ServiceCommand
 *    重新实现，不要照搬其代码。
 * 5. 进程被杀时不做清理：任务状态已在 Room 里，重启后由
 *    recoverAfterRestart 恢复。前台服务降低被杀概率，Room 保证被杀后可恢复。
 * 6. 定时订阅检查（P1）走 WorkManager，不归本服务管。
 */
class DownloadForegroundService : Service(), DownloadServiceHost {

    // TODO(集成点): 由壳工程注入。
    private lateinit var store: TaskStore
    private lateinit var scheduler: InMemoryQueueScheduler
    private lateinit var notificationSink: DownloadNotificationSink

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // 恢复未完成任务：DOWNLOADING → QUEUED，PAUSED/FAILED 保持原样。
        // TODO(集成点): scheduler.recoverAfterRestart(store.getRecoverable())
        // 注意：注入完成前不要调用，onCreate 时依赖可能尚未就绪——
        // 若用手动单例，在 Application.onCreate 建好后再启动服务。
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildPlaceholderNotification())
        // TODO(集成点): 解析 intent 里的 ServiceCommand 并 onCommand(it)；
        // TODO(集成点): 启动拉取循环（协程作用域跟随服务生命周期，onDestroy 时取消）。
        return START_STICKY
    }

    override fun onCommand(command: ServiceCommand) {
        when (command) {
            is ServiceCommand.Pause -> scheduler.pause(command.taskId)
            is ServiceCommand.Resume -> scheduler.resume(command.taskId)
            is ServiceCommand.Cancel -> scheduler.cancel(command.taskId)
            ServiceCommand.CancelAll -> {
                store.getAll()
                    .filter { it.status.isActive }
                    .forEach { scheduler.cancel(it.id) }
            }
            ServiceCommand.StopService -> stopSelf()
        }
        // TODO(集成点): 命令执行后刷新通知；无在途任务时
        // notificationSink.hide() + stopSelf()。
    }

    override fun onDestroy() {
        // TODO(集成点): 取消拉取循环；在途任务由引擎 cancel() 中断。
        // 状态已由 Room 持久化，下次启动 recoverAfterRestart 恢复。
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = DownloadServiceBinder()

    private fun createNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "下载",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "TideDL 下载进度"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildPlaceholderNotification(): Notification {
        // 占位通知：拉取循环启动后由 notificationSink.showForeground 替换为真实进度。
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TideDL 正在准备下载")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
    }

    inner class DownloadServiceBinder : Binder() {
        fun getService(): DownloadForegroundService = this@DownloadForegroundService
    }

    companion object {
        const val CHANNEL_ID = "tidedl_download"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_COMMAND = "extra_service_command"
        const val EXTRA_TASK_ID = "extra_task_id"
    }
}
