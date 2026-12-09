package com.tidedl.core.cookie

/**
 * 最小 Base64 编解码（纯 Kotlin 标准库，不用 `java.util.Base64`）。
 *
 * 用途：把 [EncryptedPayload] 的密文/IV 转成字符串存进 [CookieProfile]
 * （Room TEXT 列友好，也让 data class 的 equals/hashCode 正常工作，
 * 避免 ByteArray 字段的引用相等陷阱）。
 * 使用无填充的标准字母表；解码时遇到非法字符抛 [IllegalArgumentException]。
 */
internal object Base64Util {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val REVERSE = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, ch -> table[ch.code] = index }
    }

    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(ALPHABET[(b0 ushr 2) and 0x3F])
            sb.append(ALPHABET[((b0 and 0x03) shl 4) or ((b1 ushr 4) and 0x0F)])
            if (i + 1 < bytes.size) sb.append(ALPHABET[((b1 and 0x0F) shl 2) or ((b2 ushr 6) and 0x03)])
            if (i + 2 < bytes.size) sb.append(ALPHABET[b2 and 0x3F])
            i += 3
        }
        return sb.toString()
    }

    fun decode(text: String): ByteArray {
        require(text.all { it.code < 128 && REVERSE[it.code] >= 0 }) {
            "Base64 解码失败：含非法字符"
        }
        require(text.length % 4 != 1) { "Base64 解码失败：长度非法" }
        val out = ByteArray(text.length * 3 / 4)
        var outPos = 0
        var i = 0
        while (i < text.length) {
            val c0 = REVERSE[text[i].code]
            val c1 = REVERSE[text[i + 1].code]
            out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            if (i + 2 < text.length) {
                val c2 = REVERSE[text[i + 2].code]
                out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
                if (i + 3 < text.length) {
                    val c3 = REVERSE[text[i + 3].code]
                    out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
                }
            }
            i += 4
        }
        return out.copyOf(outPos)
    }
}
