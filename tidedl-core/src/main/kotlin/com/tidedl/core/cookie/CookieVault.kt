package com.tidedl.core.cookie

/**
 * Cookie 保险库：加密存储的唯一出入口（M1，解决 M0 风险 R2）。
 *
 * 调用方只跟 [CookieVault] 说话，不直接碰 [CookieStore] 与 [CryptoProvider]：
 * - 导入：[importCookies]（WebView 登录后，壳工程用 CookieManager 公开 API
 *   取回 [CookieEntry] 列表 → 这里加密入库）。
 * - 取用：[loadCookies]（解密到内存，用完即弃）、[exportNetscape]
 *   （渲染临时 cookies.txt 文本）、[withTemporaryCookieFile]
 *   （写临时文件 → 交给 yt-dlp → 用后删除，一条龙）。
 * - 清除：[deleteSite]（退出某站登录）、[clearAll]（一键清除全部）。
 *
 * 安全不变量（本类保证，测试覆盖）：
 * 1. 落盘的只有 [CookieProfile]（密文）；明文只在方法内的局部变量里出现，
 *    方法返回后调用方须自行丢弃引用，本类不缓存任何明文。
 * 2. 站点隔离：[loadCookies]/[exportNetscape] 只返回所查 siteKey 的档案；
 *    解密时把 siteKey 作 AAD，跨站复用密文会解密失败。
 * 3. 过期与已清除的档案不返回：[loadCookies] 跳过 `cleared` 与过期档案。
 * 4. 日志脱敏：[safeDescription] 只含站点、条数、档案 id；Cookie 值、
 *    密文、IV 永远不进日志（另见 [CookieSecurityRules.NO_COOKIE_IN_LOGS]）。
 */
class CookieVault(
    private val store: CookieStore,
    private val crypto: CryptoProvider,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private fun aadFor(siteKey: String): ByteArray = siteKey.toByteArray(Charsets.UTF_8)

    private fun encodeBase64(bytes: ByteArray): String = Base64Util.encode(bytes)

    private fun decodeBase64(text: String): ByteArray = Base64Util.decode(text)

    /**
     * 导入：把 WebView 取回的 Cookie 加密存为该站点的最新档案。
     * 同一站点重复导入会覆盖旧档案（旧档案被替换，不保留多份明文历史）。
     * 空列表拒绝导入——退出登录请走 [deleteSite]，不要用空档案冒充已登录。
     */
    fun importCookies(
        siteKey: String,
        cookies: List<CookieEntry>,
        label: String? = null,
        expiresAtMillis: Long? = null,
    ): CookieProfile {
        require(siteKey.isNotBlank()) { "siteKey 不能为空：Cookie 必须按站点隔离存放" }
        require(cookies.isNotEmpty()) { "Cookie 列表为空：退出登录请用 deleteSite，不要导入空档案" }
        val plaintext = CookieCodec.encode(cookies)
        val encrypted = crypto.encrypt(plaintext, aadFor(siteKey))
        val now = nowMillis()
        val profile = CookieProfile(
            id = CookieProfile.generateId(),
            siteKey = siteKey,
            label = label,
            ciphertextBase64 = encodeBase64(encrypted.ciphertext),
            ivBase64 = encodeBase64(encrypted.iv),
            keyAlias = crypto.keyAlias,
            cookieCount = cookies.size,
            createdAtMillis = now,
            expiresAtMillis = expiresAtMillis,
        )
        // 导入前先清掉该站点的旧档案：一个站点只保留最新一份，避免旧密文堆积。
        store.clearSite(siteKey)
        store.save(profile)
        return profile
    }

    /** 取该站点最新、未清除、未过期的档案并解密；没有可用档案返回空列表。 */
    fun loadCookies(siteKey: String): List<CookieEntry> {
        val profile = latestUsableProfile(siteKey) ?: return emptyList()
        return decryptProfile(profile)
    }

    /** 按档案 id 取并解密；档案不存在、已清除或已过期返回空列表。 */
    fun loadCookiesById(profileId: String): List<CookieEntry> {
        val profile = store.load(profileId) ?: return emptyList()
        if (profile.cleared || profile.isExpired(nowMillis())) return emptyList()
        return decryptProfile(profile)
    }

    /** 导出该站点 Cookie 的 Netscape 格式文本（调用方负责写入临时文件并删除）。 */
    fun exportNetscape(siteKey: String): String =
        NetscapeCookieFile.render(loadCookies(siteKey))

    /** 按档案 id 导出 Netscape 格式文本。 */
    fun exportNetscapeById(profileId: String): String =
        NetscapeCookieFile.render(loadCookiesById(profileId))

    /** 该站点是否有可用（未清除、未过期）的 Cookie 档案。 */
    fun hasUsableCookies(siteKey: String): Boolean = latestUsableProfile(siteKey) != null

    /**
     * 列出全部档案（仅元数据 + 密文，不解密），供 Cookie 设置页按站点展示。
     * 调用方只展示 siteKey / label / cookieCount，不得解密、不得展示密文。
     */
    fun listAllProfiles(): List<CookieProfile> = store.listAll()

    /** 退出某站登录：删除该站点全部档案，返回删除条数。 */
    fun deleteSite(siteKey: String): Int = store.clearSite(siteKey)

    /** 一键清除：删除全部站点的 Cookie 档案，返回删除条数。 */
    fun clearAll(): Int = store.clearAll()

    /**
     * 临时 cookies.txt 全生命周期：解密 → 写临时文件 → 交给 block 使用
     * （典型用法：在 block 里调 `YtDlpEngine.buildCommandArgs(...,
     * cookieFilePath = path)`）→ block 结束（无论成功失败）立即删除文件。
     *
     * [writer] 由壳工程实现（写 cacheDir 下的随机名临时文件，用后删除）；
     * 本模块不直接碰文件系统，保持纯 Kotlin。
     * 该站点无可用 Cookie 时抛 [IllegalStateException]，不在无 Cookie 时
     * 悄悄生成空文件让 yt-dlp 以匿名身份下载——调用方应先引导用户登录。
     */
    fun <T> withTemporaryCookieFile(
        siteKey: String,
        writer: TemporaryCookieFileWriter,
        block: (cookieFilePath: String) -> T,
    ): T {
        val content = exportNetscape(siteKey)
        val cookies = loadCookies(siteKey)
        if (cookies.isEmpty()) {
            throw IllegalStateException("站点 $siteKey 无可用 Cookie：请先在内置 WebView 登录后再下载")
        }
        val path = writer.writeTempFile("tidedl-cookies-$siteKey.txt", content)
        try {
            return block(path)
        } finally {
            writer.delete(path)
        }
    }

    /**
     * 脱敏日志描述：只含站点、条数、档案 id 与时间戳。
     * **绝不含** Cookie 值、密文、IV。这是唯一允许进日志的 Cookie 相关文本。
     */
    fun safeDescription(profile: CookieProfile): String =
        "CookieProfile(id=${profile.id}, site=${profile.siteKey}, " +
            "cookies=${profile.cookieCount}, keyAlias=${profile.keyAlias}, " +
            "createdAt=${profile.createdAtMillis}, cleared=${profile.cleared})"

    /** 站点级脱敏描述（无档案时用）：只含站点与条数。 */
    fun safeDescription(siteKey: String, cookieCount: Int): String =
        "CookieProfile(site=$siteKey, cookies=$cookieCount)"

    private fun latestUsableProfile(siteKey: String): CookieProfile? {
        val now = nowMillis()
        return store.listBySite(siteKey)
            .filter { !it.cleared && !it.isExpired(now) }
            .maxByOrNull { it.createdAtMillis }
    }

    private fun decryptProfile(profile: CookieProfile): List<CookieEntry> {
        val payload = EncryptedPayload(
            ciphertext = decodeBase64(profile.ciphertextBase64),
            iv = decodeBase64(profile.ivBase64),
        )
        val plaintext = crypto.decrypt(payload, aadFor(profile.siteKey))
        return CookieCodec.decode(plaintext)
    }
}

/**
 * 临时 cookies.txt 的写/删操作（壳工程实现）。
 *
 * 壳工程约定：
 * - [writeTempFile] 写到应用私有 cacheDir 下的随机文件名
 *   （如 `cacheDir/tidedl-cookies-<random>.txt`），不要用固定名
 *   `cookies.txt`，避免并发下载互相覆盖；返回绝对路径。
 * - [delete] 尽力删除，删不掉也要做到不抛异常、不留明文：失败时改写
 *   文件内容为随机字节后再删（覆写一次），并记一条脱敏日志。
 * - 临时文件权限：仅应用可读（`MODE_PRIVATE`），不得放到外部存储。
 */
interface TemporaryCookieFileWriter {
    fun writeTempFile(fileName: String, content: String): String
    fun delete(path: String)
}
