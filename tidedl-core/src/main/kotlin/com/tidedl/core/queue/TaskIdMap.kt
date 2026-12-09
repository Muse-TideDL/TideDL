package com.tidedl.core.queue

/**
 * `DownloadTask.id` ↔ Seal `Task.id` 双向映射表
 * （M1_INTEGRATION.md §3 准入条件 3、§5「id 统一规则」）。
 *
 * 背景：
 * - TideDL 新任务的唯一 id 来源是 [DownloadTask.generateId]，格式
 *   `task_<millis>_<counter>_<6 位随机>`（见 DownloadTask.kt）。
 * - Seal 的 id 是确定性的（上游只读核实，
 *   `upstream-seal/.../download/Task.kt:23-24`）：
 *   `makeId = "${url}_${type.id}_${preferences.hashCode()}"`，其中
 *   `type.id` 为 `""`（URL）/`"$index"`（Playlist）/
 *   `"${template.id}_${template.name}"`（CustomCommand）。
 *   即 Seal id 以 URL 开头，新 id 以 `task_` 开头，两套 id 在语法上
 *   天然不重叠，但没有任何一方能由对方的 id 找到同一个任务——
 *   跨模型查任务必须靠本映射表，不能靠 id 本身拼出来。
 * - 执行期键是 Seal 侧 id：`destroyProcessById`、通知 id
 *   `id.hashCode()` 都用它。适配器按 `DownloadTask.id` 取消时，
 *   必须先经本表找到 Seal id，再调 `DownloaderV2.cancel`。
 *
 * 语义（全部由测试覆盖，见 TaskIdMapTest）：
 * 1. 双向 1:1：一个 taskId 最多对应一个 sealId，一个 sealId 最多对应
 *    一个 taskId；两个方向的查找都必须 O(1) 可达。
 * 2. [register] 冲突时返回 `Result.failure` 且**不覆盖已有绑定**：
 *    taskId 已绑不同 sealId、或 sealId 已绑不同 taskId，都算冲突。
 *    同一对重复 register 是幂等的成功（MMKV 迁移重跑、回调重放都依赖它）。
 * 3. id 格式校验（失败返回 `Result.failure`，不抛异常）：
 *    taskId 必须以 `"task_"` 开头且长于该前缀本身（即 `generateId` 的产出）；
 *    sealId 非空（非 blank）且不得以 `"task_"` 开头。
 *    校验的目的是让两个命名空间在语法上互不侵入：一个 id 永远不可能
 *    同时是两边的键，查表方向不会含糊。注意这是一条**约定**而非上游保证：
 *    Seal id 理论上可以是任何以 URL 开头的字符串；若某个 URL 本身就以
 *    `task_` 开头（例如本地路径型 URL），其 Seal id 会被本表拒绝，
 *    适配器须把这种情况当作注册失败处理（记日志、该任务不走 V2 委托），
 *    不得绕过校验强行写入。
 * 4. 删除一边即删整对：[removeByTaskId] / [removeBySealId] 都删掉
 *    整条绑定；删不存在的键返回 `false`，不是错误。
 * 5. **终态任务的映射由调用方在任务删除/清理时显式 remove，本表不自动删。**
 *    原因：映射表不是任务生命周期的 owner——它不知道任务是 COMPLETED
 *    后要留作历史关联，还是 CANCELLED 后要立即清理；自动删会让“完成回调
 *    晚到一步就查不到 taskId”的竞态变成静默丢状态。谁建绑定（入队/迁移时
 *    的适配器），谁负责在任务终态清理时删绑定；删除任务（`TaskStore.deleteById`）
 *    与删映射必须是调用方同一段清理逻辑里的两步。
 *
 * 线程约定：实现必须是线程安全的；[InMemoryTaskIdMap] 用 `@Synchronized`
 * 满足，Room 实现天然满足（单事务内双表写）。
 *
 * Room 落地形态（供准入条件 1 的 `TideDlDatabase` 设计复用）：
 * 本内存实现对应 `TideDlDatabase` 内一张 `legacy_id_map` 表，建议 DDL：
 * ```sql
 * CREATE TABLE legacy_id_map (
 *     seal_id TEXT PRIMARY KEY,
 *     task_id TEXT NOT NULL UNIQUE
 * );
 * ```
 * `seal_id` 为主键、`task_id` 加 UNIQUE 约束——数据库层就保证双向 1:1，
 * 与本接口的冲突语义一一对应：Room 实现里 `register` 冲突时应捕获
 * `SQLiteConstraintException` 并转成 `Result.failure`，不得用
 * `OnConflictStrategy.REPLACE`（那会静默覆盖已有绑定，违反语义 2）。
 * Room 落地时把本接口的实现换成 Room 实现即可，调用方（适配器、迁移
 * 逻辑）不动；内存实现只留在测试里（与 `InMemoryTaskStore` 同一待遇）。
 */
interface TaskIdMap {

    /**
     * 注册一对绑定。成功返回 `Result.success(Unit)`。
     * 同一对重复注册是幂等的成功；冲突（任一方向已绑不同值）或 id
     * 格式非法时返回 `Result.failure`，且已有绑定保持不变。
     */
    fun register(taskId: String, sealId: String): Result<Unit>

    /** 由 Seal id 查 TideDL 任务 id；无绑定返回 null。 */
    fun lookupTaskId(sealId: String): String?

    /** 由 TideDL 任务 id 查 Seal id；无绑定返回 null。 */
    fun lookupSealId(taskId: String): String?

    /** 按 taskId 删整对；删到了返回 true，无此绑定返回 false。 */
    fun removeByTaskId(taskId: String): Boolean

    /** 按 sealId 删整对；删到了返回 true，无此绑定返回 false。 */
    fun removeBySealId(sealId: String): Boolean

    /** 是否存在该 taskId 的绑定。 */
    fun containsTaskId(taskId: String): Boolean

    /** 是否存在该 sealId 的绑定。 */
    fun containsSealId(sealId: String): Boolean

    /** 当前绑定对数。 */
    fun size(): Int

    /** 全部绑定对的快照（taskId → sealId），按注册顺序排列。 */
    fun allPairs(): List<Pair<String, String>>

    /**
     * 从 Seal 回调态解析出 TideDL 任务 id（与 [SealStateMapping] 的衔接）。
     *
     * 只有携带执行期 Seal 任务 id 的态才能解析：
     * - `FetchingInfo(sealTaskId)` / `Running(sealTaskId)` → 查表；
     *   `sealTaskId` 为 null（Seal 回调没带 id）时返回 null。
     * - 其余态（Idle / ReadyWithInfo / Canceled / Error / Completed）
     *   本身不带 sealTaskId，返回 null；调用方不得拿 null 猜一个任务，
     *   终态回调的任务归属由适配器在入队/执行时记下的上下文决定，
     *   不由本函数推断。
     * 查不到绑定也返回 null（例如映射已被清理，或该 Seal 任务是绕过
     * 调度器直接入队的自定义命令——见 M1_INTEGRATION §6，它不进本表）。
     */
    fun resolveTaskIdFor(sealState: SealDownloadState): String? =
        when (sealState) {
            is SealDownloadState.FetchingInfo -> sealState.sealTaskId?.let { lookupTaskId(it) }
            is SealDownloadState.Running -> sealState.sealTaskId?.let { lookupTaskId(it) }
            else -> null
        }
}

/**
 * 内存实现：供单元测试与 M1 阶段 1 准入验证用。
 * 不是生产实现——进程退出即丢数据；生产用 Room 实现（`legacy_id_map` 表）
 * 替换，见文件头注释。
 */
class InMemoryTaskIdMap : TaskIdMap {
    private val taskToSeal = linkedMapOf<String, String>()
    private val sealToTask = linkedMapOf<String, String>()

    @Synchronized
    override fun register(taskId: String, sealId: String): Result<Unit> {
        if (!isValidTaskId(taskId)) {
            return Result.failure(
                IllegalArgumentException("非法 taskId：必须以 \"task_\" 开头且长于该前缀，实际为 \"$taskId\""),
            )
        }
        if (!isValidSealId(sealId)) {
            return Result.failure(
                IllegalArgumentException("非法 sealId：非空且不得以 \"task_\" 开头，实际为 \"$sealId\""),
            )
        }
        val existingSeal = taskToSeal[taskId]
        if (existingSeal != null) {
            if (existingSeal == sealId) return Result.success(Unit) // 幂等
            return Result.failure(
                IllegalStateException("id 冲突：taskId \"$taskId\" 已绑定 sealId \"$existingSeal\"，拒绝覆盖为 \"$sealId\""),
            )
        }
        val existingTask = sealToTask[sealId]
        if (existingTask != null) {
            // existingTask != taskId 在此分支恒成立（相等时上面已返回成功），
            // 但仍显式判断，避免将来改动时把“同一对”误判成冲突。
            if (existingTask == taskId) return Result.success(Unit) // 幂等（防御性）
            return Result.failure(
                IllegalStateException("id 冲突：sealId \"$sealId\" 已绑定 taskId \"$existingTask\"，拒绝覆盖为 \"$taskId\""),
            )
        }
        taskToSeal[taskId] = sealId
        sealToTask[sealId] = taskId
        return Result.success(Unit)
    }

    @Synchronized
    override fun lookupTaskId(sealId: String): String? = sealToTask[sealId]

    @Synchronized
    override fun lookupSealId(taskId: String): String? = taskToSeal[taskId]

    @Synchronized
    override fun removeByTaskId(taskId: String): Boolean {
        val sealId = taskToSeal.remove(taskId) ?: return false
        sealToTask.remove(sealId)
        return true
    }

    @Synchronized
    override fun removeBySealId(sealId: String): Boolean {
        val taskId = sealToTask.remove(sealId) ?: return false
        taskToSeal.remove(taskId)
        return true
    }

    @Synchronized
    override fun containsTaskId(taskId: String): Boolean = taskToSeal.containsKey(taskId)

    @Synchronized
    override fun containsSealId(sealId: String): Boolean = sealToTask.containsKey(sealId)

    @Synchronized
    override fun size(): Int = taskToSeal.size

    @Synchronized
    override fun allPairs(): List<Pair<String, String>> =
        taskToSeal.entries.map { (taskId, sealId) -> taskId to sealId }

    companion object {
        private const val TASK_ID_PREFIX = "task_"

        /** taskId 合法当且仅当以 "task_" 开头且长于该前缀（`generateId` 的产出）。 */
        fun isValidTaskId(taskId: String): Boolean =
            taskId.length > TASK_ID_PREFIX.length && taskId.startsWith(TASK_ID_PREFIX)

        /** sealId 合法当且仅当非 blank 且不以 "task_" 开头。 */
        fun isValidSealId(sealId: String): Boolean =
            sealId.isNotBlank() && !sealId.startsWith(TASK_ID_PREFIX)
    }
}

/**
 * 用法示例（纯注释——不引入调度器 / TaskStore / V2 依赖）。
 *
 * 适配器收到 V2 的 Seal 状态回调时，把“查表 + 映射应用”串起来：
 * ```kotlin
 * fun onSealState(sealState: SealDownloadState, current: TaskStatus): Result<TaskStatus> {
 *     // 1. 先由回调态查出是哪个 TideDL 任务（只有 FetchingInfo/Running 能查到）。
 *     val taskId = idMap.resolveTaskIdFor(sealState)
 *         ?: return Result.failure(IllegalStateException("Seal 回调 $sealState 查不到 taskId"))
 *     // 2. 再把 Seal 态应用到该任务当前态上（非法迁移会失败，不静默）。
 *     //    注意：Canceled/Error/Completed 不带 sealTaskId，走不到第 1 步；
 *     //    终态回调的 taskId 须由适配器在执行开始时记下的上下文提供，
 *     //    不能指望 resolveTaskIdFor 推断。
 *     return StateMapping.applySealState(current, sealState)
 *         .onFailure { /* 记日志、任务置 FAILED 带可读原因，不得重试映射本身 */ }
 * }
 *
 * // 取消路径（准入条件 3 的端到端链路）：
 * fun cancelByTaskId(taskId: String): Result<Unit> {
 *     val sealId = idMap.lookupSealId(taskId)
 *         ?: return Result.failure(IllegalStateException("taskId $taskId 无 Seal 映射，无法取消执行"))
 *     downloaderV2.cancel(sealId) // → destroyProcessById(sealId) + Job 取消
 *     return Result.success(Unit)
 * }
 *
 * // 终态清理（语义 5：调用方显式删，不自动删）：
 * fun onTaskTerminal(taskId: String) {
 *     taskStore.deleteById(taskId)   // 删任务
 *     idMap.removeByTaskId(taskId)   // 删映射：同一段清理逻辑里的两步
 * }
 * ```
 */
