package com.tidedl.core.probe

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport

/** probe 缓存测试：命中、过期、淘汰、覆盖、清除。 */
object ProbeCacheTest {

    fun runAll(): TestReport {
        val h = TestHarness("ProbeCacheTest")
        var now = 1_000_000L
        fun cache(ttl: Long = 300_000L, max: Int = 8) =
            ProbeCache<String, String>(ttlMillis = ttl, maxEntries = max, clock = { now })

        // --- 基本命中/未命中 ---
        val c = cache()
        h.eq("未写入时未命中", null, c.get("a"))
        c.put("a", "json-a")
        h.eq("写入后命中", "json-a", c.get("a"))
        h.eq("别的键未命中", null, c.get("b"))

        // --- TTL 过期 ---
        now += 299_999L
        h.eq("TTL 内仍命中", "json-a", c.get("a"))
        now += 1L
        h.eq("到 TTL 过期未命中", null, c.get("a"))
        h.eq("过期条目已移除", 0, c.size())

        // --- 覆盖刷新时间 ---
        now = 2_000_000L
        val c2 = cache(ttl = 1000L)
        c2.put("k", "v1")
        now += 900L
        c2.put("k", "v2")
        now += 900L
        h.eq("覆盖后按新时间算 TTL", "v2", c2.get("k"))

        // --- 容量淘汰最久未访问 ---
        now = 3_000_000L
        val c3 = cache(max = 3)
        c3.put("a", "1")
        c3.put("b", "2")
        c3.put("c", "3")
        c3.get("a") // 刷新 a，b 变最久未访问
        c3.put("d", "4")
        h.eq("超容量淘汰最久未访问", null, c3.get("b"))
        h.eq("刚访问过的不淘汰", "1", c3.get("a"))
        h.eq("新写入的在", "4", c3.get("d"))
        h.eq("容量不超上限", 3, c3.size())

        // --- remove / clear ---
        c3.remove("a")
        h.eq("remove 后未命中", null, c3.get("a"))
        c3.clear()
        h.eq("clear 后为空", 0, c3.size())
        h.eq("clear 后未命中", null, c3.get("d"))

        // --- 默认值 ---
        h.eq("默认 TTL 5 分钟", 300_000L, ProbeCache.DEFAULT_TTL_MILLIS)
        h.eq("默认容量 8", 8, ProbeCache.DEFAULT_MAX_ENTRIES)

        return h.report()
    }
}
