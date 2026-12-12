package com.tidedl.core.probe

/**
 * probe 结果短时缓存（第六轮响应速度优化）。
 *
 * 背景：一次「点下载」在旧流程里会为同一链接串行跑多次 yt-dlp
 * --dump-single-json（取格式一次、抽图片再一次、入队后 fetchInfo
 * 又一次），每次都是 Python 冷启动 + 网络往返，秒级耗时。壳工程把
 * probe 的原始 JSON 按「链接 + 关键偏好」缓存几分钟：同一流程的
 * 后续步骤、短时间内重复点（改格式、重试、预设后进自定义）直接
 * 命中，不再起进程。
 *
 * 纯逻辑、零第三方依赖；时钟可注入以便测试。线程安全（内部同步），
 * 壳工程在 IO/Default 线程并发调用。只缓存成功结果由调用方保证
 * （失败不 put，下次点击重新 probe，不把瞬时网络错误钉死）。
 *
 * 淘汰策略：超过 [maxEntries] 时淘汰最久未访问的一条（访问刷新
 * 顺序）。TTL 到期视为未命中并顺手移除。
 */
class ProbeCache<K, V>(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry<V>(val value: V, val storedAtMillis: Long)

    // accessOrder=true：get 刷新顺序，迭代首个即最久未访问。
    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)

    /** 命中且未过期返回缓存值；未命中/已过期返回 null（过期条目移除）。 */
    @Synchronized
    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (clock() - entry.storedAtMillis >= ttlMillis) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    /** 写入/覆盖；超容量时淘汰最久未访问的条目。 */
    @Synchronized
    fun put(key: K, value: V) {
        entries[key] = Entry(value, clock())
        while (entries.size > maxEntries) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    @Synchronized
    fun remove(key: K) {
        entries.remove(key)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        /** 5 分钟：覆盖「点一次下载」的全流程与短时重试，又不至于用旧数据太久。 */
        const val DEFAULT_TTL_MILLIS: Long = 5 * 60 * 1000L

        /** 原始 JSON 可达 MB 级，只留最近几条，控制内存。 */
        const val DEFAULT_MAX_ENTRIES: Int = 8
    }
}
