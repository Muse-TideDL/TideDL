package com.tidedl.app.tidedl

import android.content.Context
import android.util.Log
import com.yausername.aria2c.Aria2c
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "NativeInitGate"

/**
 * 原生内核初始化门控（alpha.14）。
 *
 * 背景：App.onCreate 里 YoutubeDL.init / FFmpeg.init 跑在 IO 协程上
 * 异步完成，而用户完全可能在 init 完成前就点下载/probe（冷启动点
 * 链接进来尤其如此）。旧实现没有任何门控，execute 撞上未 init 的
 * 内核直接抛错（或行为未定义）。这里给 init 一个完成信号：
 * probe/下载 execute 前先 await（带超时兜底），init 完成即放行。
 *
 * 口径：
 * - YoutubeDL 与 FFmpeg 仍在 App 里**顺序** init（不盲目并行：
 *   两者都解压/加载原生库，并行只会抢 IO 与内存，收益不明）。
 * - init 失败也 markReady（带 failure 标记）：等待方立刻放行，
 *   execute 自己会把真实错误抛出来，不被门控吞掉、也不无限等。
 * - 超时兜底：等满 [AWAIT_TIMEOUT_MS] 仍无信号就放行继续
 *   （信号丢失不能把下载永久卡死；与 TideDlBootstrap 同口径）。
 * - aria2c 改首次启用懒 init：绝大多数用户不用外部下载器，
 *   启动时 init 它纯属浪费；首次真正要组装 aria2c 请求时才 init，
 *   失败则返回 false，调用方回落 yt-dlp 内置下载器，不整单失败。
 */
object NativeInitGate {

    /** 等待 init 信号的最长时限（毫秒）。init 正常数秒内完成。 */
    const val AWAIT_TIMEOUT_MS = 30_000L

    private val ready = CompletableDeferred<Boolean>()

    @Volatile
    private var initSuccess: Boolean? = null

    @Volatile
    private var aria2cInitialized = false

    private val aria2cLock = Any()

    /** App 在 YoutubeDL/FFmpeg 顺序 init 结束后调用（成功 true / 失败 false）。 */
    fun markReady(success: Boolean) {
        initSuccess = success
        if (!ready.isCompleted) {
            ready.complete(success)
        }
    }

    val isReady: Boolean get() = ready.isCompleted

    /**
     * 同步等待 init 完成（probe/下载的 execute 都是阻塞调用，
     * 调用方本就在 IO/Default 线程）。已就绪时零开销直接返回；
     * 超时或 init 失败返回 false，调用方照常继续 execute
     * （让内核自己报真实错误），绝不因门控把任务卡死。
     */
    fun awaitReadyBlocking(timeoutMillis: Long = AWAIT_TIMEOUT_MS): Boolean {
        initSuccess?.let { return it }
        val result = runBlocking {
            withTimeoutOrNull(timeoutMillis) { ready.await() }
        }
        if (result == null) {
            Log.w(TAG, "等原生内核 init 信号超时（${timeoutMillis}ms），放行继续，不阻塞下载")
            return false
        }
        if (!result) {
            Log.w(TAG, "原生内核 init 曾失败，放行继续（execute 将报真实错误）")
        }
        return result
    }

    /**
     * aria2c 懒 init（线程安全、只成功 init 一次）。
     * 返回 true 表示可用（调用方可以加 `--downloader libaria2c.so`）；
     * init 抛错返回 false 并记日志，下次调用会重试 init
     * （不把一次失败永久钉死），调用方本次回落内置下载器。
     */
    fun ensureAria2c(context: Context): Boolean {
        if (aria2cInitialized) return true
        synchronized(aria2cLock) {
            if (aria2cInitialized) return true
            return runCatching {
                Aria2c.init(context.applicationContext)
                aria2cInitialized = true
                Log.i(TAG, "aria2c 懒 init 完成（首次启用）")
                true
            }.onFailure {
                Log.w(TAG, "aria2c init 失败，本次回落 yt-dlp 内置下载器", it)
            }.getOrDefault(false)
        }
    }
}
