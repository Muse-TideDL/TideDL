package com.tidedl.app.tidedl

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.tidedl.app.tidedl.db.DownloadTaskEntity
import com.tidedl.app.tidedl.db.LegacyIdMapEntity
import com.tidedl.app.tidedl.db.RoomTaskIdMap
import com.tidedl.app.tidedl.db.RoomTaskStore
import com.tidedl.app.tidedl.db.SubscriptionEntity
import com.tidedl.app.tidedl.db.TIDEDL_MIGRATION_3_4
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
        playlistIndex: Int? = 3,
        extractAudioOverride: Boolean? = null,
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
        playlistIndex = playlistIndex,
        extractAudioOverride = extractAudioOverride,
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
        // alpha.14：唯一索引扩到去重身份全维度（URL + 引擎 + type + 格式 +
        // playlistIndex + extractAudioOverride）。全维度相同且非 NULL 时
        // INSERT OR REPLACE 替换冲突行；播放列表不同 index 各自独立成行，
        // 不再互相吞掉。去重真正靠 Adapter 应用层预查，不靠本索引抛错。
        store.upsert(task(id = "task_1", extractAudioOverride = false))
        store.upsert(task(id = "task_2", extractAudioOverride = false))
        val all = store.getAll()
        assertEquals(1, all.size)
        assertEquals("task_2", all[0].id)
        // 不同 playlistIndex：同 URL 同格式也并存（播放列表批量入队）。
        store.upsert(task(id = "task_3", playlistIndex = 4, extractAudioOverride = false))
        assertEquals(2, store.getAll().size)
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

    // ---- 第十一轮 DB v4：烧录列 + 订阅表 ----

    @Test
    fun burnSubtitleRoundTrip() {
        val original = task().copy(burnSubtitle = true, clipPrecise = true)
        store.upsert(original)
        assertEquals(true, store.getById(original.id)?.burnSubtitle)
        val plain = task(id = "task_2", normalizedUrl = "https://www.youtube.com/watch?v=def")
        store.upsert(plain)
        assertNull(store.getById(plain.id)?.burnSubtitle)
    }

    @Test
    fun subscriptionDaoCrudAndUniqueUrl() {
        val dao = db.subscriptionDao()
        val sub = SubscriptionEntity(
            id = "sub_1",
            sourceUrl = "https://www.youtube.com/@chan",
            normalizedUrl = "https://www.youtube.com/@chan",
            title = null,
            mode = "VIDEO",
            intervalMinutes = 360,
            enabled = true,
            wifiOnly = false,
            firstRunLatest = 0,
            firstRunDone = false,
            seenKeys = "",
            lastCheckAtMillis = 0L,
            lastResult = null,
            consecutiveFailures = 0,
            createdAtMillis = 1L,
            updatedAtMillis = 1L,
        )
        dao.upsert(sub)
        assertEquals(sub, dao.getById("sub_1"))
        assertEquals(sub, dao.getByNormalizedUrl(sub.normalizedUrl))
        dao.upsert(sub.copy(firstRunDone = true, seenKeys = "youtube:a"))
        assertEquals(true, dao.getById("sub_1")?.firstRunDone)
        assertEquals(1, dao.getAll().size)
        assertEquals(1, dao.deleteById("sub_1"))
        assertNull(dao.getById("sub_1"))
    }

    @Test
    fun migration3To4KeepsTasksAndAddsSubscriptionTable() {
        // 独立内存 SQLite 模拟 v3 形态（download_tasks 无 burnSubtitle
        // 列、无 subscriptions 表），跑迁移后旧行保留、新列可空、
        // 订阅表可写（真机旧库升级仍待覆盖安装实测）。
        val factory = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(
                ApplicationProvider.getApplicationContext(),
            ).name(null).callback(
                object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE download_tasks (id TEXT PRIMARY KEY, " +
                                "scheduledAtMillis INTEGER, clipSections TEXT, " +
                                "clipPrecise INTEGER)",
                        )
                        db.execSQL(
                            "INSERT INTO download_tasks VALUES ('task_old', NULL, NULL, NULL)",
                        )
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build(),
        )
        val sqlite = helper.writableDatabase
        TIDEDL_MIGRATION_3_4.migrate(sqlite)
        sqlite.query("SELECT id, burnSubtitle FROM download_tasks").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("task_old", cursor.getString(0))
            assertTrue(cursor.isNull(1))
        }
        sqlite.execSQL(
            "INSERT INTO subscriptions (id, sourceUrl, normalizedUrl, mode, " +
                "intervalMinutes, enabled, wifiOnly, firstRunLatest, firstRunDone, " +
                "seenKeys, lastCheckAtMillis, consecutiveFailures, createdAtMillis, " +
                "updatedAtMillis) VALUES ('sub_1', 'https://x.com/a', " +
                "'https://x.com/a', 'VIDEO', 360, 1, 0, 0, 0, '', 0, 0, 1, 1)",
        )
        sqlite.query("SELECT COUNT(*) FROM subscriptions").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        helper.close()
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
