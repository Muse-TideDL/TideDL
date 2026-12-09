package com.junkfood.seal.tidedl

import com.tidedl.core.queue.MigrationReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/**
 * 阶段 1 启动就绪信号（M1_INTEGRATION.md §3 条件 4 排序要求）。
 *
 * `DownloaderV2Impl.init` 在决定是否从 MMKV 恢复前 awaitReady()：避免
 * 启动时 MMKV 与 Room 两边同时恢复导致任务重复。只有
 * [TideDlStage1Startup.run] 结束（成功或失败兜底）后才 markReady。
 */
object TideDlBootstrap {
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /** 首次启动 MMKV 迁移的报告（无迁移时为 null）。 */
    @Volatile
    var migrationReport: MigrationReport? = null

    /** 阶段 1 启动失败时的异常（失败时保留 LEGACY_RESTORE 兜底）。 */
    @Volatile
    var migrationError: Throwable? = null

    suspend fun awaitReady() {
        ready.first { it }
    }

    fun markReady() {
        _ready.value = true
    }
}
