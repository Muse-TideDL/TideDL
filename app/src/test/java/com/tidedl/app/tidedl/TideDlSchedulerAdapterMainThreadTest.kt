package com.tidedl.app.tidedl

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.tidedl.app.download.FakeDownloaderV2
import com.tidedl.app.download.Task
import com.tidedl.app.download.TaskFactory
import com.tidedl.app.tidedl.db.RoomTaskIdMap
import com.tidedl.app.tidedl.db.RoomTaskStore
import com.tidedl.app.tidedl.db.TideDlDatabase
import com.tidedl.core.engine.EngineId
import com.tidedl.core.queue.BackupRestoreGate
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.InMemoryQueueScheduler
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.queue.TaskStore
import com.tidedl.core.router.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 主线程回归测试（2026-12-10 真机问题修复）。
 *
 * 真机复现：格式页 / 播放列表页 / 下载页用 rememberCoroutineScope
 * （= Main）直接调 TideDlSchedulerAdapter.enqueuePair/cancelTask 等，
 * 适配器里的同步 Room DAO 在主线程抛 IllegalStateException；异常不
 * 是 Result.failure，UI 的 .onFailure 回落跑不到，协程无声死掉、
 * 下载永远不开始（用户只看到点了下载没反应）。
 *
 * 关键：这里的内存库刻意不加 allowMainThreadQueries()（与生产
 * App.kt 一致；旧 TideDlSchedulerAdapterTest 加了该选项，所以
 * 一直没暴露这个问题）。本测试跑在 Robolectric 主线程，与真机
 * rememberCoroutineScope 的线程一致。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TideDlSchedulerAdapterMainThreadTest {

    private lateinit var db: TideDlDatabase
    private lateinit var adapter: TideDlSchedulerAdapter
    private lateinit var store: RoomTaskStore

    private fun downloadTask(
        url: String = "https://www.youtube.com/watch?v=abc",
        normalizedUrl: String = url,
    ) = DownloadTask(
        id = DownloadTask.generateId(),
        sourceUrl = url,
        normalizedUrl = normalizedUrl,
        engine = EngineId.YTDLP,
        type = MediaKind.VIDEO,
    )

    private fun sealTaskWithState(url: String): TaskFactory.TaskWithState {
        val task = Task(url = url, preferences = com.tidedl.app.util.DownloadUtil.DownloadPreferences.EMPTY)
        return TaskFactory.TaskWithState(
            task,
            Task.State(
                Task.DownloadState.Idle,
                null,
                Task.ViewState(url = url, title = url),
            ),
        )
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        // 注意：不加 allowMainThreadQueries()，与生产一致。
        db = Room.inMemoryDatabaseBuilder(context, TideDlDatabase::class.java).build()
        store = RoomTaskStore(db.taskDao())
        val scheduler = InMemoryQueueScheduler(store = store)
        adapter = TideDlSchedulerAdapter(
            context = context,
            scheduler = scheduler,
            taskStore = store,
            idMap = RoomTaskIdMap(db.legacyIdDao()),
            taskDao = db.taskDao(),
            downloader = FakeDownloaderV2,
            gate = BackupRestoreGate(),
        )
        TideDlBootstrap.resetForTest()
    }

    @After
    fun tearDown() {
        db.close()
        TideDlBootstrap.resetForTest()
    }

    @Test
    fun directRoomCallFromMainThreadThrows() {
        // 前置验证：本测试线程就是 Room 认定的主线程；直接调同步 DAO
        // 必须抛 IllegalStateException。若此测试失败（没抛），说明
        // Robolectric 下主线程判定与真机不同，下面的回归测试也就失去意义。
        try {
            db.taskDao().getAll()
            fail("同步 Room DAO 在主线程应抛 IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(
                "异常信息应提及主线程：${e.message}",
                (e.message ?: "").contains("main thread"),
            )
        }
    }

    @Test
    fun enqueuePairCalledFromMainThreadSucceeds() = runBlocking {
        // 真机复现：格式页点下载时就是从主线程调 enqueuePair。
        // 未修复前这里抛 Room 主线程异常、下载无声不开始；
        // 修复后适配器内部切 IO，应成功并经泵交给 V2。
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val result = adapter.enqueuePair(downloadTask(), seal)
        assertTrue("主线程调 enqueuePair 应成功：${result.exceptionOrNull()}", result.isSuccess)
        val stored = result.getOrNull()!!
        val status = withContext(Dispatchers.IO) { store.getById(stored.id)?.status }
        assertEquals(TaskStatus.DOWNLOADING, status)
        val sealId = withContext(Dispatchers.IO) { db.legacyIdDao().getSealId(stored.id) }
        assertEquals(seal.task.id, sealId)
    }

    @Test
    fun cancelTaskCalledFromMainThreadSucceeds() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        // 下载页取消按钮同样在主线程调 cancelTask。
        val cancelled = adapter.cancelTask(task.id)
        assertTrue(cancelled.isSuccess)
        val status = withContext(Dispatchers.IO) { store.getById(task.id)?.status }
        assertEquals(TaskStatus.CANCELLED, status)
    }

    @Test
    fun resumeTaskCalledFromMainThreadSucceeds() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        adapter.pauseTask(task.id)
        val resumed = adapter.resumeTask(task.id)
        assertTrue(resumed.isSuccess)
    }

    @Test
    fun enqueuePairReturnsFailureInsteadOfThrowingWhenStoreFails() = runBlocking {
        // 未预期异常应转为 Result.failure（调用方的 .onFailure 回落
        // 到 V2 直连才有机会生效），而不是抛到调用方、让协程无声死掉。
        val throwingStore = object : TaskStore by store {
            override fun upsert(task: DownloadTask) {
                throw IllegalStateException("模拟 Room 写入失败")
            }
        }
        val failingAdapter = TideDlSchedulerAdapter(
            context = ApplicationProvider.getApplicationContext(),
            scheduler = InMemoryQueueScheduler(store = throwingStore),
            taskStore = store,
            idMap = RoomTaskIdMap(db.legacyIdDao()),
            taskDao = db.taskDao(),
            downloader = FakeDownloaderV2,
            gate = BackupRestoreGate(),
        )
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val result = failingAdapter.enqueuePair(downloadTask(), seal)
        assertTrue("store 抛异常时 enqueuePair 应返回 failure 而不是抛异常", result.isFailure)
    }

    @Test
    fun startupFailureStillMarksReady() = runBlocking {
        // 阶段 1 启动任一步失败也不能让就绪信号丢掉：run() 的 finally
        // 必须 markReady，否则 DownloaderV2 的 init 会一直等（现另有
        // 15s 超时兜底，但首先信号本身不应丢）。
        // 这里用一个 getRecoverable() 抛异常的 store 强制恢复阶段失败
        // （MMKV 在 Robolectric 下本就无法加载，也可能先失败——两种
        // 路径都应走到 finally 的 markReady）。
        val throwingStore = object : TaskStore by store {
            override fun getRecoverable(): List<DownloadTask> {
                throw IllegalStateException("模拟恢复阶段失败")
            }

            override fun upsert(task: DownloadTask) {
                throw IllegalStateException("模拟写入失败")
            }
        }
        val failingAdapter = TideDlSchedulerAdapter(
            context = ApplicationProvider.getApplicationContext(),
            scheduler = InMemoryQueueScheduler(store = throwingStore),
            taskStore = throwingStore,
            idMap = RoomTaskIdMap(db.legacyIdDao()),
            taskDao = db.taskDao(),
            downloader = FakeDownloaderV2,
            gate = BackupRestoreGate(),
        )
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        TideDlStage1Startup.run(
            context = context,
            store = throwingStore,
            idMap = RoomTaskIdMap(db.legacyIdDao()),
            gate = BackupRestoreGate(),
            adapter = failingAdapter,
        )
        assertTrue("启动失败也必须 markReady", TideDlBootstrap.ready.value)
        assertNotNull("启动失败应记录 migrationError", TideDlBootstrap.migrationError)
    }
}
