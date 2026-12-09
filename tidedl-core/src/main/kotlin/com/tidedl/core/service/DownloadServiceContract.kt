package com.tidedl.core.service

import com.tidedl.core.queue.DownloadTask

/**
 * 下载前台服务契约（计划书第 6 章“前台服务 + WorkManager”）。
 *
 * 本文件是纯 Kotlin 的服务契约，不依赖 Android：
 * - [DownloadNotificationSink]：服务向通知栏汇报的抽象，Android 实现
 *   用 NotificationManager，测试实现用内存记录。
 * - [ServiceCommand]：通知栏按钮 / UI 发给服务的命令。
 *
 * Android 真身在 `service/android/DownloadForegroundService.kt`
 * （该文件引用 android.app.*，不参与本 JVM 模块编译，见 build.gradle.kts）。
 * 两处通过本契约对接，改通知文案只改 Android 实现，不动调度逻辑。
 */
interface DownloadNotificationSink {
    /** 前台通知：显示当前任务标题、进度、速度、剩余时间。 */
    fun showForeground(task: DownloadTask, downloadedBytes: Long, totalBytes: Long?, speedBytesPerSec: Long?)
    fun showCompleted(task: DownloadTask)
    fun showFailed(task: DownloadTask, reason: String)
    /** 无在途任务时撤掉前台通知（服务随之 stopSelf）。 */
    fun hide()
}

/** 通知栏动作 / UI 发给服务的命令。 */
sealed interface ServiceCommand {
    data class Pause(val taskId: String) : ServiceCommand
    data class Resume(val taskId: String) : ServiceCommand
    data class Cancel(val taskId: String) : ServiceCommand
    data object CancelAll : ServiceCommand
    data object StopService : ServiceCommand
}

/** 前台服务必须保证的最小行为（供 Android 实现与测试对照）。 */
interface DownloadServiceHost {
    /** 服务启动时调用：恢复未完成任务（QueueScheduler.recoverAfterRestart）。 */
    fun onCreate()
    fun onCommand(command: ServiceCommand)
    /** 服务销毁时调用：停止在途执行、写回任务状态（DOWNLOADING → QUEUED）。 */
    fun onDestroy()
}
