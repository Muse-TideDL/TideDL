package com.tidedl.core.queue

/**
 * 任务持久化接口（计划书第 6 章“Room 任务库”）。
 *
 * 本文件是纯 Kotlin 接口，不依赖 Room：方法签名按 Room DAO 的风格设计，
 * 接入 Seal 壳时，把 [TaskStore] 的实现换成 Room DAO 即可，
 * 调用方（QueueScheduler、恢复逻辑）不需要改。
 *
 * TODO(Room 集成点，接入时做)：
 * 1. 给 DownloadTask 加 `@Entity(tableName = "download_tasks")`，
 *    [DownloadTask.id] 加 `@PrimaryKey`。
 * 2. 新建 `TaskDao`（`@Dao`），把下面每个方法原样搬过去并加注解：
 *    insert → `@Insert(onConflict = OnConflictStrategy.REPLACE)`，
 *    update → `@Update`，查询 → `@Query("SELECT ...")`，
 *    delete → `@Query("DELETE FROM download_tasks WHERE id = :id")`。
 * 3. 新建 `TideDlDatabase : RoomDatabase`（参考上游 Seal 的 AppDatabase，
 *    但不要复制其代码），entities = [DownloadTask]，version 从 1 起，
 *    后续字段变更走 AutoMigration。
 * 4. 另建一张 `downloaded_ids` 去重表（站点 + 帖子 ID → 已下载），
 *    供播放列表/作者主页“跳过已下载”用（P1）。
 *
 * 线程约定：实现必须是线程安全的；Room 实现天然满足，
 * [InMemoryTaskStore] 用 synchronized 满足。
 */
interface TaskStore {
    /** 插入或替换一个任务（入队、状态变更后都走这里）。 */
    fun upsert(task: DownloadTask)

    /** 批量插入（播放列表批量入队、混合帖子拆分后一次写入多个子任务）。 */
    fun upsertAll(tasks: List<DownloadTask>)

    fun getById(id: String): DownloadTask?

    /** 按创建时间倒序取全部任务（任务页默认列表）。 */
    fun getAll(): List<DownloadTask>

    fun getByStatus(status: TaskStatus): List<DownloadTask>

    /** 取同一组的子任务（混合帖子在任务页折叠显示用）。 */
    fun getByGroupId(groupId: String): List<DownloadTask>

    /**
     * 进程重启后需要恢复的任务：上次退出时还没结束的任务。
     * DOWNLOADING 的任务在重启时已无在途执行，必须回 QUEUED；
     * QUEUED 保持 QUEUED；PAUSED 保持 PAUSED；FAILED 保持 FAILED（等用户重试）。
     * 恢复规则见 QueueScheduler.recoverAfterRestart。
     */
    fun getRecoverable(): List<DownloadTask>

    fun deleteById(id: String): Boolean

    /** 清空已完成/已取消的历史（设置页“清空历史”用，不碰未完成任务）。 */
    fun deleteTerminal(): Int
}

/**
 * 内存实现：供单元测试、桌面演示与 M0 验证用。
 * 不是生产实现——进程退出即丢数据；生产用 Room 实现替换。
 */
class InMemoryTaskStore : TaskStore {
    private val tasks = linkedMapOf<String, DownloadTask>()

    @Synchronized
    override fun upsert(task: DownloadTask) {
        tasks[task.id] = task
    }

    @Synchronized
    override fun upsertAll(tasks: List<DownloadTask>) {
        tasks.forEach { upsert(it) }
    }

    @Synchronized
    override fun getById(id: String): DownloadTask? = tasks[id]

    @Synchronized
    override fun getAll(): List<DownloadTask> =
        tasks.values.sortedByDescending { it.createdAtMillis }

    @Synchronized
    override fun getByStatus(status: TaskStatus): List<DownloadTask> =
        getAll().filter { it.status == status }

    @Synchronized
    override fun getByGroupId(groupId: String): List<DownloadTask> =
        getAll().filter { it.groupId == groupId || it.id == groupId }

    @Synchronized
    override fun getRecoverable(): List<DownloadTask> =
        getAll().filter {
            it.status == TaskStatus.DOWNLOADING ||
                it.status == TaskStatus.QUEUED ||
                it.status == TaskStatus.PAUSED ||
                it.status == TaskStatus.FAILED
        }

    @Synchronized
    override fun deleteById(id: String): Boolean = tasks.remove(id) != null

    @Synchronized
    override fun deleteTerminal(): Int {
        val terminal = tasks.values.filter { it.status.isTerminal }
        terminal.forEach { tasks.remove(it.id) }
        return terminal.size
    }
}
