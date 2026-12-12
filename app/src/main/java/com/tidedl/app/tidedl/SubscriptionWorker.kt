package com.tidedl.app.tidedl

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import org.koin.core.context.GlobalContext

/**
 * 第十一轮订阅周期检查唤醒（复用第十轮 ScheduledDownloadWorker 模式）。
 *
 * - 单个周期任务（15 分钟，WorkManager 最小周期）统一扫到期源，
 *   每源间隔（1 小时/6 小时/每天）由 SubscriptionPolicy.isDue 判定，
 *   不为每个源各排一个周期任务（间隔改动/启停不用重排）。
 * - 网络约束 CONNECTED：无网络不跑，联网后自动补查；仅 Wi-Fi 的源
 *   在计量网络下由管理器推迟（不申请敏感权限）。
 * - 可靠性边界：WorkManager 持久化，应用被杀/重启后仍会检查；
 *   厂商省电/强杀后台可能延迟（几分钟到更久），管理页可手动立即检查，
 *   新内容不会丢（已见 ID diff，下次检查补上）。
 */
class SubscriptionWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            val manager = GlobalContext.get().get<SubscriptionManager>()
            val allOk = manager.checkDue()
            if (allOk || runAttemptCount >= MAX_ATTEMPTS) {
                Result.success()
            } else {
                Result.retry()
            }
        } catch (e: Exception) {
            Log.w(TAG, "订阅周期检查失败，退避重试", e)
            if (runAttemptCount >= MAX_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    companion object {
        private const val TAG = "SubscriptionWorker"
        private const val UNIQUE_NAME = "tidedl-subscriptions"
        private const val MAX_ATTEMPTS = 4

        /** 确保周期检查已排（幂等 KEEP；无订阅时跑一次也无事可做）。 */
        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SubscriptionWorker>(
                15, TimeUnit.MINUTES,
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("tidedl-subscriptions")
                .build()
            // WorkManager 未初始化（单测/异常环境）时不拖垮调用方：
            // 下次启动 start() 会补排。
            runCatching {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request,
                )
            }.onFailure { Log.w(TAG, "排订阅周期检查失败，靠下次启动补排", it) }
        }
    }
}
