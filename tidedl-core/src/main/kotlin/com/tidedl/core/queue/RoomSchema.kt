package com.tidedl.core.queue

/**
 * Room 建表设计规约（M1_INTEGRATION.md §3 准入条件 1、§5）。
 *
 * 本文件是“建表设计规约”，不是 Room 代码：纯 Kotlin 标准库，零 Room 依赖、
 * 零 Android 依赖。所有 Room 注解的落地点都以注释标明，到时逐行搬过去：
 * - `@Entity(tableName = …)` → [TableSpec.tableName]；
 * - `@PrimaryKey` → [TableSpec.primaryKeyColumns]；
 * - `@ColumnInfo(name = …)` → [ColumnSpec.name]；
 * - `@Index(…, unique = …)` → [IndexSpec]；
 * - `@Database(entities = …, version = …)` → [TideDlDatabaseSpec]；
 * - `@Dao` / `@Insert` / `@Query` / `@Delete` → [TideDlDaoSpec] 的每个方法。
 *
 * 未验证声明：本机没有 Room 依赖，无法验证真实建库；[TideDlDatabaseSpec.v1TestChecklist]
 * 里的建库/升级测试留待构建恢复后在有 Room 的机器上跑。本文件只保证设计本身
 * 自洽、可逐项核对（见 RoomSchemaTest）。
 *
 * 与上游的关系（只读参考，未复制源码）：
 * - 上游 Seal 的 `AppDatabase` 是 version 5、4 张实体表
 *   （DownloadedVideoInfo / CommandTemplate / CookieProfile / OptionShortcut）。
 *   `TideDlDatabase` 必须独立新建，绝不并入 `AppDatabase`（并进去会把两个库的
 *   迁移历史混在一起，M0_INVENTORY R4 / M1_INTEGRATION §3、§5 已定）。
 * - Cookie 另库：Cookie 档案（cookie_profiles）不在本库建表。
 *   注意：`CookieStore.kt` 文件头 TODO 第 3 条曾写“与任务表同库”，
 *   本规约按本次任务要求改为“Cookie 另库”——Cookie 表与任务表分属两个
 *   RoomDatabase，互不共享迁移历史；CookieStore 的 TODO 须在落地时同步改写，
 *   本文件不改它。Cookie 档案的加密存储仍由 CookieVault / CryptoProvider 负责，
 *   download_tasks 只存 `cookieProfileId`（外键式引用，不存任何 Cookie 内容）。
 * - `downloaded_ids` 归档表（M1_INTEGRATION §5、TaskStore.kt TODO 第 4 条）是 P1，
 *   不在 v1 建表，见 [TideDlDatabaseSpec.reservedTables]。
 */
object RoomSchema {

    // ------------------------------------------------------------------
    // 通用结构
    // ------------------------------------------------------------------

    /** 一列。`sqliteType` 只取 TEXT / REAL / INTEGER 三种，与字段类型一一对应。 */
    data class ColumnSpec(
        /** 列名：与 DownloadTask 字段名完全一致（DownloadTask.kt：“字段名即列名”）。 */
        val name: String,
        /** SQLite 类型：TEXT / REAL / INTEGER。 */
        val sqliteType: String,
        /** 是否可空。不可空列在 Room 落地时加 `NOT NULL`；可空列对应 Kotlin 可空类型。 */
        val nullable: Boolean,
        /** 建表默认值（SQL 片段，如 `0` / `''`），null = 无默认值。 */
        val defaultValue: String? = null,
        /** 对应的 DownloadTask 字段名；预留列填 null 并在 [notes] 写明来源。 */
        val fieldName: String? = null,
        /** 落地说明：TypeConverter、枚举存法、备注等。 */
        val notes: String = "",
    )

    /** 一个索引。`purpose` 写清它服务哪条查询，免得日后被当成无用索引删掉。 */
    data class IndexSpec(
        val name: String,
        val columns: List<String>,
        /** true = 唯一索引（同时是约束）；false = 普通查询索引。 */
        val unique: Boolean,
        val purpose: String,
    )

    /** 一张表。`reservedColumns` 是已定名、但 v1 不建的列（字段未到位的缺口）。 */
    data class TableSpec(
        /** Room 落地：`@Entity(tableName = "…")`。 */
        val tableName: String,
        val columns: List<ColumnSpec>,
        /** Room 落地：`@PrimaryKey`（复合主键时列多项）。 */
        val primaryKeyColumns: List<String>,
        /** 唯一约束：除主键外的 UNIQUE（Room 落地：`@Entity(indices = …)` 的 unique 项）。 */
        val uniqueIndices: List<IndexSpec>,
        /** 普通查询索引（Room 落地：`@Index("…")`）。 */
        val indices: List<IndexSpec>,
        /** 已定名但 v1 不建的列：字段未到位，见各列 notes。 */
        val reservedColumns: List<ColumnSpec> = emptyList(),
    ) {
        fun columnNames(): List<String> = columns.map { it.name }
        fun column(name: String): ColumnSpec? = columns.firstOrNull { it.name == name }
        fun allIndices(): List<IndexSpec> = uniqueIndices + indices
    }

    // ------------------------------------------------------------------
    // 库规约
    // ------------------------------------------------------------------

    /**
     * TideDlDatabase 规约。Room 落地：
     * ```
     * @Database(
     *     entities = [DownloadTask::class, LegacyIdMap::class],
     *     version = 1,
     *     exportSchema = true,
     * )
     * abstract class TideDlDatabase : RoomDatabase() {
     *     abstract fun taskDao(): TaskDao
     *     abstract fun legacyIdDao(): LegacyIdDao
     * }
     * ```
     * 注意 entities 里是 Room 实体类（DownloadTask 加 `@Entity` 后的形态、
     * LegacyIdMap 实体），不是本文件的规约结构；本文件只定死它们的表结构。
     */
    data class TideDlDatabaseSpec(
        /** version 从 1 起（M1_INTEGRATION §3）；独立库，不继承 AppDatabase 的 v5。 */
        val version: Int,
        val entities: List<TableSpec>,
        /** 明确不在 v1 建表的预留表名及原因（P1 或待字段到位）。 */
        val reservedTables: List<String>,
        /** v1 建库测试清单（见 [migrationPlan]；本机未验证）。 */
        val v1TestChecklist: List<String>,
    )

    // ------------------------------------------------------------------
    // download_tasks：DownloadTask 的每一字段都必须有一列
    // ------------------------------------------------------------------

    /**
     * download_tasks 表规约。Room 落地：DownloadTask 加
     * `@Entity(tableName = "download_tasks", indices = […])`，[id] 加 `@PrimaryKey`。
     *
     * 字段→列映射（共 31 列，与 DownloadTask.kt 的 31 个构造参数一一对应，
     * 顺序与数据类声明顺序一致；核对见 RoomSchemaTest）：
     * - 枚举存 TEXT 存枚举名：[engine]（EngineId：YTDLP / GALLERYDL / NATIVE_IMAGE）、
     *   [type]（MediaKind：VIDEO / AUDIO / GALLERY / MIXED_POST / PLAYLIST）、
     *   [status]（TaskStatus 6 态）、[errorCode]（ErrorCode 名）。
     *   存枚举名不用序号：枚举增删字段会打乱序号，名是稳定的；读回时用 `valueOf`，
     *   遇到未知名必须报错，不得静默猜一个最接近的值（M1_INTEGRATION §7 第 5 条）。
     * - 浮点存 REAL：[progress] 为 Float，SQLite REAL 存 Double，读回转 Float，
     *   精度损失在进度显示上可接受（0.0~1.0）。
     * - 时间/字节数存 INTEGER（LONG）：[downloadedBytes]、[totalBytes]、
     *   [createdAtMillis]、[updatedAtMillis]。
     * - 布尔存 INTEGER（0/1）：[hasInfo]（ReadyWithInfo 的“已有信息”标记）。
     * - [mediaItemIds] 是 `List<String>`，SQLite 没有数组列，走 TypeConverter
     *   存 JSON 字符串（TEXT），见 [MediaItemIdsConverter]。
     * - `cookieProfileId` 只存档案 ID（TEXT），不存 Cookie 内容；Cookie 另库。
     */
    val downloadTasks: TableSpec = TableSpec(
        tableName = "download_tasks",
        primaryKeyColumns = listOf("id"),
        columns = listOf(
            ColumnSpec("id", "TEXT", nullable = false, fieldName = "id", notes = "@PrimaryKey。DownloadTask.generateId() 生成，task_<millis>_<counter>_<随机>。"),
            ColumnSpec("sourceUrl", "TEXT", nullable = false, fieldName = "sourceUrl", notes = "用户粘贴的原始链接（归一化前原样），供展示与去重判断。"),
            ColumnSpec("normalizedUrl", "TEXT", nullable = false, fieldName = "normalizedUrl", notes = "归一化后的链接（LinkRouter 输出），供引擎执行；去重唯一索引的一列。"),
            ColumnSpec("engine", "TEXT", nullable = false, fieldName = "engine", notes = "EngineId 枚举名：YTDLP / GALLERYDL / NATIVE_IMAGE。"),
            ColumnSpec("type", "TEXT", nullable = false, fieldName = "type", notes = "MediaKind 枚举名：VIDEO / AUDIO / GALLERY / MIXED_POST / PLAYLIST。"),
            ColumnSpec("siteId", "TEXT", nullable = true, fieldName = "siteId", notes = "站点 ID，如 \"youtube\"；未知站为 null。"),
            ColumnSpec("title", "TEXT", nullable = true, fieldName = "title"),
            ColumnSpec("author", "TEXT", nullable = true, fieldName = "author"),
            ColumnSpec("thumbnailUrl", "TEXT", nullable = true, fieldName = "thumbnailUrl", notes = "封面 URL，仅展示用。"),
            ColumnSpec("postId", "TEXT", nullable = true, fieldName = "postId", notes = "帖子/视频 ID（如 BV 号），用于归档去重与图集目录名。"),
            ColumnSpec("selectedFormatId", "TEXT", nullable = true, fieldName = "selectedFormatId", notes = "选中的格式 ID（如 \"137+140\"）；null = 引擎默认最佳。去重唯一索引的一列。"),
            ColumnSpec("qualityLabel", "TEXT", nullable = true, fieldName = "qualityLabel", notes = "画质标签（如 \"1080p\"），供命名模板 {quality}。"),
            ColumnSpec("status", "TEXT", nullable = false, fieldName = "status", notes = "TaskStatus 枚举名，6 态：QUEUED / DOWNLOADING / PAUSED / FAILED / COMPLETED / CANCELLED。"),
            ColumnSpec("progress", "REAL", nullable = false, defaultValue = "0", fieldName = "progress", notes = "0.0~1.0；Float 存 REAL。"),
            ColumnSpec("downloadedBytes", "INTEGER", nullable = false, defaultValue = "0", fieldName = "downloadedBytes"),
            ColumnSpec("totalBytes", "INTEGER", nullable = true, fieldName = "totalBytes", notes = "预估总大小；null = 未知。"),
            ColumnSpec("mediaItemCount", "INTEGER", nullable = false, defaultValue = "1", fieldName = "mediaItemCount", notes = "已选媒体项数；单视频为 1。"),
            ColumnSpec("mediaItemIds", "TEXT", nullable = false, defaultValue = "'[]'", fieldName = "mediaItemIds", notes = "List<String> 经 MediaItemIdsConverter 存 JSON 字符串（TEXT），不是逗号拼接，见 MediaItemIdsConverter。"),
            ColumnSpec("retryCount", "INTEGER", nullable = false, defaultValue = "0", fieldName = "retryCount"),
            ColumnSpec("maxRetries", "INTEGER", nullable = false, defaultValue = "3", fieldName = "maxRetries"),
            ColumnSpec("tempFilePath", "TEXT", nullable = true, fieldName = "tempFilePath", notes = "断点信息：引擎临时文件路径（yt-dlp 的 .part）。"),
            ColumnSpec("outputPath", "TEXT", nullable = true, fieldName = "outputPath", notes = "完成后的最终文件路径（图集任务为目录路径）；完成前为 null。注意：这是“最终文件/目录路径”，不是去重键里的“目标目录”，两者不要混淆。"),
            ColumnSpec("errorMessage", "TEXT", nullable = true, fieldName = "errorMessage", notes = "失败原因（人类可读）。"),
            ColumnSpec("errorCode", "TEXT", nullable = true, fieldName = "errorCode", notes = "EngineError.code 的名字（ErrorCode 枚举名）。"),
            ColumnSpec("groupId", "TEXT", nullable = true, fieldName = "groupId", notes = "混合帖子拆分的组 ID；非子任务为 null。建索引（按组查）。"),
            ColumnSpec("parentTaskId", "TEXT", nullable = true, fieldName = "parentTaskId", notes = "子任务指回父任务的 id；非子任务为 null。建索引（查子任务）。"),
            ColumnSpec("cookieProfileId", "TEXT", nullable = true, fieldName = "cookieProfileId", notes = "Cookie 档案 ID（按站点隔离）；无登录内容为 null。建索引（按档案查任务）。只存 ID，不存 Cookie 内容；Cookie 另库。"),
            ColumnSpec("hasInfo", "INTEGER", nullable = false, defaultValue = "0", fieldName = "hasInfo", notes = "是否有探查信息（ReadyWithInfo 的“已有信息”标记，M1_INTEGRATION §4 缺口 2）：1 = 已探查可直接下载，0 = 须重跑 fetchInfo。仅迁移/恢复 ReadyWithInfo 任务时置 1。"),
            ColumnSpec("playlistIndex", "INTEGER", nullable = true, fieldName = "playlistIndex", notes = "播放列表条目在原列表中的索引（Task.TypeInfo.Playlist 的 index）；仅 PLAYLIST 任务有值。恢复/重启时据此重建 Seal Task。"),
            ColumnSpec("createdAtMillis", "INTEGER", nullable = false, fieldName = "createdAtMillis", notes = "创建时间毫秒；getAll 按它倒序。"),
            ColumnSpec("updatedAtMillis", "INTEGER", nullable = false, fieldName = "updatedAtMillis", notes = "最后更新毫秒；每次 upsert 由调用方刷新。"),
        ),
        uniqueIndices = listOf(
            IndexSpec(
                name = "index_download_tasks_dedup",
                columns = listOf("normalizedUrl", "engine", "selectedFormatId"),
                unique = true,
                purpose = "业务去重键（M1_INTEGRATION §5）：同一归一化 URL + 同一引擎 + 同一格式选择，" +
                    "只能有一行非终态任务。入队时命中即返回既有任务、不新建。" +
                    "SQLite 语义缺口：UNIQUE 索引里 NULL 互不相等，所以 selectedFormatId 为 NULL 的" +
                    "两行不会冲突——NULL 格式选择（引擎默认最佳）的重复入队仍须靠入队时" +
                    "“查 Room 中同 URL 的非终态任务”的应用层去重兜底，不得只靠本索引。",
            ),
        ),
        indices = listOf(
            IndexSpec("index_download_tasks_status", listOf("status"), unique = false, purpose = "getByStatus / getRecoverable 按状态查。"),
            IndexSpec("index_download_tasks_groupId", listOf("groupId"), unique = false, purpose = "getByGroupId：混合帖子子任务按组查。"),
            IndexSpec("index_download_tasks_parentTaskId", listOf("parentTaskId"), unique = false, purpose = "按父任务查子任务。"),
            IndexSpec("index_download_tasks_cookieProfileId", listOf("cookieProfileId"), unique = false, purpose = "按 Cookie 档案查任务（档案删除/退出登录时定位受影响任务）。"),
            IndexSpec("index_download_tasks_createdAtMillis", listOf("createdAtMillis"), unique = false, purpose = "getAll 按创建时间倒序。"),
        ),
        reservedColumns = listOf(
            ColumnSpec(
                name = "outputDir",
                sqliteType = "TEXT",
                nullable = true,
                fieldName = null,
                notes = "预留列，v1 不建表。缺口：M1_INTEGRATION §5 要求的去重键是" +
                    "“归一化 URL + 引擎 + 格式选择 + 目标目录”，但 DownloadTask 今天没有" +
                    "目标目录字段（只有 outputPath = 完成后的最终文件/目录路径，不是入队时" +
                    "的目标目录）。Room 落地时随 DownloadTask 一并补字段（加 outputDir 字段，" +
                    "TEXT 可空），再把去重唯一索引扩展为 (normalizedUrl, engine, selectedFormatId, outputDir)。" +
                    "在此之前不要假装字段已存在，也不要把 outputPath 当作目标目录写进索引。",
            ),
        ),
    )

    // ------------------------------------------------------------------
    // legacy_id_map：DownloadTask.id ↔ Seal Task.id 双向映射（条件 3）
    // ------------------------------------------------------------------

    /**
     * legacy_id_map 表规约。Room 落地：新建 `LegacyIdMap` 实体
     * `@Entity(tableName = "legacy_id_map")`，[sealId] 加 `@PrimaryKey`，
     * [taskId] 加 `@ColumnInfo` + 唯一索引。
     *
     * 对应关系（M1_INTEGRATION §5，准入条件 3）：
     * - 本表就是条件 3 要求的“DownloadTask.id ↔ Seal Task.id 双向映射表”；
     *   两套 id 在语法上天然不重叠（Seal id 以 URL 开头，新 id 以 `task_` 开头），
     *   映射表是唯一的事实来源，不得靠前缀猜测对应关系。
     * - `TaskIdMap` 接口在 tidedl-core 的 `TaskIdMap.kt`（71 项测试已覆盖）；
     *   Room 实现按 [TideDlDaoSpec] 的 legacy_id_map 方法实现，替换内存实现。
     *   注意：`legacyUpsertSql` 是**普通 INSERT（冲突策略 ABORT）**，不是
     *   `INSERT OR REPLACE`——REPLACE 会在冲突时静默覆盖已有绑定，违反
     *   `TaskIdMap`“冲突拒绝覆盖”的语义；Room 实现须捕获约束异常转
     *   `Result.failure`（见 TaskIdMap.kt 文件头）。
     * - 用途：取消路径（UI 按 DownloadTask.id 取消 → 查表得 Seal Task.id →
     *   `DownloaderV2.cancel` → `destroyProcessById`）；旧任务迁移
     *   （MMKV TASK_LIST 的旧 Seal id 写入本表，新 task_… id 写入 download_tasks）。
     * - 生命周期：任务删（deleteById）时对应映射行一并删；映射行不得比任务活得久，
     *   否则取消会指到已不存在的任务。
     */
    val legacyIdMap: TableSpec = TableSpec(
        tableName = "legacy_id_map",
        primaryKeyColumns = listOf("seal_id"),
        columns = listOf(
            ColumnSpec("seal_id", "TEXT", nullable = false, fieldName = "sealId", notes = "@PrimaryKey。Seal 侧确定性 id：url + \"_\" + type.id + \"_\" + preferences.hashCode()。"),
            ColumnSpec("task_id", "TEXT", nullable = false, fieldName = "taskId", notes = "DownloadTask.id（task_…）。UNIQUE + NOT NULL：一个任务最多对应一个 Seal id，反向也唯一。"),
        ),
        uniqueIndices = listOf(
            IndexSpec("index_legacy_id_map_task_id", listOf("task_id"), unique = true, purpose = "反向唯一：task_id → seal_id 一对一；支撑按 DownloadTask.id 查 Seal id（取消路径）。唯一索引本身即可服务按 task_id 的查询，不另建同列普通索引。"),
        ),
        indices = emptyList(),
    )

    // ------------------------------------------------------------------
    // 库规约实例
    // ------------------------------------------------------------------

    val database: TideDlDatabaseSpec = TideDlDatabaseSpec(
        version = 1,
        entities = listOf(downloadTasks, legacyIdMap),
        reservedTables = listOf(
            "downloaded_ids（P1 预留，不在 v1 建表：站点 + 帖子 ID → 已下载，" +
                "供播放列表/作者主页“跳过已下载”用；TaskStore.kt TODO 第 4 条）",
            "cookie_profiles（Cookie 另库，不并入本库；见文件头说明）",
        ),
        v1TestChecklist = listOf(
            "建库成功：RoomDatabase 实例可创建，version == 1，两张实体表存在。",
            "插/查/删：download_tasks 插一行 → getById 查回字段全等 → deleteById 删后查不到；legacy_id_map 双向查都命中。",
            "唯一索引冲突：同 (normalizedUrl, engine, selectedFormatId) 插第二行必须失败（或被 REPLACE 覆盖，取决于落地选的冲突策略）；selectedFormatId 为 NULL 的两行不冲突是 SQLite 语义，须由应用层去重兜底（见去重索引 purpose）。",
            "DAO 查询：getByStatus / getByGroupId / getRecoverable / deleteTerminal 各自返回符合 WHERE 条件的行，不多不少。",
            "TypeConverter 往返：mediaItemIds 含逗号/空串/引号元素的列表存取后完全一致（本机纯 Kotlin 断言已覆盖，见 RoomSchemaTest；真库读写留待构建恢复后跑）。",
            "升级测试：留待构建恢复后跑——本机未验证（无 Room 依赖，无法建真实库）。v1 是全新库，无迁移；v2+ 走 AutoMigration，见 migrationPlan。",
        ),
    )

    // ------------------------------------------------------------------
    // 迁移方案
    // ------------------------------------------------------------------

    /**
     * 迁移方案（Room 落地：`@Database(autoMigrations = […])`，参考上游 AppDatabase v1→v5 的写法）。
     *
     * - v1：全新库，无迁移。首次安装即建两张表；不存在“从 AppDatabase v5 升级”的说法，
     *   TideDlDatabase 与 AppDatabase 是两个独立的库文件，各自 version 从 1 / 5 起算。
     * - v2+：字段新增可空列可走 AutoMigration（`AutoMigration(from = 1, to = 2)`，
     *   须同时提供 schema JSON，`exportSchema = true`）。
     *   典型 v2 候选：DownloadTask 补 `outputDir` 字段（TEXT 可空）+ 去重索引扩展为
     *   (normalizedUrl, engine, selectedFormatId, outputDir)——索引变更不在 AutoMigration
     *   的自动处理范围内，须手写 Migration 或随字段新增一起评估。
     * - 改主键 / 删列 / 改列类型 / 改非空约束：AutoMigration 覆盖不了，必须手写
     *   `Migration(from, to)`（建新表 → 导数据 → 删旧表 → 改名），并写迁移测试。
     * - 禁止事项：禁止在升级时静默丢任务行；禁止把 `download_tasks` 与上游
     *   `DownloadedVideoInfo`（已完成历史）合并成一张表——两者归属不同（进行中任务 vs 历史）。
     */
    val migrationPlan: String =
        "v1 全新库，无迁移；" +
            "v2+ 新增可空列走 AutoMigration；" +
            "改主键/删列/改类型/改非空须手写 Migration；" +
            "升级测试留待构建恢复后跑，本机未验证。"

    // ------------------------------------------------------------------
    // TypeConverter：mediaItemIds List<String> ↔ JSON 字符串
    // ------------------------------------------------------------------

    /**
     * mediaItemIds 的 TypeConverter（纯 Kotlin，无依赖）。
     * Room 落地：在 `TideDlDatabase` 或 DAO 所在类上加 `@TypeConverters(MediaItemIdsConverter::class)`，
     * 下面两个方法各加 `@TypeConverter`。
     *
     * 为什么用 JSON 字符串，不用逗号拼接：
     * mediaItemIds 是 probe 的 MediaItem.id 列表，id 是外部输入，可能含逗号
     * （如 `"a,b"`）。逗号拼接存 `"a,b,c"` 再按逗号切，会把一个 id 切成两个，
     * 存取不再可逆；JSON 数组把每个元素当字符串整体转义，含逗号/引号/反斜杠/
     * 空串的元素都能原样往返。本实现只处理字符串数组，不做通用 JSON 解析。
     */
    object MediaItemIdsConverter {
        /** List<String> → JSON 数组字符串，如 `["a,b","","x\"y"]`；空列表 → `[]`。 */
        fun toJson(ids: List<String>): String {
            val sb = StringBuilder(ids.size * 8 + 2)
            sb.append('[')
            for ((i, id) in ids.withIndex()) {
                if (i > 0) sb.append(',')
                sb.append('"')
                for (ch in id) {
                    when (ch) {
                        '"' -> sb.append("\\\"")
                        '\\' -> sb.append("\\\\")
                        '\n' -> sb.append("\\n")
                        '\r' -> sb.append("\\r")
                        '\t' -> sb.append("\\t")
                        else -> {
                            if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
                        }
                    }
                }
                sb.append('"')
            }
            sb.append(']')
            return sb.toString()
        }

        /** JSON 数组字符串 → List<String>。非法输入返回空列表，不抛异常（读旧脏数据不崩库）。 */
        fun fromJson(json: String): List<String> {
            val s = json.trim()
            if (!s.startsWith("[") || !s.endsWith("]")) return emptyList()
            val body = s.substring(1, s.length - 1)
            if (body.isBlank()) return emptyList()
            val out = mutableListOf<String>()
            var i = 0
            while (i < body.length) {
                while (i < body.length && (body[i] == ' ' || body[i] == ',')) i++
                if (i >= body.length) break
                if (body[i] != '"') return emptyList()
                i++
                val sb = StringBuilder()
                var closed = false
                while (i < body.length) {
                    val ch = body[i]
                    if (ch == '\\' && i + 1 < body.length) {
                        when (val e = body[i + 1]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 5 < body.length) {
                                    val hex = body.substring(i + 2, i + 6)
                                    val code = hex.toIntOrNull(16) ?: return emptyList()
                                    sb.append(code.toChar())
                                    i += 4
                                } else return emptyList()
                            }
                            else -> return emptyList()
                        }
                        i += 2
                    } else if (ch == '"') {
                        closed = true
                        i++
                        break
                    } else {
                        sb.append(ch)
                        i++
                    }
                }
                if (!closed) return emptyList()
                out.add(sb.toString())
            }
            return out
        }
    }

    // ------------------------------------------------------------------
    // DAO 规约：TaskStore 每个方法 → SQL（纯 Kotlin 接口，@Dao 落地时逐方法加注解）
    // ------------------------------------------------------------------

    /**
     * DAO 规约。Room 落地：新建 `TaskDao`（`@Dao`），把下面每个方法原样搬过去：
     * - `upsert` / `upsertAll` → `@Insert(onConflict = OnConflictStrategy.REPLACE)`；
     * - 其余查询/删除 → `@Query("…")`，SQL 即下面的字符串常量；
     * - `legacy_id_map` 的方法 → 新建 `LegacyIdDao`（`@Dao`），同理。
     *
     * SQL 里的表名/列名与 [TableSpec] 一致；`:param` 是 Room 命名参数占位符。
     * 注意：`getByGroupId` 的 `OR id = :groupId` 是刻意保留的语义——
     * InMemoryTaskStore 里非子任务用自身 id 作组 ID，Room 实现必须与之一致，
     * 否则混合帖子在任务页的折叠显示会丢行。
     */
    interface TideDlDaoSpec {
        // -- download_tasks：TaskStore 的每个方法各一条 SQL --
        val upsertSql: String
        val upsertAllSql: String
        val getByIdSql: String
        val getAllSql: String
        val getByStatusSql: String
        val getByGroupIdSql: String
        val getRecoverableSql: String
        val deleteByIdSql: String
        val deleteTerminalSql: String
        /**
         * 入队去重预查（M1_INTEGRATION §5，应用层兜底）：同归一化 URL + 同引擎
         * 的非终态任务。命中即返回既有任务、不新建；不得加 selectedFormatId
         * 条件（NULL 时 `= NULL` 恒为假），不得用 outputPath 冒充目标目录。
         */
        val findNonTerminalByUrlSql: String
        /** 回滚守卫计数：Room 里未完成任务数（非 COMPLETED / CANCELLED）。 */
        val countNonTerminalSql: String

        // -- legacy_id_map：TaskIdMap（条件 3，接口待建）的增删查 --
        val legacyUpsertSql: String
        val legacyGetTaskIdSql: String
        val legacyGetSealIdSql: String
        val legacyDeleteBySealIdSql: String
        val legacyDeleteByTaskIdSql: String
    }

    /** [TideDlDaoSpec] 的唯一实现：SQL 字符串常量（无 Room 注解，注解在落地时加）。 */
    object TideDlDaoSql : TideDlDaoSpec {
        override val upsertSql: String =
            "INSERT OR REPLACE INTO download_tasks " +
                "(id, sourceUrl, normalizedUrl, engine, type, siteId, title, author, " +
                "thumbnailUrl, postId, selectedFormatId, qualityLabel, status, progress, " +
                "downloadedBytes, totalBytes, mediaItemCount, mediaItemIds, retryCount, " +
                "maxRetries, tempFilePath, outputPath, errorMessage, errorCode, groupId, " +
                "parentTaskId, cookieProfileId, hasInfo, playlistIndex, createdAtMillis, updatedAtMillis) " +
                "VALUES (:id, :sourceUrl, :normalizedUrl, :engine, :type, :siteId, :title, " +
                ":author, :thumbnailUrl, :postId, :selectedFormatId, :qualityLabel, :status, " +
                ":progress, :downloadedBytes, :totalBytes, :mediaItemCount, :mediaItemIds, " +
                ":retryCount, :maxRetries, :tempFilePath, :outputPath, :errorMessage, " +
                ":errorCode, :groupId, :parentTaskId, :cookieProfileId, :hasInfo, :playlistIndex, :createdAtMillis, " +
                ":updatedAtMillis)"
        override val upsertAllSql: String = upsertSql // Room 落地：同一 @Insert 方法接 List<DownloadTask>
        override val getByIdSql: String =
            "SELECT * FROM download_tasks WHERE id = :id"
        override val getAllSql: String =
            "SELECT * FROM download_tasks ORDER BY createdAtMillis DESC"
        override val getByStatusSql: String =
            "SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAtMillis DESC"
        override val getByGroupIdSql: String =
            "SELECT * FROM download_tasks WHERE groupId = :groupId OR id = :groupId ORDER BY createdAtMillis DESC"
        override val getRecoverableSql: String =
            "SELECT * FROM download_tasks WHERE status IN ('DOWNLOADING', 'QUEUED', 'PAUSED', 'FAILED') ORDER BY createdAtMillis DESC"
        override val deleteByIdSql: String =
            "DELETE FROM download_tasks WHERE id = :id"
        override val deleteTerminalSql: String =
            "DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')"
        override val findNonTerminalByUrlSql: String =
            "SELECT * FROM download_tasks WHERE normalizedUrl = :normalizedUrl AND engine = :engine " +
                "AND status NOT IN ('COMPLETED', 'CANCELLED') ORDER BY createdAtMillis DESC"
        override val countNonTerminalSql: String =
            "SELECT COUNT(*) FROM download_tasks WHERE status NOT IN ('COMPLETED', 'CANCELLED')"
        override val legacyUpsertSql: String =
            // 注意：这里是普通 INSERT（冲突策略 ABORT），不是 INSERT OR REPLACE——
            // REPLACE 会在冲突时静默覆盖已有绑定，违反 TaskIdMap“冲突拒绝覆盖”
            // 的语义（见 TaskIdMap.kt 文件头与本文件 legacy_id_map 一节）。
            // Room 实现捕获 SQLiteConstraintException 转 Result.failure。
            "INSERT INTO legacy_id_map (seal_id, task_id) VALUES (:sealId, :taskId)"
        override val legacyGetTaskIdSql: String =
            "SELECT task_id FROM legacy_id_map WHERE seal_id = :sealId"
        override val legacyGetSealIdSql: String =
            "SELECT seal_id FROM legacy_id_map WHERE task_id = :taskId"
        override val legacyDeleteBySealIdSql: String =
            "DELETE FROM legacy_id_map WHERE seal_id = :sealId"
        override val legacyDeleteByTaskIdSql: String =
            "DELETE FROM legacy_id_map WHERE task_id = :taskId"
    }
}
