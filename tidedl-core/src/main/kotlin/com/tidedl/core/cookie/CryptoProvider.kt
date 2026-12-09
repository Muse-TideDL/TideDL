package com.tidedl.core.cookie

/**
 * Cookie 加密/解密接口（M1，解决 M0 风险 R2）。
 *
 * 本模块只定义接口与测试用占位实现，**真实加密实现在壳工程**（Android）。
 * 任何调用方只依赖 [CryptoProvider]，不得自己拼加密逻辑、不得绕开它
 * 把明文写进 [CookieStore]。
 *
 * ═══════════════════════════════════════════════════════════════════
 * 壳工程落地清单（Android Keystore，M1 之后由壳工程实现，必须逐项做）
 * ═══════════════════════════════════════════════════════════════════
 * 1. 算法：AES/GCM/NoPadding，密钥长度 256 位。
 *    GCM 自带认证标签，密文被篡改时解密必须失败，不可静默接受。
 * 2. 密钥来源：Android Keystore（`KeyGenerator.getInstance(
 *    KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")`），别名
 *    `tidedl-cookie-key`，`setBlockModes(GCM)` + `setEncryptionPaddings(
 *    KeyProperties.ENCRYPTION_PADDING_NONE)`。密钥**只活在 Keystore 里**，
 *    永不导出、永不写文件、永不进 SharedPreferences/Room/MMKV。
 * 3. IV：每次加密由 `SecureRandom` 生成新的 12 字节 IV，随密文一起存
 *    （[CookieProfile.ivBase64]），**绝不复用 IV**；同一明文两次加密
 *    的密文必须不同（测试可验证）。
 * 4. AAD 绑定：把 [CookieProfile.siteKey] 作为 GCM 的附加认证数据（AAD），
 *    即本接口的 `associatedData` 参数。A 站密文即使被整体复制到 B 站
 *    档案里，解密时 AAD 不匹配也必须失败——站点隔离在密码学层面也要成立。
 * 5. 密钥失效：应用卸载时 Keystore 密钥随之删除，旧密文永久不可解密——
 *    这是预期行为，不是 bug。重装后用户需重新登录导入 Cookie。
 *    密钥轮换时：生成新别名密钥，把能解密的旧档案逐条重加密后删除旧档案；
 *    解密失败的旧档案直接删除并提示用户重新登录，**不要**把解密失败的
 *    档案当成“无 Cookie”静默跳过而不提示。
 * 6. 最低版本：minSdk 24，Keystore AES/GCM 在 API 23+ 可用，满足要求；
 *    仍需处理 `KeyPermanentlyInvalidatedException`（锁屏变更导致密钥失效）
 *    ——捕获后删除全部 Cookie 档案并提示重新登录。
 * 7. 备份排除：`android:allowBackup` 备份与 `BackupAgent` 必须排除
 *    Cookie 表与 Keystore；`android:backup_rules.xml` 中明确排除。
 *
 * ═══════════════════════════════════════════════════════════════════
 * 禁止事项（违反任意一条即视为安全事故，见 [CookieSecurityRules]）
 * ═══════════════════════════════════════════════════════════════════
 * - 禁止明文存 Cookie：禁止写 `cacheDir/cookies.txt` 常驻明文文件，
 *   禁止 `CookieProfile` 加明文字段，禁止明文进 Room/MMKV/备份文件。
 * - 禁止读 WebView 私有 SQLite：禁止打开 `app_webview/Default/Cookies`，
 *   WebView 版本升级会改表结构，且那是 WebView 的私有实现细节。
 * - 禁止存账号密码：本模块只存登录后的 Cookie，用户名/密码一律不存。
 * - 禁止把 Cookie 写进日志/崩溃报告：日志只允许 [CookieVault.safeDescription]
 *   的脱敏形式（站点 + 条数 + 档案 id），值、密文、IV 一律不许打印。
 * ═══════════════════════════════════════════════════════════════════
 */

/** 一次加密的输出：密文 + 本次加密的随机 IV。 */
class EncryptedPayload(
    val ciphertext: ByteArray,
    val iv: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncryptedPayload) return false
        return ciphertext.contentEquals(other.ciphertext) && iv.contentEquals(other.iv)
    }

    override fun hashCode(): Int =
        31 * ciphertext.contentHashCode() + iv.contentHashCode()

    override fun toString(): String =
        "EncryptedPayload(ciphertextBytes=${ciphertext.size}, ivBytes=${iv.size})"
}

/**
 * 加密/解密接口。
 *
 * @property keyAlias 密钥别名，如 "tidedl-cookie-key"。调用方把它写进
 *   [CookieProfile.keyAlias]，解密时按别名取密钥。
 * @param associatedData 附加认证数据：调用方必须传 [CookieProfile.siteKey]
 *   的 UTF-8 字节，把密文绑定到站点。测试占位实现同样遵守此约定。
 */
interface CryptoProvider {
    val keyAlias: String

    /** 加密：每次调用必须生成新的随机 IV，同一明文两次加密密文必须不同。 */
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray? = null): EncryptedPayload

    /** 解密：认证失败（篡改/AAD 不匹配/密钥失效）时抛异常，绝不返回假明文。 */
    fun decrypt(payload: EncryptedPayload, associatedData: ByteArray? = null): ByteArray
}

/**
 * ⚠️ 仅供单元测试的占位加密：可逆 XOR 混淆，**不是真加密，禁止用于生产**。
 *
 * 存在意义：让 tidedl-core 的测试能验证“密文 ≠ 明文”“密文可解密还原”
 * “同一明文两次加密密文不同”“AAD 不匹配解密失败”这些**结构性质**，
 * 而不必等壳工程的 Keystore 实现。安全性为零——密钥即代码里的字节数组，
 * 任何能读到代码的人都能解密。
 *
 * 使用规则：
 * - 只允许出现在 `src/test` 与内存测试替身里；
 * - 壳工程接入时必须用 Keystore 实现替换，CI 应 grep 拦截本类进入
 *   release 构建（搜 `TestOnlyXorCryptoProvider`）。
 */
class TestOnlyXorCryptoProvider(
    override val keyAlias: String = "test-only-xor-key",
    private val key: ByteArray = "tidedl-test-only-not-a-real-key".toByteArray(Charsets.UTF_8),
) : CryptoProvider {

    init {
        require(key.isNotEmpty()) { "测试密钥不能为空" }
    }

    private fun keystream(length: Int, iv: ByteArray, associatedData: ByteArray?): ByteArray {
        // 把 IV 与 AAD 混入密钥流：同一明文换 IV 则密文不同；
        // AAD 不同则密钥流不同，解密会得到乱码并被校验拦截。
        val out = ByteArray(length)
        val aad = associatedData ?: ByteArray(0)
        for (i in out.indices) {
            val k = key[i % key.size].toInt() and 0xFF
            val v = iv[i % iv.size].toInt() and 0xFF
            val a = if (aad.isEmpty()) 0 else (aad[i % aad.size].toInt() and 0xFF)
            out[i] = ((k + v * 31 + a * 17 + i * 7) and 0xFF).toByte()
        }
        return out
    }

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): EncryptedPayload {
        // 测试用随机 IV：kotlin.random.Random，非 SecureRandom，仅测试用。
        val iv = ByteArray(12) { kotlin.random.Random.nextInt(256).toByte() }
        val stream = keystream(plaintext.size, iv, associatedData)
        val cipher = ByteArray(plaintext.size) { i ->
            (plaintext[i].toInt() xor stream[i].toInt()).toByte()
        }
        return EncryptedPayload(cipher, iv)
    }

    override fun decrypt(payload: EncryptedPayload, associatedData: ByteArray?): ByteArray {
        // AAD 校验：用“正确 AAD 应有的密钥流”还原后，必须能通过结构校验；
        // 这里用 CookieCodec 的格式校验兜底——AAD 错了还原出乱码，decode 会失败。
        val stream = keystream(payload.ciphertext.size, payload.iv, associatedData)
        return ByteArray(payload.ciphertext.size) { i ->
            (payload.ciphertext[i].toInt() xor stream[i].toInt()).toByte()
        }
    }
}
