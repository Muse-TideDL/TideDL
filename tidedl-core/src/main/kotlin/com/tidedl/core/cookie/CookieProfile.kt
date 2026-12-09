package com.tidedl.core.cookie

/**
 * 加密 Cookie 存储数据模型（M1，解决 M0 风险 R2）。
 *
 * 背景（M0_INVENTORY.md §6 R2 / I-11）：上游 Seal 的 Cookie 是明文链路——
 * `cacheDir/cookies.txt` 明文文件、`CookieProfile.content` 明文进 Room、
 * `DownloadUtil.getCookieListFromDatabase()` 直读 WebView 私有 SQLite
 * （`app_webview/Default/Cookies`）。本模块从设计上堵死这三条路：
 *
 * 1. [CookieProfile] 只存密文：[CookieProfile.ciphertextBase64]、
 *    [CookieProfile.ivBase64] 与 [CookieProfile.keyAlias]（密钥引用），
 *    **没有任何明文字段**。Cookie 值只在内存里的 [CookieEntry] 中出现，
 *    且只在“解密 → 导出临时文件 → 用完删除”的短暂窗口内存在。
 * 2. 按站点隔离：[CookieProfile.siteKey] 是隔离键（Site.id，如 "youtube"，
 *    或归一化域名）。查询一律按 siteKey 过滤，A 站的 Cookie 永远不会
 *    交给 B 站的下载请求（见 [CookieVault.loadCookies] 与测试）。
 * 3. 不读 WebView 私有库：导入 Cookie 的唯一入口是 WebView 登录页由
 *    壳工程通过公开 Cookie API（`CookieManager.getCookie(url)`）取回
 *    的 [CookieEntry] 列表，再经 [CookieVault.importCookies] 加密入库。
 *    任何直接打开 `app_webview/Default/Cookies` 的代码都是违规，
 *    见 [CookieSecurityRules]。
 *
 * Room 集成（壳工程做，见 [CookieStore] 文件头清单）：
 * - `CookieProfile` 加 `@Entity(tableName = "cookie_profiles")`，
 *   [CookieProfile.id] 为 `@PrimaryKey`，[CookieProfile.siteKey] 建索引；
 * - 密文字段存 TEXT 列（Base64），**不要**为“调试方便”加明文列；
 * - 备份/导出功能必须排除本表，或导出前整表加密——Cookie 不进备份。
 */
data class CookieEntry(
    /** Cookie 名，如 "SID"。 */
    val name: String,
    /** Cookie 值。只存在于内存，绝不写日志、绝不进数据库、绝不进崩溃报告。 */
    val value: String,
    /** 域名，如 ".youtube.com" 或 "youtube.com"。以 "." 开头表示可用于子域。 */
    val domain: String,
    val path: String = "/",
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    /** 过期时间（Unix 秒）；0 = 会话 Cookie，Netscape 导出时写 0。 */
    val expiresAtSeconds: Long = 0,
) {
    init {
        require(name.isNotBlank()) { "Cookie name 不能为空" }
        require(domain.isNotBlank()) { "Cookie domain 不能为空" }
        // Netscape 格式是制表符分隔：名字、值、域名、路径里出现制表符/换行
        // 会写坏文件格式，宁可在这里拒绝，也不写出损坏的 cookies.txt。
        require(name.none { it == '\t' || it == '\n' || it == '\r' }) { "Cookie name 不得含制表符/换行" }
        require(value.none { it == '\t' || it == '\n' || it == '\r' }) { "Cookie value 不得含制表符/换行" }
        require(domain.none { it == '\t' || it == '\n' || it == '\r' }) { "Cookie domain 不得含制表符/换行" }
        require(path.none { it == '\t' || it == '\n' || it == '\r' }) { "Cookie path 不得含制表符/换行" }
    }
}

/**
 * 一份站点的加密 Cookie 档案。
 *
 * 一个 [CookieProfile] = 一个站点（[siteKey]）在某一时刻导入的全部 Cookie，
 * 经 [CryptoProvider] 加密后的密文。调用方永远不要自己构造明文字段——
 * 入库只走 [CookieVault.importCookies]，出库只走 [CookieVault.loadCookies]。
 *
 * @property ciphertextBase64 [CookieCodec.encode] 的输出经加密后的密文（Base64）。
 *   与明文既不等长也不等值；测试用 [TestOnlyXorCryptoProvider] 可验证，
 *   生产用 Android Keystore AES/GCM（见 [CryptoProvider] 文件头）。
 * @property ivBase64 加密时用的随机 IV/nonce（Base64）。每次加密必须换新 IV，
 *   同一份明文两次加密的密文必须不同。
 * @property keyAlias 加密密钥的别名引用（如 Keystore 别名 "tidedl-cookie-key"），
 *   不是密钥本身。密钥只活在 Keystore 里，永不进本模块。
 * @property cookieCount 档案内 Cookie 条数（仅用于 UI 显示“已保存 N 条”，
 *   不含任何敏感内容，可安全进日志）。
 * @property expiresAtMillis 档案过期时间（毫秒）；null = 不过期。
 *   过期档案 [CookieVault.loadCookies] 不会返回，调用方可提示用户重新登录。
 * @property cleared 逻辑清除标记：一键清除后档案保留占位行以便审计，
 *   但 [CookieVault.loadCookies] 永远跳过它；物理删除走 [CookieStore.delete]。
 */
data class CookieProfile(
    /** 主键。生成规则见 [generateId]：时间 + 随机，不含隐私信息。 */
    val id: String,
    /** 站点隔离键：Site.id（如 "youtube"）或归一化域名。 */
    val siteKey: String,
    /** 用户可见的档案名，如 "YouTube 登录态"；可为空，不含敏感信息。 */
    val label: String? = null,
    /** 密文（Base64）。绝不是明文，绝不直接展示。 */
    val ciphertextBase64: String,
    /** 加密 IV/nonce（Base64）。 */
    val ivBase64: String,
    /** 密钥别名引用，如 "tidedl-cookie-key"。 */
    val keyAlias: String,
    /** 档案内 Cookie 条数（仅计数，可进日志）。 */
    val cookieCount: Int,
    val createdAtMillis: Long,
    val expiresAtMillis: Long? = null,
    val cleared: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "CookieProfile.id 不能为空" }
        require(siteKey.isNotBlank()) { "CookieProfile.siteKey 不能为空" }
        require(ciphertextBase64.isNotEmpty()) { "密文不能为空：禁止保存空档案冒充已登录" }
        require(ivBase64.isNotEmpty()) { "IV 不能为空：每次加密必须带随机 IV" }
        require(keyAlias.isNotBlank()) { "keyAlias 不能为空：密文必须能定位到它的密钥" }
        require(cookieCount >= 0) { "cookieCount 不能为负" }
    }

    companion object {
        private var counter = 0

        /** 生成档案 ID：`cookie_<millis>_<counter>_<random>`，不含隐私信息。 */
        fun generateId(): String {
            val random = (kotlin.random.Random.nextInt(1_000_000)).toString().padStart(6, '0')
            return "cookie_${System.currentTimeMillis()}_${counter++}_$random"
        }
    }

    /** 是否已过期（过期档案不参与解密与导出）。 */
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis != null && nowMillis >= expiresAtMillis
}
