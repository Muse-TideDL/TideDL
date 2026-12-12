package com.tidedl.app.tidedl

import android.util.Log
import com.tidedl.core.queue.FailedLinkPolicy
import com.tidedl.core.queue.FailedLinkRecord
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 失败链接保存（第七轮，借鉴 YTDLnis 失败抓取保存的设计思路，自研实现）。
 *
 * - 解析/下载失败的链接自动进这里，下载页可见，可一键重试/复制/删除，
 *   敏感帖、网络抖动时不丢链接。
 * - 只存链接本身与失败原因摘要：写入前经 [FailedLinkPolicy] 清洗
 *   （去掉 token/auth/cookie 等敏感 query 参数、截断原因），绝不存
 *   Cookie、请求头或任何凭据。
 * - 存储用 MMKV JSON（与 TASK_LIST 备份同层级），上限 50 条，
 *   同链接去重置顶、attempts 累加。
 */
object FailedLinkStore {
    private const val TAG = "FailedLinkStore"
    private const val KEY = "tidedl_failed_links"

    private val kv: MMKV by lazy { MMKV.defaultMMKV() }

    private val _linksFlow = MutableStateFlow<List<FailedLinkRecord>>(emptyList())
    val linksFlow: StateFlow<List<FailedLinkRecord>> = _linksFlow.asStateFlow()

    @Volatile
    private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _linksFlow.value = runCatching { decode(kv.decodeString(KEY)) }
            .onFailure { Log.w(TAG, "读取失败链接失败，按空列表处理", it) }
            .getOrDefault(emptyList())
    }

    fun links(): List<FailedLinkRecord> {
        ensureLoaded()
        return _linksFlow.value
    }

    /**
     * 记录一次失败。url 为用户原始链接，normalizedUrl 为路由归一化链接
     * （去重键）；reason 为错误摘要（写入前清洗截断）。
     */
    @Synchronized
    fun record(
        url: String,
        normalizedUrl: String,
        reason: String?,
        title: String? = null,
        source: String = "download",
    ) {
        if (url.isBlank()) return
        // 第八轮无痕模式：开启后不记失败链接（与不记历史同口径）。
        // 直接读 MMKV，不碰 PreferenceUtil 对象初始化（其 init 牵连
        // DatabaseUtil，在单测/冷启动早期可能未就绪）。
        val privateMode = runCatching {
            MMKV.defaultMMKV().decodeBool("private_mode", false)
        }.getOrDefault(false)
        if (!com.tidedl.core.update.IncognitoPolicy.shouldRecordFailedLink(privateMode)) {
            return
        }
        // 第十二轮：YouTube 失败分类统计在此统一记（非 YouTube 链接
        // 自动忽略；图片子任务原因为合成文本，不计入）。
        if (source != "image") {
            runCatching { YoutubeFailureStore.record(url, reason) }
                .onFailure { Log.w(TAG, "记录 YouTube 失败统计失败", it) }
        }
        ensureLoaded()
        val record = FailedLinkRecord(
            url = FailedLinkPolicy.sanitizeUrl(url),
            normalizedUrl = FailedLinkPolicy.sanitizeUrl(normalizedUrl.ifBlank { url }),
            title = title?.take(120),
            reason = FailedLinkPolicy.sanitizeReason(reason ?: ""),
            failedAtMillis = System.currentTimeMillis(),
            attempts = 1,
            source = source,
        )
        val updated = FailedLinkPolicy.upsert(_linksFlow.value, record)
        persist(updated)
    }

    @Synchronized
    fun remove(normalizedUrl: String) {
        ensureLoaded()
        persist(FailedLinkPolicy.remove(_linksFlow.value, normalizedUrl))
    }

    /** 下载成功/成功入队后清掉对应失败记录（按归一化链接匹配）。 */
    @Synchronized
    fun clearFor(normalizedUrl: String) {
        ensureLoaded()
        if (_linksFlow.value.none { it.normalizedUrl == normalizedUrl }) return
        persist(FailedLinkPolicy.remove(_linksFlow.value, normalizedUrl))
    }

    /** 第八轮备份恢复：整表替换为合并后的列表（合并逻辑在 core）。 */
    @Synchronized
    fun replaceAll(list: List<FailedLinkRecord>) {
        ensureLoaded()
        persist(list)
    }

    private fun persist(list: List<FailedLinkRecord>) {
        _linksFlow.value = list
        runCatching { kv.encode(KEY, encode(list)) }
            .onFailure { Log.w(TAG, "保存失败链接失败", it) }
    }

    private fun encode(list: List<FailedLinkRecord>): String {
        val array = JSONArray()
        list.forEach { r ->
            array.put(
                JSONObject()
                    .put("url", r.url)
                    .put("normalizedUrl", r.normalizedUrl)
                    .put("title", r.title ?: JSONObject.NULL)
                    .put("reason", r.reason)
                    .put("failedAtMillis", r.failedAtMillis)
                    .put("attempts", r.attempts)
                    .put("source", r.source)
            )
        }
        return array.toString()
    }

    private fun decode(raw: String?): List<FailedLinkRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = JSONArray(raw)
        return buildList {
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (url.isBlank()) continue
                add(
                    FailedLinkRecord(
                        url = url,
                        normalizedUrl = o.optString("normalizedUrl").ifBlank { url },
                        title = o.optString("title").ifBlank { null },
                        reason = o.optString("reason"),
                        failedAtMillis = o.optLong("failedAtMillis"),
                        attempts = o.optInt("attempts", 1),
                        source = o.optString("source", "download"),
                    )
                )
            }
        }
    }
}
