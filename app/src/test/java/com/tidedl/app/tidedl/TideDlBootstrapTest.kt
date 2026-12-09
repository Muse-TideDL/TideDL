package com.tidedl.app.tidedl

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * TideDlBootstrap 超时兜底测试（2026-12-10 真机问题修复）。
 *
 * 背景：awaitReady() 之前是无限等待；如果启动协程在 markReady 之前就
 * 挂掉，DownloaderV2 的 init 会永远等不到信号、下载永远不开始。
 * 修复后带 15s 超时，超时返回 false，调用方按 LEGACY_RESTORE 兜底继续。
 */
class TideDlBootstrapTest {

    @Before
    fun setUp() {
        TideDlBootstrap.resetForTest()
    }

    @After
    fun tearDown() {
        TideDlBootstrap.resetForTest()
    }

    @Test
    fun awaitReadyReturnsFalseOnTimeoutWhenNeverMarked() = runBlocking {
        val start = System.currentTimeMillis()
        val ready = TideDlBootstrap.awaitReady(timeoutMillis = 200)
        val elapsed = System.currentTimeMillis() - start
        assertFalse("从未 markReady 时 awaitReady 应超时返回 false", ready)
        // 超时应按时返回，而不是无限挂起。
        assertTrue("awaitReady 应在约 200ms 超时返回，实际 ${elapsed}ms", elapsed < 3000)
    }

    @Test
    fun awaitReadyReturnsTrueAfterMarkReady() = runBlocking {
        TideDlBootstrap.markReady()
        assertTrue(TideDlBootstrap.awaitReady(timeoutMillis = 200))
    }

    @Test
    fun markReadyIsIdempotent() = runBlocking {
        TideDlBootstrap.markReady()
        TideDlBootstrap.markReady()
        assertTrue(TideDlBootstrap.awaitReady(timeoutMillis = 200))
        assertTrue(TideDlBootstrap.ready.value)
    }

    @Test
    fun awaitReadyWithZeroTimeoutReturnsImmediatelyWhenNotReady() = runBlocking {
        val start = System.currentTimeMillis()
        assertFalse(TideDlBootstrap.awaitReady(timeoutMillis = 0))
        assertTrue(System.currentTimeMillis() - start < 3000)
    }
}
