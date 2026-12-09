package com.tidedl.app.tidedl

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.tidedl.app.tidedl.db.DownloadTaskEntity
import com.tidedl.app.tidedl.db.LegacyIdMapEntity
import com.tidedl.app.tidedl.db.RoomTaskIdMap
import com.tidedl.app.tidedl.db.RoomTaskStore
import com.tidedl.app.tidedl.db.TideDlDatabase
import com.tidedl.app.tidedl.db.toDownloadTask
import com.tidedl.app.tidedl.db.toEntity
import com.tidedl.core.engine.EngineId
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.router.MediaKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 阶段 1 Room 真库测试（M1_INTEGRATION.md §3 准入条件 1、3 的“建库/创建测试”）。
 * Robolectric 内存库：验证表结构、唯一索引、DAO 语义、RoomTaskStore /
 * RoomTaskIdMap 映射。真机建库、真实 yt-dlp 进程 kill、杀进程恢复仍需
 * 真机验证（见 S1_LANDING_REPORT.md）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TideDlDatabaseTest {

    private lateinit var db: TideDlDatabase
    private lateinit var store: RoomTaskStore
    private lateinit var idMap: RoomTaskIdMap

    private fun task(
        id: String = "task_1",
        normalizedUrl: String = "https://www.youtube.com/watch?v=abc",
        engine: EngineId = EngineId.YTDLP,
        selectedFormatId: String? = "137+140",
        status: TaskStatus = TaskStatus.QUEUED,
    ) = DownloadTask(
        id = id,
        sourceUrl = normalizedUrl,
        normalizedUrl = normalizedUrl,
        engine = engine,
        type = MediaKind.VIDEO,
        selectedFormatId = selectedFormatId,
        status = status,
        mediaItemIds = listOf("a,b", "c"),
        hasInfo = true,
        playlistIndex = 3,
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TideDlDatabase::class.java,
        ).allowMainThreadQueries().build()
        store = RoomTaskStore(db.taskDao())
        idMap = RoomTaskIdMap(db.legacyIdDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ---- 实体往返：31 列一一对应 ----

    @Test
    fun entityRoundTripKeepsAllFields() {
        val original = task()
        store.upsert(original)
        val read = store.getById("task_1")
        assertEquals(original, read)
    }

    @Test
    fun mediaItemIdsWithCommaRoundTrip() {
        store.upsert(task())
        assertEquals(listOf("a,b", "c"), store.getById("task_1")?.mediaItemIds)
    }

    @Test
    fun playlistIndexRoundTrip() {
        store.upsert(task())
        assertEquals(3, store.getById("task_1")?.playlistIndex)
    }

    // ---- 去重唯一索引 ----

    @Test
    fun dedupIndexReplaceSemantics_documentsSpec() {
        // RoomSchema.upsertSql 是 INSERT OR REPLACE：同去重键（URL + 引擎 +
        // 格式）的第二行不会抛异常，而是替换掉冲突行。去重真正靠
        // TideDlSchedulerAdapter.enqueuePair 的应用层预查，不靠本索引抛错。
        // 本测试锁定该语义：重复 upsert 后表里只有后写入的一行。
        store.upsert(task(id = "task_1"))
        store.upsert(task(id = "task_2"))
        val all = store.getAll()
        assertEquals(1, all.size)
        assertEquals("task_2", all[0].id)
    }

    @Test
    fun dedupIndexAllowsNullFormatTwice_documentsGap() {
        // SQLite NULL 语义缺口：selectedFormatId 为 NULL 时唯一索引不生效，
        // 两行可并存——入队去重须靠应用层预查兜底（见 TideDlSchedulerAdapter）。
        store.upsert(task(id = "task_1", selectedFormatId = null))
        store.upsert(task(id = "task_2", selectedFormatId = null))
        assertEquals(2, store.getAll().size)
    }

    // ---- DAO 查询 ----

    @Test
    fun findNonTerminalByUrlSkipsTerminal() {
        store.upsert(task(id = "task_1", status = TaskStatus.COMPLETED))
        store.upsert(task(id = "task_2", status = TaskStatus.QUEUED, selectedFormatId = null))
        val found = db.taskDao().findNonTerminalByUrl(
            "https://www.youtube.com/watch?v=abc",
            EngineId.YTDLP.name,
        )
        assertEquals(listOf("task_2"), found.map { it.id })
    }

    @Test
    fun getRecoverableReturnsOnlyFourStates() {
        store.upsert(task(id = "task_1", status = TaskStatus.DOWNLOADING, selectedFormatId = null))
        store.upsert(task(id = "task_2", status = TaskStatus.PAUSED, selectedFormatId = null))
        store.upsert(task(id = "task_3", status = TaskStatus.FAILED, selectedFormatId = null))
        store.upsert(task(id = "task_4", status = TaskStatus.COMPLETED, selectedFormatId = null))
        store.upsert(task(id = "task_5", status = TaskStatus.CANCELLED, selectedFormatId = null))
        assertEquals(
            setOf("task_1", "task_2", "task_3"),
            store.getRecoverable().map { it.id }.toSet(),
        )
    }

    @Test
    fun countNonTerminalCountsOnlyNonTerminal() {
        store.upsert(task(id = "task_1", status = TaskStatus.QUEUED, selectedFormatId = null))
        store.upsert(task(id = "task_2", status = TaskStatus.COMPLETED, selectedFormatId = null))
        assertEquals(1, db.taskDao().countNonTerminal())
    }

    @Test
    fun deleteTerminalRemovesOnlyTerminal() {
        store.upsert(task(id = "task_1", status = TaskStatus.COMPLETED, selectedFormatId = null))
        store.upsert(task(id = "task_2", status = TaskStatus.QUEUED, selectedFormatId = null))
        assertEquals(1, store.deleteTerminal())
        assertNotNull(store.getById("task_2"))
        assertNull(store.getById("task_1"))
    }

    @Test
    fun getByStatusAndGroup() {
        store.upsert(task(id = "task_1", status = TaskStatus.QUEUED, selectedFormatId = null))
        assertEquals(listOf("task_1"), store.getByStatus(TaskStatus.QUEUED).map { it.id })
        assertTrue(store.getByStatus(TaskStatus.DOWNLOADING).isEmpty())
    }

    // ---- legacy_id_map ----

    @Test
    fun idMapRegisterAndLookupBothWays() {
        assertTrue(idMap.register("task_1", "https://example.com/v1").isSuccess)
        assertEquals("task_1", idMap.lookupTaskId("https://example.com/v1"))
        assertEquals("https://example.com/v1", idMap.lookupSealId("task_1"))
        assertEquals(1, idMap.size())
    }

    @Test
    fun idMapRegisterIdempotent() {
        assertTrue(idMap.register("task_1", "https://example.com/v1").isSuccess)
        assertTrue(idMap.register("task_1", "https://example.com/v1").isSuccess)
        assertEquals(1, idMap.size())
    }

    @Test
    fun idMapConflictRejected() {
        assertTrue(idMap.register("task_1", "https://example.com/v1").isSuccess)
        assertTrue(idMap.register("task_1", "https://example.com/v2").isFailure)
        assertTrue(idMap.register("task_2", "https://example.com/v1").isFailure)
        assertEquals("https://example.com/v1", idMap.lookupSealId("task_1"))
    }

    @Test
    fun idMapRejectsInvalidIds() {
        assertTrue(idMap.register("not_a_task_id", "https://example.com/v1").isFailure)
        assertTrue(idMap.register("task_1", "task_looks_like_task_id").isFailure)
        assertTrue(idMap.register("task_1", "").isFailure)
        assertEquals(0, idMap.size())
    }

    @Test
    fun idMapRemoveBothWays() {
        idMap.register("task_1", "https://example.com/v1")
        assertTrue(idMap.removeByTaskId("task_1"))
        assertNull(idMap.lookupTaskId("https://example.com/v1"))
        idMap.register("task_1", "https://example.com/v1")
        assertTrue(idMap.removeBySealId("https://example.com/v1"))
        assertFalse(idMap.containsTaskId("task_1"))
    }

    @Test
    fun idMapInsertAbortsOnRawConflict() {
        // 绕过预查直接插重复 seal_id：普通 INSERT（ABORT）必须抛约束异常。
        db.legacyIdDao().insert(LegacyIdMapEntity("https://example.com/v1", "task_1"))
        try {
            db.legacyIdDao().insert(LegacyIdMapEntity("https://example.com/v1", "task_2"))
            throw AssertionError("期望约束异常")
        } catch (e: SQLiteConstraintException) {
            // 期望。
        }
    }

    // ---- 实体/数据类映射 ----

    @Test
    fun entityToDownloadTaskRoundTripDirect() {
        // 2026-12-10 修复：之前是 task().toEntity() 与 assertEquals(task(), …)
        // 两次调 task()，DownloadTask.createdAtMillis 默认取当前毫秒，
        // 两次调用跨过毫秒边界时就断言失败（潜伏的 flake）。只建一次。
        val original = task()
        val entity = original.toEntity()
        assertEquals(original, entity.toDownloadTask())
    }

    @Test
    fun unknownEnumNameThrowsOnRead() {
        val entity = task().toEntity().copy(engine = "NOT_AN_ENGINE")
        db.taskDao().upsert(entity)
        try {
            store.getById("task_1")
            throw AssertionError("期望 valueOf 抛异常")
        } catch (e: IllegalArgumentException) {
            // 期望：未知名必须报错，不得静默猜。
        }
    }
}
