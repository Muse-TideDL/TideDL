package com.junkfood.seal.tidedl

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.tidedl.core.cookie.CookieProfile
import com.tidedl.core.cookie.CookieStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.boolean

private const val TAG = "TideDlCookieStore"

/**
 * CookieProfile 的持久化存储（SharedPreferences，MODE_PRIVATE）。
 *
 * 安全说明：落盘的只有 [CookieProfile]——ciphertextBase64 / ivBase64 /
 * keyAlias，密文本身由 [AndroidKeyStoreCryptoProvider]（AES/GCM，密钥
 * 只在 Keystore 里）产生；明文 Cookie 值永远不进这里。站点名、条数、
 * 时间戳是元数据，不含敏感内容。整表以一个 JSON 对象存在单个 key 下，
 * 读写都是整表原子替换（档案量小，无需分 key）。
 *
 * 注意：这是 tidedl-core `CookieStore` 文件头清单里的 Room 方案的
 * 阶段 0 替代实现（Room 建表是阶段 1 条件 1 的一部分，见
 * M1_INTEGRATION.md §3）。密文安全性不依赖存储位置：即使备份带走
 * 本文件，没有 Keystore 密钥也解不出明文。
 */
class SharedPrefsCookieStore(context: Context) : CookieStore {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun save(profile: CookieProfile) {
        val all = loadAll().toMutableMap()
        all[profile.id] = profile
        persist(all)
    }

    override fun load(id: String): CookieProfile? = loadAll()[id]

    override fun listBySite(siteKey: String): List<CookieProfile> =
        loadAll().values.filter { it.siteKey == siteKey }

    override fun listAll(): List<CookieProfile> = loadAll().values.toList()

    override fun delete(id: String): Boolean {
        val all = loadAll().toMutableMap()
        val removed = all.remove(id) != null
        if (removed) persist(all)
        return removed
    }

    override fun clearSite(siteKey: String): Int {
        val all = loadAll().toMutableMap()
        val removed = all.values.filter { it.siteKey == siteKey }.map { it.id }
        removed.forEach { all.remove(it) }
        if (removed.isNotEmpty()) persist(all)
        return removed.size
    }

    override fun clearAll(): Int {
        val count = loadAll().size
        if (count > 0) persist(emptyMap())
        return count
    }

    private fun loadAll(): Map<String, CookieProfile> {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return emptyMap()
        return runCatching {
            val root = Json.parseToJsonElement(raw).jsonObject
            root.entries.mapNotNull { (id, element) ->
                runCatching { decodeProfile(id, element.jsonObject) }.getOrNull()
            }.associateBy { it.id }
        }.onFailure {
            Log.w(TAG, "Cookie 档案表解析失败，视为空表", it)
        }.getOrDefault(emptyMap())
    }

    private fun persist(all: Map<String, CookieProfile>) {
        val root = buildJsonObject {
            for ((id, profile) in all) {
                put(id, encodeProfile(profile))
            }
        }
        prefs.edit().putString(KEY_PROFILES, root.toString()).apply()
    }

    private fun encodeProfile(profile: CookieProfile): JsonObject = buildJsonObject {
        put("siteKey", JsonPrimitive(profile.siteKey))
        put("label", profile.label?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
        put("ciphertextBase64", JsonPrimitive(profile.ciphertextBase64))
        put("ivBase64", JsonPrimitive(profile.ivBase64))
        put("keyAlias", JsonPrimitive(profile.keyAlias))
        put("cookieCount", JsonPrimitive(profile.cookieCount))
        put("createdAtMillis", JsonPrimitive(profile.createdAtMillis))
        put("expiresAtMillis", profile.expiresAtMillis?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as Long?))
        put("cleared", JsonPrimitive(profile.cleared))
    }

    private fun decodeProfile(id: String, obj: JsonObject): CookieProfile = CookieProfile(
        id = id,
        siteKey = obj["siteKey"]!!.jsonPrimitive.content,
        label = obj["label"]?.jsonPrimitive?.contentOrNull,
        ciphertextBase64 = obj["ciphertextBase64"]!!.jsonPrimitive.content,
        ivBase64 = obj["ivBase64"]!!.jsonPrimitive.content,
        keyAlias = obj["keyAlias"]!!.jsonPrimitive.content,
        cookieCount = obj["cookieCount"]!!.jsonPrimitive.int,
        createdAtMillis = obj["createdAtMillis"]!!.jsonPrimitive.long,
        expiresAtMillis = obj["expiresAtMillis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
        cleared = obj["cleared"]?.jsonPrimitive?.boolean ?: false,
    )

    companion object {
        private const val PREFS_NAME: String = "tidedl_cookie_vault"
        private const val KEY_PROFILES: String = "profiles"
    }
}
