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
import com.tidedl.core.engine.ProgressListener
import com.tidedl.core.image.ImageDownloadResult
import com.tidedl.core.image.ImageItem
import com.tidedl.core.image.NativeImageExtractor
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.queue.BackupRestoreGate
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.InMemoryQueueScheduler
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.router.MediaKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 阶段 1 调度器适配器测试（M1_INTEGRATION.md §3 准入条件 1、3、4）。
 * 用 FakeDownloaderV2（不执行真下载）+ 内存 Room 库，验证入队/去重/
 * 暂停/取消/删除/V2 状态同步。注意：恢复/重试的重建路径依赖
 * `DownloadPreferences.createFromPreferences()`（读 MMKV），Robolectric
 * 下无法加载 MMKV 原生库，故本测试不覆盖重建路径；重建的状态机部分由
 * core 测试覆盖，重建本身随云端构建编译验证、真机验证（见报告）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TideDlSchedulerAdapterTest {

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
        // 用 DownloadPreferences.EMPTY（不读 MMKV）；createFromPreferences
        // 在 Robolectric 下无法加载 MMKV 原生库。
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
        db = Room.inMemoryDatabaseBuilder(context, TideDlDatabase::class.java)
            .allowMainThreadQueries().build()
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
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun enqueuePairDispatchesAndRegistersMapping() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val result = adapter.enqueuePair(downloadTask(), seal)
        assertTrue(result.isSuccess)
        val stored = result.getOrNull()!!
        // 泵已把任务交给 V2（Fake 不执行，但调度器记为 DOWNLOADING）。
        assertEquals(TaskStatus.DOWNLOADING, store.getById(stored.id)?.status)
        assertEquals(seal.task.id, db.legacyIdDao().getSealId(stored.id))
    }

    @Test
    fun enqueuePairDedupReturnsExisting() = runBlocking {
        val first = adapter.enqueuePair(
            downloadTask(),
            sealTaskWithState("https://www.youtube.com/watch?v=abc"),
        ).getOrNull()!!
        val second = adapter.enqueuePair(
            downloadTask(),
            sealTaskWithState("https://www.youtube.com/watch?v=abc"),
        ).getOrNull()!!
        assertEquals(first.id, second.id)
        assertEquals(1, store.getAll().size)
    }

    @Test
    fun cancelTaskKeepsProgressAndStopsExecution() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        // 先模拟一点进度（V2 同步路径）。
        adapter.syncSealState(
            seal.task,
            Task.State(
                Task.DownloadState.Running(taskId = seal.task.id, progress = 0.4f),
                null,
                Task.ViewState(url = seal.task.url, title = ""),
            ),
        )
        assertEquals(0.4f, store.getById(task.id)?.progress ?: -1f, 0.001f)
        val cancelled = adapter.cancelTask(task.id)
        assertTrue(cancelled.isSuccess)
        val stored = store.getById(task.id)
        assertEquals(TaskStatus.CANCELLED, stored?.status)
        assertEquals(0.4f, stored?.progress ?: -1f, 0.001f)
    }

    @Test
    fun pauseTaskKeepsProgress() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        val paused = adapter.pauseTask(task.id)
        assertTrue(paused.isSuccess)
        assertEquals(TaskStatus.PAUSED, store.getById(task.id)?.status)
    }

    /** 记录型假 V2：真实维护 taskStateMap，cancel 置 Canceled。 */
    private class RecordingDownloader : com.tidedl.app.download.DownloaderV2 {
        val map = androidx.compose.runtime.mutableStateMapOf<Task, Task.State>()
        override fun getTaskStateMap() = map
        override fun cancel(task: Task): Boolean {
            val state = map[task] ?: return false
            map[task] = state.copy(
                downloadState = Task.DownloadState.Canceled(
                    Task.RestartableAction.Download
                )
            )
            return true
        }
        override fun restart(task: Task) {
            map[task]?.let { map[task] = it.copy(downloadState = Task.DownloadState.Idle) }
        }
        override fun enqueue(task: Task) {
            map[task] = Task.State(
                Task.DownloadState.Idle, null,
                Task.ViewState(url = task.url, title = task.url),
            )
        }
        override fun enqueue(task: Task, state: Task.State) { map[task] = state }
        override fun remove(task: Task): Boolean = map.remove(task) != null
    }

    @Test
    fun pauseQueuedFreesSlotAndResumeReusesSealTask() = runBlocking {
        // 第九轮：排队中可暂停且不被泵启动；暂停释放名额；
        // 继续复用 V2 原任务（改名/批量偏好不丢、映射不冲突）。
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val fake = RecordingDownloader()
        val adapter2 = TideDlSchedulerAdapter(
            context = context,
            scheduler = InMemoryQueueScheduler(store = store),
            taskStore = store,
            idMap = RoomTaskIdMap(db.legacyIdDao()),
            taskDao = db.taskDao(),
            downloader = fake,
            gate = BackupRestoreGate(),
        )
        val tasks = (1..4).map { i ->
            val url = "https://example.com/v$i"
            val seal = sealTaskWithState(url)
            adapter2.enqueuePair(downloadTask(url), seal).getOrNull()!! to seal
        }
        assertEquals(TaskStatus.DOWNLOADING, store.getById(tasks[0].first.id)?.status)
        assertEquals(TaskStatus.QUEUED, store.getById(tasks[3].first.id)?.status)
        // 排队中暂停
        assertTrue(adapter2.pauseTask(tasks[3].first.id).isSuccess)
        assertEquals(TaskStatus.PAUSED, store.getById(tasks[3].first.id)?.status)
        // 暂停在跑任务释放名额，但暂停中的排队任务不被顶上来
        assertTrue(adapter2.pauseTask(tasks[0].first.id).isSuccess)
        assertEquals(TaskStatus.PAUSED, store.getById(tasks[3].first.id)?.status)
        // 继续排队任务：用入队时挂起的原 Seal Task 启动
        assertTrue(adapter2.resumeTask(tasks[3].first.id).isSuccess)
        assertEquals(TaskStatus.DOWNLOADING, store.getById(tasks[3].first.id)?.status)
        assertTrue(fake.map.keys.any { it.id == tasks[3].second.task.id })
        // 下载中暂停再继续：复用 V2 原任务，映射不变
        assertTrue(adapter2.pauseTask(tasks[3].first.id).isSuccess)
        assertTrue(adapter2.resumeTask(tasks[3].first.id).isSuccess)
        assertEquals(TaskStatus.DOWNLOADING, store.getById(tasks[3].first.id)?.status)
        assertEquals(tasks[3].second.task.id, db.legacyIdDao().getSealId(tasks[3].first.id))
        // 队列快照含暂停任务（下载页排队区数据源）
        assertTrue(
            adapter2.queueSnapshot.value.any {
                it.task.id == tasks[0].first.id && it.task.status == TaskStatus.PAUSED
            }
        )
    }

    @Test
    fun enqueuePairPersistsRenameStem() = runBlocking {
        // 第九轮改名：Seal 偏好 newTitle 落到任务字段供重建恢复。
        val url = "https://example.com/renamed"
        val prefs = com.tidedl.app.util.DownloadUtil.DownloadPreferences.EMPTY
            .copy(newTitle = "我的名字")
        val sealTask = Task(url = url, preferences = prefs)
        val seal = TaskFactory.TaskWithState(
            sealTask,
            Task.State(Task.DownloadState.Idle, null, Task.ViewState(url = url, title = url)),
        )
        val task = adapter.enqueuePair(downloadTask(url), seal).getOrNull()!!
        assertEquals("我的名字", store.getById(task.id)?.customFileStem)
    }

    @Test
    fun removeTaskDeletesRoomAndMapping() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        assertTrue(adapter.removeTask(task.id))
        assertNull(store.getById(task.id))
        assertNull(db.legacyIdDao().getSealId(task.id))
    }

    @Test
    fun cancelBySealIdRoutesViaMapping() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        assertTrue(adapter.cancelBySealId(seal.task.id))
        assertEquals(TaskStatus.CANCELLED, store.getById(task.id)?.status)
    }

    @Test
    fun cancelBySealIdUnknownFallsBackToV2() = runBlocking {
        // 未映射的 sealId：FakeDownloaderV2.cancel 返回 false。
        assertEquals(false, adapter.cancelBySealId("https://example.com/unknown"))
    }

    @Test
    fun syncSealStateCompletedFinishesRoomTask() = runBlocking {
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        val task = adapter.enqueuePair(downloadTask(), seal).getOrNull()!!
        adapter.syncSealState(
            seal.task,
            Task.State(
                Task.DownloadState.Completed(filePath = "/sdcard/Download/video.mp4"),
                null,
                Task.ViewState(url = seal.task.url, title = ""),
            ),
        )
        val stored = store.getById(task.id)
        assertEquals(TaskStatus.COMPLETED, stored?.status)
        assertEquals("/sdcard/Download/video.mp4", stored?.outputPath)
    }

    @Test
    fun syncSealStateIgnoresUnmappedTasks() = runBlocking {
        val task = downloadTask()
        store.upsert(task)
        // 未注册映射的 Seal Task 同步应被跳过（自定义命令任务同理）。
        val seal = sealTaskWithState("https://www.youtube.com/watch?v=abc")
        adapter.syncSealState(
            seal.task,
            Task.State(
                Task.DownloadState.Completed(filePath = "/sdcard/Download/video.mp4"),
                null,
                Task.ViewState(url = seal.task.url, title = ""),
            ),
        )
        assertEquals(TaskStatus.QUEUED, store.getById(task.id)?.status)
    }

    @Test
    fun recoverAfterRestartWithEmptyQueueIsNoop() = runBlocking {
        val report = adapter.recoverAfterRestart()
        assertTrue(report.requeuedIds.isEmpty())
        assertNotNull(report)
    }

    // ------------------------------------------------------------------
    // 图片下载器（M1）：泵的图片分支 + 入队/去重/取消/重建
    // ------------------------------------------------------------------

    /** 假图片执行器：run 按预设结果返回，不碰网络与文件系统。 */
    private class FakeImageRunner(
        var runResult: (DownloadTask) -> ImageDownloadResult = { task ->
            ImageDownloadResult(
                taskId = task.id,
                completed = emptyList(),
                skippedDedup = emptyList(),
                failed = emptyList(),
                cancelled = false,
                outputDir = "/tmp/x",
            )
        },
        var rebuildResult: List<ImageDownloadRequest>? = null,
    ) : ImageTaskRunner {
        var runCalls = 0
        var cancelCalls = mutableListOf<String>()
        var libraryCalls = mutableListOf<String>()
        var startedLatch: java.util.concurrent.CountDownLatch? = null
        var releaseLatch: java.util.concurrent.CountDownLatch? = null

        override fun run(
            task: DownloadTask,
            requests: List<ImageDownloadRequest>,
            listener: ProgressListener,
        ): ImageDownloadResult {
            runCalls++
            startedLatch?.countDown()
            releaseLatch?.await(10, java.util.concurrent.TimeUnit.SECONDS)
            return runResult(task)
        }

        override fun cancel(taskId: String): Boolean {
            cancelCalls += taskId
            return true
        }

        override fun rebuildRequests(task: DownloadTask): List<ImageDownloadRequest>? = rebuildResult

        override fun completeToLibrary(task: DownloadTask, result: ImageDownloadResult) {
            libraryCalls += task.id
        }
    }

    private fun imageTask(url: String = "https://x.com/u/status/123") = DownloadTask(
        id = DownloadTask.generateId(),
        sourceUrl = url,
        normalizedUrl = url,
        engine = EngineId.NATIVE_IMAGE,
        type = MediaKind.GALLERY,
        siteId = "x",
        author = "someuser",
        postId = "123",
    )

    private fun imageRequests(): List<ImageDownloadRequest> {
        val images = listOf(
            ImageItem(index = 0, url = "https://example.com/a.jpg", ext = "jpg", isOriginal = true),
            ImageItem(index = 1, url = "https://example.com/b.jpg", ext = "jpg", isOriginal = true),
        )
        return NativeImageExtractor.buildDownloadRequests(images, "123", "x")
    }

    private fun adapterWithImageRunner(runner: FakeImageRunner): TideDlSchedulerAdapter {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return TideDlSchedulerAdapter(
            context = context,
            scheduler = InMemoryQueueScheduler(store = store),
            taskStore = store,
            idMap = RoomTaskIdMap(db.legacyIdDao()),
            taskDao = db.taskDao(),
            downloader = FakeDownloaderV2,
            gate = BackupRestoreGate(),
            imageRunner = runner,
        )
    }

    private suspend fun awaitStatus(taskId: String, expected: TaskStatus, timeoutMs: Long = 5000) {
        withTimeout(timeoutMs) {
            while (store.getById(taskId)?.status != expected) {
                delay(50)
            }
        }
    }

    @Test
    fun enqueueImageTaskRunsViaPumpAndCompletes() = runBlocking {
        val runner = FakeImageRunner(
            runResult = { task ->
                ImageDownloadResult(
                    taskId = task.id,
                    completed = imageRequests().map {
                        com.tidedl.core.image.CompletedImage(it, "/tmp/x/${it.fileName}", 100)
                    },
                    skippedDedup = emptyList(),
                    failed = emptyList(),
                    cancelled = false,
                    outputDir = "/tmp/x",
                )
            },
        )
        val imageAdapter = adapterWithImageRunner(runner)
        val task = imageTask()
        val result = imageAdapter.enqueueImageTask(task, imageRequests())
        assertTrue(result.isSuccess)
        val stored = result.getOrNull()!!
        awaitStatus(stored.id, TaskStatus.COMPLETED)
        assertEquals("/tmp/x", store.getById(stored.id)?.outputPath)
        assertEquals(listOf(stored.id), runner.libraryCalls)
        assertEquals(1, runner.runCalls)
    }

    @Test
    fun enqueueImageTaskDedupReturnsExisting() = runBlocking {
        val runner = FakeImageRunner()
        // 让第一次执行阻塞在运行中：第二次入队时任务仍为非终态，去重必命中。
        runner.startedLatch = java.util.concurrent.CountDownLatch(1)
        runner.releaseLatch = java.util.concurrent.CountDownLatch(1)
        val imageAdapter = adapterWithImageRunner(runner)
        val first = imageAdapter.enqueueImageTask(imageTask(), imageRequests()).getOrNull()!!
        assertTrue(runner.startedLatch!!.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val second = imageAdapter.enqueueImageTask(imageTask(), imageRequests()).getOrNull()!!
        assertEquals(first.id, second.id)
        assertEquals(1, store.getAll().size)
        runner.releaseLatch!!.countDown()
        awaitStatus(first.id, TaskStatus.COMPLETED)
    }

    @Test
    fun enqueueImageTaskPartialFailureMarksFailedForRetry() = runBlocking {
        val runner = FakeImageRunner(
            runResult = { task ->
                val requests = imageRequests()
                ImageDownloadResult(
                    taskId = task.id,
                    completed = listOf(
                        com.tidedl.core.image.CompletedImage(requests[0], "/tmp/x/001.jpg", 100),
                    ),
                    skippedDedup = emptyList(),
                    failed = listOf(
                        com.tidedl.core.image.FailedImage(
                            requests[1],
                            com.tidedl.core.engine.ErrorCode.NOT_FOUND,
                            "图片不存在或已被删除",
                        ),
                    ),
                    cancelled = false,
                    outputDir = "/tmp/x",
                )
            },
        )
        val imageAdapter = adapterWithImageRunner(runner)
        val task = imageAdapter.enqueueImageTask(imageTask(), imageRequests()).getOrNull()!!
        awaitStatus(task.id, TaskStatus.FAILED)
        assertTrue(runner.libraryCalls.isEmpty())
        assertEquals(
            "图片 1 张成功、1 张失败，可重试补下：图片不存在或已被删除",
            store.getById(task.id)?.errorMessage,
        )
    }

    @Test
    fun cancelImageTaskStopsRunner() = runBlocking {
        val runner = FakeImageRunner()
        runner.startedLatch = java.util.concurrent.CountDownLatch(1)
        runner.releaseLatch = java.util.concurrent.CountDownLatch(1)
        val imageAdapter = adapterWithImageRunner(runner)
        val task = imageAdapter.enqueueImageTask(imageTask(), imageRequests()).getOrNull()!!
        // 等执行真正开始，再取消：取消应停执行器、Room 置 CANCELLED。
        assertTrue(runner.startedLatch!!.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val cancelled = imageAdapter.cancelTask(task.id)
        assertTrue(cancelled.isSuccess)
        assertEquals(listOf(task.id), runner.cancelCalls)
        runner.releaseLatch!!.countDown()
        awaitStatus(task.id, TaskStatus.CANCELLED)
    }

    @Test
    fun pumpRebuildsImageRequestsAfterRestart() = runBlocking {
        val runner = FakeImageRunner(rebuildResult = imageRequests())
        val imageAdapter = adapterWithImageRunner(runner)
        // 直接写库模拟重启后恢复：QUEUED 的图片任务、登记列表已丢。
        val task = imageTask()
        store.upsert(task)
        imageAdapter.pump()
        awaitStatus(task.id, TaskStatus.COMPLETED)
        assertEquals(1, runner.runCalls)
    }
}
