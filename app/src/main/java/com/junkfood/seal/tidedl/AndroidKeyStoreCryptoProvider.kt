package com.junkfood.seal.tidedl

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.tidedl.core.cookie.CryptoProvider
import com.tidedl.core.cookie.EncryptedPayload
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "TideDlKeystore"

/**
 * Cookie 加密的真实实现（Android Keystore，AES/GCM/NoPadding，256 位）。
 *
 * 逐项对照 tidedl-core `CryptoProvider` 文件头的 7 步清单：
 * 1. 算法 AES/GCM/NoPadding，密钥 256 位；GCM 自带认证标签，密文被篡改
 *    时解密抛异常，绝不返回假明文。
 * 2. 密钥只活在 Keystore 里（别名 [KEY_ALIAS]），永不导出、永不写文件。
 * 3. IV：每次加密由 SecureRandom 生成新的 12 字节 IV，随密文一起存。
 * 4. AAD：调用方传的 associatedData（vault 传 siteKey），跨站复用密文
 *    会解密失败。
 * 5. 应用卸载时密钥随之删除，旧密文永久不可解密——预期行为，重装后
 *    需重新登录。密钥轮换未实现（阶段 1 待办）：轮换时需重加密旧档案。
 * 6. KeyPermanentlyInvalidatedException（锁屏变更导致密钥失效）：
 *    捕获后删除失效密钥并抛 IllegalStateException，调用方应随后
 *    清空 vault 档案并提示用户重新登录。
 * 7. 备份排除：加密后的档案存在普通 SharedPreferences 里，`allowBackup`
 *    备份会带走密文，但 Keystore 主密钥不参与备份，恢复后的密文无法
 *    解密（安全，但需重新登录）；备份排除规则是阶段 1 待办。
 */
class AndroidKeyStoreCryptoProvider : CryptoProvider {

    override val keyAlias: String = KEY_ALIAS

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    private fun deleteKey() {
        runCatching {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                .deleteEntry(KEY_ALIAS)
        }.onFailure { Log.w(TAG, "删除失效密钥失败", it) }
    }

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): EncryptedPayload {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            if (associatedData != null) cipher.updateAAD(associatedData)
            val ciphertext = cipher.doFinal(plaintext)
            return EncryptedPayload(ciphertext = ciphertext, iv = cipher.iv)
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            deleteKey()
            throw IllegalStateException("Cookie 加密密钥已失效（锁屏变更），请重新登录后再次导入 Cookie", e)
        }
    }

    override fun decrypt(payload: EncryptedPayload, associatedData: ByteArray?): ByteArray {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, payload.iv)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), spec)
            if (associatedData != null) cipher.updateAAD(associatedData)
            return cipher.doFinal(payload.ciphertext)
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            deleteKey()
            throw IllegalStateException("Cookie 加密密钥已失效（锁屏变更），请重新登录后再次导入 Cookie", e)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw IllegalStateException("Cookie 密文校验失败（可能被篡改或站点不匹配），请重新登录后再次导入 Cookie", e)
        }
    }

    companion object {
        const val KEY_ALIAS: String = "tidedl-cookie-key"
        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
        private const val TRANSFORMATION: String = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS: Int = 256
        private const val GCM_TAG_BITS: Int = 128
    }
}
