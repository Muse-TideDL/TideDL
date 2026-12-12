package com.tidedl.app.tidedl

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tidedl.core.queue.SchedulePolicy
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.queue.TaskStore
import java.util.concurrent.TimeUnit
import org.koin.core.context.GlobalContext

/**
 * 第十轮定时下载唤醒（借鉴 YTDLnis 定时设计思路，自研实现）。
 *
 * 可靠性口径：
 * - WorkManager 持久化调度：应用被杀、手机重启后到点仍会唤醒
 *   （厂商强杀后台/省电策略可能延迟，属 Android 后台限制，
 *   不申请精确闹钟等敏感权限；延迟时任务仍在列表可见可手动开始）。
 * - 网络约束 CONNECTED：到点无网络不执行，联网后自动跑；
 *   执行异常按 exponential backoff 重试（30s 起、封顶约 1 小时，
 *   与 core SchedulePolicy.retryBackoffMillis 同口径）。
 * - Worker 只负责「到点泵一下」：任务状态事实来源仍是 Room，
 *   调度泵只放行到期任务（core 门控），Worker 不直接执行下载，
 *   并发/暂停语义与手动下载完全一致。
 * - 每个定时任务一个 unique work（REPLACE）：改时间/取消时
 *   重新排/取消，不堆积。
 */
class ScheduledDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        return try {
            val koin = GlobalContext.get()
            val store = koin.get<TaskStore>()
            val task = store.getById(taskId)
            when {
                task == null -> Result.success() // 任务已删，唤醒无事可做
                task.status != TaskStatus.QUEUED -> Result.success() // 已暂停/取消/完成，不复活
                !SchedulePolicy.isDue(task.scheduledAtMillis, System.currentTimeMillis()) -> {
                    // 改过时间但旧唤醒先到：按新时间重排。
                    schedule(applicationContext, taskId, task.scheduledAtMillis)
                    Result.success()
                }
                else -> {
                    Log.i(TAG, "定时任务到期，泵放行：$taskId")
                    koin.get<TideDlSchedulerAdapter>().pump()
                    Result.success()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "定时唤醒失败，退避重试：$taskId", e)
            if (runAttemptCount >= MAX_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    companion object {
        private const val TAG = "ScheduledDownloadWorker"
        const val KEY_TASK_ID = "task_id"
        private const val MAX_ATTEMPTS = 8

        private fun uniqueName(taskId: String) = "tidedl-scheduled-$taskId"

        /** 排定/改期：delay 为距到期毫秒；已到期则立即泵（不经 WorkManager）。 */
        fun schedule(context: Context, taskId: String, scheduledAtMillis: Long?) {
            val delay = SchedulePolicy.delayMillis(
                scheduledAtMillis, System.currentTimeMillis(),
            )
            val request = OneTimeWorkRequestBuilder<ScheduledDownloadWorker>()
                .setInputData(workDataOf(KEY_TASK_ID to taskId))
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("tidedl-scheduled")
                .build()
            // WorkManager 未初始化（单测/异常环境）时不拖垮入队：
            // 任务仍在 Room，重启恢复会补排唤醒。
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    uniqueName(taskId), ExistingWorkPolicy.REPLACE, request,
                )
            }.onFailure { Log.w(TAG, "排定时唤醒失败，靠重启补排：$taskId", it) }
        }

        fun cancel(context: Context, taskId: String) {
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork(uniqueName(taskId))
            }.onFailure { Log.w(TAG, "取消定时唤醒失败（忽略）：$taskId", it) }
        }
    }
}
