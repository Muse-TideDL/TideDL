package com.tidedl.core.queue

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/**
 * Room 建表设计规约测试（M1_INTEGRATION.md §3 准入条件 1、§5）。
 *
 * 只测“设计规约本身自洽”：version、表名、字段覆盖、主键/唯一约束、DAO SQL
 * 的关键 WHERE 条件、TypeConverter 往返。本机没有 Room 依赖，无法验证真实建库，
 * 真库的建库/升级测试见 RoomSchema.database.v1TestChecklist，留待构建恢复后跑。
 */
object RoomSchemaTest {

    /**
     * DownloadTask 的全部字段名（与 DownloadTask.kt 声明顺序一致）。
     * 手写清单，不是从被测代码反推：RoomSchema 少一列即失败。
     */
    private val downloadTaskFields: List<String> = listOf(
        "id", "sourceUrl", "normalizedUrl", "engine", "type",
        "siteId", "title", "author", "thumbnailUrl", "postId",
        "selectedFormatId", "qualityLabel", "status", "progress",
        "downloadedBytes", "totalBytes", "mediaItemCount", "mediaItemIds",
        "retryCount", "maxRetries", "tempFilePath", "outputPath",
        "errorMessage", "errorCode", "groupId", "parentTaskId",
        "cookieProfileId", "hasInfo", "playlistIndex", "createdAtMillis", "updatedAtMillis",
    )

    /** 每个字段期望的 SQLite 类型（枚举/字符串 → TEXT，Float → REAL，布尔/整数 → INTEGER）。 */
    private val expectedTypes: Map<String, String> = mapOf(
        "id" to "TEXT", "sourceUrl" to "TEXT", "normalizedUrl" to "TEXT",
        "engine" to "TEXT", "type" to "TEXT", "siteId" to "TEXT",
        "title" to "TEXT", "author" to "TEXT", "thumbnailUrl" to "TEXT",
        "postId" to "TEXT", "selectedFormatId" to "TEXT", "qualityLabel" to "TEXT",
        "status" to "TEXT", "progress" to "REAL", "downloadedBytes" to "INTEGER",
        "totalBytes" to "INTEGER", "mediaItemCount" to "INTEGER",
        "mediaItemIds" to "TEXT", "retryCount" to "INTEGER", "maxRetries" to "INTEGER",
        "tempFilePath" to "TEXT", "outputPath" to "TEXT", "errorMessage" to "TEXT",
        "errorCode" to "TEXT", "groupId" to "TEXT", "parentTaskId" to "TEXT",
        "cookieProfileId" to "TEXT", "hasInfo" to "INTEGER", "playlistIndex" to "INTEGER",
        "createdAtMillis" to "INTEGER",
        "updatedAtMillis" to "INTEGER",
    )

    fun runAll(): TestReport {
        val h = TestHarness("RoomSchemaTest")
        val db = RoomSchema.database
        val tasks = RoomSchema.downloadTasks
        val legacy = RoomSchema.legacyIdMap
        val dao = RoomSchema.TideDlDaoSql

        // ---- 库级：version 与实体表 ----
        h.eq("version == 1", 1, db.version)
        h.eq("实体表名", listOf("download_tasks", "legacy_id_map"), db.entities.map { it.tableName })
        h.check("downloaded_ids 不在 v1 建表（P1 预留）", db.entities.none { it.tableName == "downloaded_ids" })
        h.check("cookie_profiles 不在本库（Cookie 另库）", db.entities.none { it.tableName == "cookie_profiles" })
        h.check("reservedTables 提到 downloaded_ids", db.reservedTables.any { it.startsWith("downloaded_ids") })
        h.check("reservedTables 提到 cookie_profiles", db.reservedTables.any { it.startsWith("cookie_profiles") })

        // ---- download_tasks：覆盖 DownloadTask 全部字段 ----
        h.eq("download_tasks 列数 == DownloadTask 字段数", downloadTaskFields.size, tasks.columns.size)
        for (field in downloadTaskFields) {
            h.check("download_tasks 有列 $field", tasks.column(field) != null)
        }
        for ((field, type) in expectedTypes) {
            h.eq("列 $field 类型为 $type", type, tasks.column(field)?.sqliteType)
        }
        h.eq("主键为 id", listOf("id"), tasks.primaryKeyColumns)
        h.check("id 列不可空", tasks.column("id")?.nullable == false)
        h.check("mediaItemIds 列不可空（空列表存 '[]'）", tasks.column("mediaItemIds")?.nullable == false)
        h.check("可空列示例：siteId 可空", tasks.column("siteId")?.nullable == true)
        h.check("可空列示例：selectedFormatId 可空", tasks.column("selectedFormatId")?.nullable == true)
        h.check("outputDir 不在 v1 列里（字段未到位，不假装存在）", tasks.column("outputDir") == null)
        h.check("outputDir 在预留列里并标注了缺口", tasks.reservedColumns.any { it.name == "outputDir" && it.fieldName == null })

        // ---- download_tasks：索引 ----
        val dedup = tasks.uniqueIndices.firstOrNull { it.name == "index_download_tasks_dedup" }
        h.check("去重唯一索引存在", dedup != null)
        h.eq("去重唯一索引列", listOf("normalizedUrl", "engine", "selectedFormatId"), dedup?.columns)
        h.check("去重索引是唯一索引", dedup?.unique == true)
        h.check("去重索引写清 NULL 语义缺口", dedup?.purpose?.contains("NULL") == true)
        for (col in listOf("groupId", "parentTaskId", "cookieProfileId", "status", "createdAtMillis")) {
            h.check("有索引：$col", tasks.allIndices().any { it.columns == listOf(col) })
        }

        // ---- legacy_id_map：两列约束 ----
        h.eq("legacy_id_map 列", listOf("seal_id", "task_id"), legacy.columnNames())
        h.eq("legacy_id_map 主键为 seal_id", listOf("seal_id"), legacy.primaryKeyColumns)
        h.check("seal_id 不可空", legacy.column("seal_id")?.nullable == false)
        h.check("task_id 不可空", legacy.column("task_id")?.nullable == false)
        val taskIdUnique = legacy.uniqueIndices.firstOrNull { it.columns == listOf("task_id") }
        h.check("task_id 有唯一索引", taskIdUnique?.unique == true)
        h.check("legacy_id_map 无重复同列索引", legacy.allIndices().count { it.columns == listOf("task_id") } == 1)

        // ---- DAO SQL：关键 WHERE 条件 ----
        h.check("upsert 是 INSERT OR REPLACE", dao.upsertSql.startsWith("INSERT OR REPLACE INTO download_tasks"))
        h.check("getById 按 id 查", dao.getByIdSql.contains("WHERE id = :id"))
        h.check("getAll 按创建时间倒序", dao.getAllSql.contains("ORDER BY createdAtMillis DESC"))
        h.check("getByStatus 按 status 查", dao.getByStatusSql.contains("WHERE status = :status"))
        h.check("getByGroupId 含 OR id = :groupId（自身 id 作组 ID 的语义）", dao.getByGroupIdSql.contains("groupId = :groupId OR id = :groupId"))
        for (status in listOf("DOWNLOADING", "QUEUED", "PAUSED", "FAILED")) {
            h.check("getRecoverable 含 $status", dao.getRecoverableSql.contains("'$status'"))
        }
        h.check("getRecoverable 不含终态 COMPLETED", !dao.getRecoverableSql.contains("COMPLETED"))
        h.check("getRecoverable 不含终态 CANCELLED", !dao.getRecoverableSql.contains("CANCELLED"))
        h.check("deleteById 按 id 删", dao.deleteByIdSql.contains("DELETE FROM download_tasks WHERE id = :id"))
        h.check("deleteTerminal 含 COMPLETED", dao.deleteTerminalSql.contains("'COMPLETED'"))
        h.check("deleteTerminal 含 CANCELLED", dao.deleteTerminalSql.contains("'CANCELLED'"))
        h.check("deleteTerminal 不碰非终态 QUEUED", !dao.deleteTerminalSql.contains("QUEUED"))
        h.check("legacy upsert 是普通 INSERT（ABORT，不用 REPLACE）", dao.legacyUpsertSql.startsWith("INSERT INTO legacy_id_map") && !dao.legacyUpsertSql.contains("OR REPLACE"))
        h.check("legacy 按 seal_id 查 task_id", dao.legacyGetTaskIdSql.contains("WHERE seal_id = :sealId"))
        h.check("legacy 按 task_id 查 seal_id", dao.legacyGetSealIdSql.contains("WHERE task_id = :taskId"))
        h.check("legacy 按 seal_id 删", dao.legacyDeleteBySealIdSql.contains("WHERE seal_id = :sealId"))
        h.check("legacy 按 task_id 删", dao.legacyDeleteByTaskIdSql.contains("WHERE task_id = :taskId"))
        h.check("入队去重预查：同 URL + 同引擎 + 非终态", dao.findNonTerminalByUrlSql.contains("normalizedUrl = :normalizedUrl") && dao.findNonTerminalByUrlSql.contains("engine = :engine") && dao.findNonTerminalByUrlSql.contains("NOT IN ('COMPLETED', 'CANCELLED')"))
        h.check("入队去重预查不按 selectedFormatId 查（NULL 语义）", !dao.findNonTerminalByUrlSql.contains("selectedFormatId"))
        h.check("回滚守卫计数：非终态任务数", dao.countNonTerminalSql.contains("COUNT(*)") && dao.countNonTerminalSql.contains("NOT IN ('COMPLETED', 'CANCELLED')"))
        h.check("hasInfo 列不可空（默认 0）", tasks.column("hasInfo")?.nullable == false)
        h.check("playlistIndex 列可空（仅 PLAYLIST 任务有值）", tasks.column("playlistIndex")?.nullable == true)
        h.check("upsert SQL 含 playlistIndex 列", dao.upsertSql.contains("playlistIndex"))

        // ---- 迁移方案 ----
        h.check("迁移方案：v1 无迁移", RoomSchema.migrationPlan.contains("v1 全新库，无迁移"))
        h.check("迁移方案：v2+ 可空列走 AutoMigration", RoomSchema.migrationPlan.contains("AutoMigration"))
        h.check("迁移方案：改主键须手写 Migration", RoomSchema.migrationPlan.contains("手写 Migration"))
        h.check("v1 测试清单非空且含升级测试留待构建恢复后跑", db.v1TestChecklist.any { it.contains("升级测试") && it.contains("本机未验证") })

        // ---- TypeConverter 往返：List<String> → String → List<String> ----
        val conv = RoomSchema.MediaItemIdsConverter
        h.eq("空列表往返", emptyList<String>(), conv.fromJson(conv.toJson(emptyList())))
        h.eq("普通列表往返", listOf("a", "b", "c"), conv.fromJson(conv.toJson(listOf("a", "b", "c"))))
        h.eq("含逗号的 id 往返（不用逗号拼接的原因）", listOf("a,b", "c"), conv.fromJson(conv.toJson(listOf("a,b", "c"))))
        h.eq("空串元素往返", listOf("", "x", ""), conv.fromJson(conv.toJson(listOf("", "x", ""))))
        h.eq("含引号/反斜杠的 id 往返", listOf("x\"y", "p\\q"), conv.fromJson(conv.toJson(listOf("x\"y", "p\\q"))))
        h.eq("空列表存为 []", "[]", conv.toJson(emptyList()))
        h.check("含逗号的 id 不被切开", conv.toJson(listOf("a,b")).contains("\"a,b\""))
        h.eq("非法输入返回空列表不抛异常", emptyList<String>(), conv.fromJson("not json"))

        return h.report()
    }
}
