package com.tidedl.app.tidedl

import androidx.annotation.VisibleForTesting
import com.tidedl.core.queue.MigrationReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 阶段 1 启动就绪信号（M1_INTEGRATION.md §3 条件 4 排序要求）。
 *
 * `DownloaderV2Impl.init` 在决定是否从 MMKV 恢复前 awaitReady()：避免
 * 启动时 MMKV 与 Room 两边同时恢复导致任务重复。只有
 * [TideDlStage1Startup.run] 结束（成功或失败兜底）后才 markReady。
 *
 * 2026-12-10 真机问题修复：awaitReady() 之前是无限等待——如果启动
 * 协程在 markReady 之前就挂掉（例如 Koin 取适配器抛异常、adapter.start()
 * 挂起），DownloaderV2 的 init 会永远等不到信号。现在带 15s 超时：
 * 超时返回 false，调用方按 LEGACY_RESTORE 兜底继续，下载绝不能被
 * 启动信号永久卡死。
 */
object TideDlBootstrap {
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /** 等待就绪信号的最长时限（毫秒）。 */
    const val AWAIT_TIMEOUT_MS = 15_000L

    /** 首次启动 MMKV 迁移的报告（无迁移时为 null）。 */
    @Volatile
    var migrationReport: MigrationReport? = null

    /** 阶段 1 启动失败时的异常（失败时保留 LEGACY_RESTORE 兜底）。 */
    @Volatile
    var migrationError: Throwable? = null

    /**
     * 等待就绪信号；超时返回 false（调用方兜底继续，不抛、不挂起）。
     * 未超时且收到信号时返回 true。
     */
    suspend fun awaitReady(timeoutMillis: Long = AWAIT_TIMEOUT_MS): Boolean {
        return withTimeoutOrNull(timeoutMillis) { ready.first { it } } != null
    }

    fun markReady() {
        _ready.value = true
    }

    /** 仅测试用：重置就绪信号（单例状态跨测试用例泄漏时用）。 */
    @VisibleForTesting
    fun resetForTest() {
        _ready.value = false
        migrationReport = null
        migrationError = null
    }
}
