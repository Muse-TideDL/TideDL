package com.tidedl.app.tidedl.db

import android.database.sqlite.SQLiteConstraintException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.tidedl.core.engine.EngineId
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.queue.InMemoryTaskIdMap
import com.tidedl.core.queue.RoomSchema
import com.tidedl.core.queue.TaskIdMap
import com.tidedl.core.queue.TaskStatus
import com.tidedl.core.queue.TaskStore
import com.tidedl.core.router.MediaKind

/**
 * TideDL 阶段 1 Room 落地（M1_INTEGRATION.md §3 准入条件 1、3）。
 *
 * 放置决策：Room 实现放在 Seal app 模块，不放在 tidedl-core——core 是
 * 纯 Kotlin 模块（`run_tests.sh` 只用 kotlinc，无 Room 依赖），给
 * `DownloadTask` 加 `@Entity` 会打破这一定位。故这里用镜像实体
 * [DownloadTaskEntity]（30 列，与 `DownloadTask` 字段一一对应），
 * [RoomTaskStore] 在两边做映射；表结构以 `RoomSchema` 的设计规约为准。
 *
 * - 库：独立 `TideDlDatabase` v1，绝不并入上游 `AppDatabase` v5。
 * - 去重：唯一索引 `(normalizedUrl, engine, selectedFormatId)`；SQLite
 *   NULL 语义缺口（`selectedFormatId` 为 NULL 时索引不生效）与缺失的
 *   `outputDir` 维度，由入队时的应用层预查兜底（见
 *   `TideDlSchedulerAdapter.enqueuePair` 与 `findNonTerminalByUrl`）。
 * - `legacy_id_map` 的写入是普通 INSERT（ABORT），不是 REPLACE：
 *   REPLACE 会在冲突时静默覆盖已有绑定，违反 `TaskIdMap` 语义；
 *   [RoomTaskIdMap.register] 捕获约束异常转 `Result.failure`。
 */

// ------------------------------------------------------------------
// 实体
// ------------------------------------------------------------------

/**
 * `download_tasks` 的 Room 实体：`DownloadTask` 的镜像，字段名即列名。
 * 枚举存 TEXT 存枚举名；`mediaItemIds` 存 JSON 字符串（见 [TideDlConverters]）；
 * `hasInfo` 存 INTEGER 0/1（Room 原生支持 Boolean↔INTEGER）。
 */
@Entity(
    tableName = "download_tasks",
    indices = [
        // alpha.14：唯一索引扩到去重身份全维度。旧索引只有
        // (normalizedUrl, engine, selectedFormatId)，播放列表各条
        // 同 URL 同格式时 upsert REPLACE 会互相吞行（Adapter 层
        // 去重修好也救不回来）。加 type/playlistIndex/
        // extractAudioOverride 后各条独立；NULL 列在 SQLite 唯一
        // 索引中互不相等，普通任务仍靠 Adapter 应用层去重。
        Index(
            value = [
                "normalizedUrl",
                "engine",
                "type",
                "selectedFormatId",
                "playlistIndex",
                "extractAudioOverride",
            ],
            unique = true,
            name = "index_download_tasks_dedup",
        ),
        Index(value = ["status"], name = "index_download_tasks_status"),
        Index(value = ["groupId"], name = "index_download_tasks_groupId"),
        Index(value = ["parentTaskId"], name = "index_download_tasks_parentTaskId"),
        Index(value = ["cookieProfileId"], name = "index_download_tasks_cookieProfileId"),
        Index(value = ["createdAtMillis"], name = "index_download_tasks_createdAtMillis"),
    ],
)
data class DownloadTaskEntity(
    @PrimaryKey val id: String,
    val sourceUrl: String,
    val normalizedUrl: String,
    val engine: String,
    val type: String,
    val siteId: String?,
    val title: String?,
    val author: String?,
    val thumbnailUrl: String?,
    val postId: String?,
    val selectedFormatId: String?,
    val qualityLabel: String?,
    val status: String,
    val progress: Float,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val mediaItemCount: Int,
    val mediaItemIds: String,
    val retryCount: Int,
    val maxRetries: Int,
    val tempFilePath: String?,
    val outputPath: String?,
    val errorMessage: String?,
    val errorCode: String?,
    val groupId: String?,
    val parentTaskId: String?,
    val cookieProfileId: String?,
    val hasInfo: Boolean,
    val playlistIndex: Int?,
    // 第九轮每任务覆盖（改名/播放列表批量），DB v2 新增列。
    val customFileStem: String?,
    val outputTemplateOverride: String?,
    val videoResolutionCode: Int?,
    val audioQualityCode: Int?,
    val extractAudioOverride: Boolean?,
    val playlistSubdirOverride: Boolean?,
    // 第十轮定时/裁剪，DB v3 新增列。
    val scheduledAtMillis: Long?,
    val clipSections: String?,
    val clipPrecise: Boolean?,
    // 第十一轮字幕烧录，DB v4 新增列。
    val burnSubtitle: Boolean?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

/** `legacy_id_map` 的 Room 实体：`DownloadTask.id` ↔ Seal `Task.id` 双向映射。 */
@Entity(
    tableName = "legacy_id_map",
    indices = [Index(value = ["task_id"], unique = true, name = "index_legacy_id_map_task_id")],
)
data class LegacyIdMapEntity(
    @PrimaryKey @ColumnInfo(name = "seal_id") val sealId: String,
    @ColumnInfo(name = "task_id") val taskId: String,
)

/** `subscriptions` 的 Room 实体（第十一轮订阅源监控，DB v4 新增表）。 */
@Entity(
    tableName = "subscriptions",
    indices = [Index(value = ["normalizedUrl"], unique = true, name = "index_subscriptions_url")],
)
data class SubscriptionEntity(
    @PrimaryKey val id: String,
    /** 用户添加的原始链接（展示用）。 */
    val sourceUrl: String,
    /** 归一化链接（检查与去重用，唯一索引防重复添加同一源）。 */
    val normalizedUrl: String,
    /** 源名称（首次检查后回填频道/播放列表标题；未检查时为链接）。 */
    val title: String?,
    /** 下载类型：VIDEO / AUDIO / IMAGE（SubscriptionMode 名）。 */
    val mode: String,
    /** 检查间隔分钟：60 / 360 / 1440（SubscriptionPolicy 选项）。 */
    val intervalMinutes: Int,
    val enabled: Boolean,
    /** 仅 Wi-Fi（非计量网络）检查。 */
    val wifiOnly: Boolean,
    /** 首次添加下最新 N 条（0 = 只记录现状不回溯，默认）。 */
    val firstRunLatest: Int,
    /** 是否已完成首次检查（false 时下次检查走首次策略）。 */
    val firstRunDone: Boolean,
    /** 已见条目键（SubscriptionPolicy.encodeSeenKeys 编码，上限 500）。 */
    val seenKeys: String,
    val lastCheckAtMillis: Long,
    /** 最近一次检查结果文案（新入队数/无新内容/失败原因，已清洗）。 */
    val lastResult: String?,
    val consecutiveFailures: Int,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

// ------------------------------------------------------------------
// 映射：DownloadTask ↔ DownloadTaskEntity（字段一一对应，枚举存名）
// ------------------------------------------------------------------

fun DownloadTask.toEntity(): DownloadTaskEntity = DownloadTaskEntity(
    id = id,
    sourceUrl = sourceUrl,
    normalizedUrl = normalizedUrl,
    engine = engine.name,
    type = type.name,
    siteId = siteId,
    title = title,
    author = author,
    thumbnailUrl = thumbnailUrl,
    postId = postId,
    selectedFormatId = selectedFormatId,
    qualityLabel = qualityLabel,
    status = status.name,
    progress = progress,
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    mediaItemCount = mediaItemCount,
    mediaItemIds = RoomSchema.MediaItemIdsConverter.toJson(mediaItemIds),
    retryCount = retryCount,
    maxRetries = maxRetries,
    tempFilePath = tempFilePath,
    outputPath = outputPath,
    errorMessage = errorMessage,
    errorCode = errorCode,
    groupId = groupId,
    parentTaskId = parentTaskId,
    cookieProfileId = cookieProfileId,
    hasInfo = hasInfo,
    playlistIndex = playlistIndex,
    customFileStem = customFileStem,
    outputTemplateOverride = outputTemplateOverride,
    videoResolutionCode = videoResolutionCode,
    audioQualityCode = audioQualityCode,
    extractAudioOverride = extractAudioOverride,
    playlistSubdirOverride = playlistSubdirOverride,
    scheduledAtMillis = scheduledAtMillis,
    clipSections = clipSections,
    clipPrecise = clipPrecise,
    burnSubtitle = burnSubtitle,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
)

fun DownloadTaskEntity.toDownloadTask(): DownloadTask = DownloadTask(
    id = id,
    sourceUrl = sourceUrl,
    normalizedUrl = normalizedUrl,
    engine = EngineId.valueOf(engine),
    type = MediaKind.valueOf(type),
    siteId = siteId,
    title = title,
    author = author,
    thumbnailUrl = thumbnailUrl,
    postId = postId,
    selectedFormatId = selectedFormatId,
    qualityLabel = qualityLabel,
    status = TaskStatus.valueOf(status),
    progress = progress,
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    mediaItemCount = mediaItemCount,
    mediaItemIds = RoomSchema.MediaItemIdsConverter.fromJson(mediaItemIds),
    retryCount = retryCount,
    maxRetries = maxRetries,
    tempFilePath = tempFilePath,
    outputPath = outputPath,
    errorMessage = errorMessage,
    errorCode = errorCode,
    groupId = groupId,
    parentTaskId = parentTaskId,
    cookieProfileId = cookieProfileId,
    hasInfo = hasInfo,
    playlistIndex = playlistIndex,
    customFileStem = customFileStem,
    outputTemplateOverride = outputTemplateOverride,
    videoResolutionCode = videoResolutionCode,
    audioQualityCode = audioQualityCode,
    extractAudioOverride = extractAudioOverride,
    playlistSubdirOverride = playlistSubdirOverride,
    scheduledAtMillis = scheduledAtMillis,
    clipSections = clipSections,
    clipPrecise = clipPrecise,
    burnSubtitle = burnSubtitle,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
)

// ------------------------------------------------------------------
// TypeConverter（枚举存名；未知名必须报错，不得静默猜）
// ------------------------------------------------------------------

class TideDlConverters {
    @TypeConverter
    fun mediaItemIdsToJson(ids: List<String>): String =
        RoomSchema.MediaItemIdsConverter.toJson(ids)

    @TypeConverter
    fun mediaItemIdsFromJson(json: String): List<String> =
        RoomSchema.MediaItemIdsConverter.fromJson(json)

    @TypeConverter
    fun engineToString(engine: EngineId): String = engine.name

    @TypeConverter
    fun engineFromString(name: String): EngineId = EngineId.valueOf(name)

    @TypeConverter
    fun mediaKindToString(kind: MediaKind): String = kind.name

    @TypeConverter
    fun mediaKindFromString(name: String): MediaKind = MediaKind.valueOf(name)

    @TypeConverter
    fun taskStatusToString(status: TaskStatus): String = status.name

    @TypeConverter
    fun taskStatusFromString(name: String): TaskStatus = TaskStatus.valueOf(name)
}

// ------------------------------------------------------------------
// DAO
// ------------------------------------------------------------------

@Dao
interface TaskDao {
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    fun upsert(task: DownloadTaskEntity)

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    fun upsertAll(tasks: List<DownloadTaskEntity>)

    @Query("SELECT * FROM download_tasks WHERE id = :id")
    fun getById(id: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks ORDER BY createdAtMillis DESC")
    fun getAll(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAtMillis DESC")
    fun getByStatus(status: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE groupId = :groupId OR id = :groupId ORDER BY createdAtMillis DESC")
    fun getByGroupId(groupId: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status IN ('DOWNLOADING', 'QUEUED', 'PAUSED', 'FAILED') ORDER BY createdAtMillis DESC")
    fun getRecoverable(): List<DownloadTaskEntity>

    /**
     * 入队去重预查（M1_INTEGRATION §5）：同归一化 URL + 同引擎的非终态任务。
     * 不按 selectedFormatId 查（NULL 时 `= NULL` 恒为假）；不按 outputDir 查
     * （v1 无该字段，见 RoomSchema 预留列）。
     */
    @Query("SELECT * FROM download_tasks WHERE normalizedUrl = :normalizedUrl AND engine = :engine AND status NOT IN ('COMPLETED', 'CANCELLED') ORDER BY createdAtMillis DESC")
    fun findNonTerminalByUrl(normalizedUrl: String, engine: String): List<DownloadTaskEntity>

    /** 回滚守卫计数：Room 里未完成任务数（非 COMPLETED / CANCELLED）。 */
    @Query("SELECT COUNT(*) FROM download_tasks WHERE status NOT IN ('COMPLETED', 'CANCELLED')")
    fun countNonTerminal(): Int

    @Query("DELETE FROM download_tasks WHERE id = :id")
    fun deleteById(id: String): Int

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')")
    fun deleteTerminal(): Int
}

@Dao
interface LegacyIdDao {
    /** 普通 INSERT（ABORT）：冲突时抛 SQLiteConstraintException，调用方转 failure。 */
    @Insert
    fun insert(map: LegacyIdMapEntity)

    @Query("SELECT task_id FROM legacy_id_map WHERE seal_id = :sealId")
    fun getTaskId(sealId: String): String?

    @Query("SELECT seal_id FROM legacy_id_map WHERE task_id = :taskId")
    fun getSealId(taskId: String): String?

    @Query("DELETE FROM legacy_id_map WHERE seal_id = :sealId")
    fun deleteBySealId(sealId: String): Int

    @Query("DELETE FROM legacy_id_map WHERE task_id = :taskId")
    fun deleteByTaskId(taskId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM legacy_id_map WHERE task_id = :taskId)")
    fun containsTaskId(taskId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM legacy_id_map WHERE seal_id = :sealId)")
    fun containsSealId(sealId: String): Boolean

    @Query("SELECT COUNT(*) FROM legacy_id_map")
    fun count(): Int

    @Query("SELECT seal_id, task_id FROM legacy_id_map")
    fun getAll(): List<LegacyIdMapEntity>
}

@Dao
interface SubscriptionDao {
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    fun upsert(subscription: SubscriptionEntity)

    @Query("SELECT * FROM subscriptions ORDER BY createdAtMillis ASC")
    fun getAll(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE id = :id")
    fun getById(id: String): SubscriptionEntity?

    @Query("SELECT * FROM subscriptions WHERE normalizedUrl = :normalizedUrl")
    fun getByNormalizedUrl(normalizedUrl: String): SubscriptionEntity?

    @Query("DELETE FROM subscriptions WHERE id = :id")
    fun deleteById(id: String): Int
}

// ------------------------------------------------------------------
// 数据库
// ------------------------------------------------------------------

@Database(
    entities = [
        DownloadTaskEntity::class,
        LegacyIdMapEntity::class,
        SubscriptionEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(TideDlConverters::class)
abstract class TideDlDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun legacyIdDao(): LegacyIdDao
    abstract fun subscriptionDao(): SubscriptionDao
}

/**
 * v1 → v2（第九轮）：download_tasks 加每任务覆盖列
 * （改名主干/批量模板/高度/码率/类型/子目录），全部可空，
 * 旧任务读出为 null = 沿用全局偏好，行为不变。
 */
val TIDEDL_MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN customFileStem TEXT")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN outputTemplateOverride TEXT")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN videoResolutionCode INTEGER")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN audioQualityCode INTEGER")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN extractAudioOverride INTEGER")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN playlistSubdirOverride INTEGER")
    }
}

/**
 * v2 → v3（第十轮）：download_tasks 加定时/裁剪列
 * （scheduledAtMillis/clipSections/clipPrecise），全部可空，
 * 旧任务读出为 null = 立即下载、不裁剪，行为不变。
 */
val TIDEDL_MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN scheduledAtMillis INTEGER")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN clipSections TEXT")
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN clipPrecise INTEGER")
    }
}

/** 订阅表建表 SQL（迁移与新装建库共用口径；Room 新装按实体自动建）。 */
const val SUBSCRIPTIONS_CREATE_SQL: String =
    "CREATE TABLE IF NOT EXISTS `subscriptions` (" +
        "`id` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, " +
        "`normalizedUrl` TEXT NOT NULL, `title` TEXT, `mode` TEXT NOT NULL, " +
        "`intervalMinutes` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, " +
        "`wifiOnly` INTEGER NOT NULL, `firstRunLatest` INTEGER NOT NULL, " +
        "`firstRunDone` INTEGER NOT NULL, `seenKeys` TEXT NOT NULL, " +
        "`lastCheckAtMillis` INTEGER NOT NULL, `lastResult` TEXT, " +
        "`consecutiveFailures` INTEGER NOT NULL, " +
        "`createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, " +
        "PRIMARY KEY(`id`))"

const val SUBSCRIPTIONS_INDEX_SQL: String =
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_subscriptions_url` " +
        "ON `subscriptions` (`normalizedUrl`)"

/**
 * v3 → v4（第十一轮）：download_tasks 加字幕烧录列（可空，旧任务
 * 读出 null = 不烧录）+ 新建 subscriptions 订阅表。旧任务不丢。
 */
val TIDEDL_MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE download_tasks ADD COLUMN burnSubtitle INTEGER")
        db.execSQL(SUBSCRIPTIONS_CREATE_SQL)
        db.execSQL(SUBSCRIPTIONS_INDEX_SQL)
    }
}

/**
 * v4 → v5（alpha.14）：去重唯一索引扩维（见 DownloadTaskEntity
 * 索引注释）。只换索引、不动数据；新索引更宽松，旧数据必然满足。
 */
val TIDEDL_MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP INDEX IF EXISTS `index_download_tasks_dedup`")
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_download_tasks_dedup` " +
                "ON `download_tasks` (`normalizedUrl`, `engine`, `type`, " +
                "`selectedFormatId`, `playlistIndex`, `extractAudioOverride`)"
        )
    }
}

// ------------------------------------------------------------------
// TaskStore 的 Room 实现
// ------------------------------------------------------------------

/** `TaskStore` 的 Room 实现：同步 DAO 调用，调用方须在 IO 线程使用。 */
class RoomTaskStore(private val dao: TaskDao) : TaskStore {
    override fun upsert(task: DownloadTask) {
        dao.upsert(task.toEntity())
    }

    override fun upsertAll(tasks: List<DownloadTask>) {
        dao.upsertAll(tasks.map { it.toEntity() })
    }

    override fun getById(id: String): DownloadTask? = dao.getById(id)?.toDownloadTask()

    override fun getAll(): List<DownloadTask> = dao.getAll().map { it.toDownloadTask() }

    override fun getByStatus(status: TaskStatus): List<DownloadTask> =
        dao.getByStatus(status.name).map { it.toDownloadTask() }

    override fun getByGroupId(groupId: String): List<DownloadTask> =
        dao.getByGroupId(groupId).map { it.toDownloadTask() }

    override fun getRecoverable(): List<DownloadTask> =
        dao.getRecoverable().map { it.toDownloadTask() }

    override fun deleteById(id: String): Boolean = dao.deleteById(id) > 0

    override fun deleteTerminal(): Int = dao.deleteTerminal()
}

// ------------------------------------------------------------------
// TaskIdMap 的 Room 实现
// ------------------------------------------------------------------

/**
 * `TaskIdMap` 的 Room 实现：`legacy_id_map` 表。
 * 冲突语义与 [InMemoryTaskIdMap] 一致：先双向预查（幂等成功 / 冲突失败），
 * 再普通 INSERT；竞态下数据库约束仍会拦住，捕获异常转 `Result.failure`。
 */
class RoomTaskIdMap(private val dao: LegacyIdDao) : TaskIdMap {
    override fun register(taskId: String, sealId: String): Result<Unit> {
        if (!InMemoryTaskIdMap.isValidTaskId(taskId)) {
            return Result.failure(
                IllegalArgumentException("非法 taskId：必须以 \"task_\" 开头且长于该前缀，实际为 \"$taskId\""),
            )
        }
        if (!InMemoryTaskIdMap.isValidSealId(sealId)) {
            return Result.failure(
                IllegalArgumentException("非法 sealId：非空且不得以 \"task_\" 开头，实际为 \"$sealId\""),
            )
        }
        val existingSeal = dao.getSealId(taskId)
        if (existingSeal != null) {
            if (existingSeal == sealId) return Result.success(Unit) // 幂等
            return Result.failure(
                IllegalStateException("id 冲突：taskId \"$taskId\" 已绑定 sealId \"$existingSeal\"，拒绝覆盖为 \"$sealId\""),
            )
        }
        val existingTask = dao.getTaskId(sealId)
        if (existingTask != null) {
            if (existingTask == taskId) return Result.success(Unit) // 幂等（防御性）
            return Result.failure(
                IllegalStateException("id 冲突：sealId \"$sealId\" 已绑定 taskId \"$existingTask\"，拒绝覆盖为 \"$taskId\""),
            )
        }
        return runCatching { dao.insert(LegacyIdMapEntity(sealId = sealId, taskId = taskId)) }
            .map { Unit }
            .recoverCatching { e ->
                if (e is SQLiteConstraintException) {
                    throw IllegalStateException("id 冲突：写入映射表时约束失败（taskId=$taskId, sealId=$sealId），已有绑定保持不变", e)
                } else {
                    throw e
                }
            }
    }

    override fun lookupTaskId(sealId: String): String? = dao.getTaskId(sealId)

    override fun lookupSealId(taskId: String): String? = dao.getSealId(taskId)

    override fun removeByTaskId(taskId: String): Boolean = dao.deleteByTaskId(taskId) > 0

    override fun removeBySealId(sealId: String): Boolean = dao.deleteBySealId(sealId) > 0

    override fun containsTaskId(taskId: String): Boolean = dao.containsTaskId(taskId)

    override fun containsSealId(sealId: String): Boolean = dao.containsSealId(sealId)

    override fun size(): Int = dao.count()

    override fun allPairs(): List<Pair<String, String>> =
        dao.getAll().map { it.taskId to it.sealId }
}
