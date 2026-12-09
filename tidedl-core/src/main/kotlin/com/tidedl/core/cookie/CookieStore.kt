package com.tidedl.core.cookie

/**
 * 加密 Cookie 档案的持久化接口（M1，解决 M0 风险 R2）。
 *
 * 本接口只存 [CookieProfile]（密文），**不接受、不返回任何明文 Cookie**。
 * 调用方（[CookieVault]）负责加密/解密，本接口只负责存取密文行。
 *
 * 线程约定：实现必须是线程安全的；Room 实现天然满足，
 * [InMemoryCookieStore] 用 synchronized 满足。
 *
 * TODO(Room 集成点，接入 Seal 壳时做)：
 * 1. 给 CookieProfile 加 `@Entity(tableName = "cookie_profiles")`，
 *    [CookieProfile.id] 加 `@PrimaryKey`，[CookieProfile.siteKey] 加索引
 *    （`@Index("site_key")`），查询按站点走索引。
 * 2. 新建 `CookieDao`（`@Dao`），把下面每个方法原样搬过去并加注解：
 *    save → `@Insert(onConflict = OnConflictStrategy.REPLACE)`，
 *    查询 → `@Query("SELECT * FROM cookie_profiles WHERE …")`，
 *    delete → `@Query("DELETE FROM cookie_profiles WHERE id = :id")`，
 *    clearSite/clearAll → 对应的 `@Query("DELETE …")`。
 * 3. 放在独立的 `TideDlDatabase` 里（与任务表同库，见 TaskStore 的集成
 *    清单），version 从 1 起，后续字段变更走 AutoMigration。
 *    **不要**并入上游 Seal 的 AppDatabase：Seal 的 `CookieProfile` 表
 *    是明文 `content` 列，并进去会把新旧两张同名表混在一起；且 M0 已定
 *    新建独立库以隔离迁移风险。
 * 4. 备份排除：备份/导出功能必须排除 `cookie_profiles` 表（见
 *    [CryptoProvider] 文件头的备份排除条目）；导出前整表加密也不接受，
 *    因为导出文件一旦离开设备就脱离 Keystore 保护。
 * 5. 迁移旧数据：**不迁移** Seal 的旧明文 Cookie。旧版 `CookieProfile.content`
 *    与 `cacheDir/cookies.txt` 在新版首次启动时删除（壳工程做），并提示
 *    用户重新登录——明文旧数据没有“加密迁移”的安全做法，复制即泄露。
 */
interface CookieStore {
    /** 保存（插入或替换）一份加密档案。调用方须保证档案已加密。 */
    fun save(profile: CookieProfile)

    fun load(id: String): CookieProfile?

    /** 按站点隔离查询：只返回该 siteKey 的档案，绝不跨站。 */
    fun listBySite(siteKey: String): List<CookieProfile>

    /** 全部档案（设置页“已登录站点”列表用；只含密文元数据，可展示）。 */
    fun listAll(): List<CookieProfile>

    /** 删除一份档案；不存在返回 false。 */
    fun delete(id: String): Boolean

    /** 删除某站点的全部档案，返回删除条数（“退出该站点登录”用）。 */
    fun clearSite(siteKey: String): Int

    /** 一键清除：删除全部档案，返回删除条数（设置页“一键清除 Cookie”用）。 */
    fun clearAll(): Int
}

/**
 * 内存实现：供单元测试与 M1 验证用。
 * 不是生产实现——进程退出即丢数据；生产用 Room 实现替换。
 * 即使是测试实现，也只存密文 [CookieProfile]，不接受明文。
 */
class InMemoryCookieStore : CookieStore {
    private val profiles = linkedMapOf<String, CookieProfile>()

    @Synchronized
    override fun save(profile: CookieProfile) {
        require(profile.siteKey.isNotBlank()) { "siteKey 不能为空：Cookie 必须按站点隔离存放" }
        profiles[profile.id] = profile
    }

    @Synchronized
    override fun load(id: String): CookieProfile? = profiles[id]

    @Synchronized
    override fun listBySite(siteKey: String): List<CookieProfile> =
        profiles.values.filter { it.siteKey == siteKey }
            .sortedByDescending { it.createdAtMillis }

    @Synchronized
    override fun listAll(): List<CookieProfile> =
        profiles.values.sortedByDescending { it.createdAtMillis }

    @Synchronized
    override fun delete(id: String): Boolean = profiles.remove(id) != null

    @Synchronized
    override fun clearSite(siteKey: String): Int {
        val ids = profiles.values.filter { it.siteKey == siteKey }.map { it.id }
        ids.forEach { profiles.remove(it) }
        return ids.size
    }

    @Synchronized
    override fun clearAll(): Int {
        val count = profiles.size
        profiles.clear()
        return count
    }
}
