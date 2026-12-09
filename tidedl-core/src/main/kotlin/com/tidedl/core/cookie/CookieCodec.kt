package com.tidedl.core.cookie

/**
 * Cookie 明文编解码：[CookieEntry] 列表 ↔ 字节数组。
 *
 * 只在内存里使用：编码结果立刻交给 [CryptoProvider.encrypt]，解码输入
 * 只来自 [CryptoProvider.decrypt]。编码后的字节**绝不直接落盘**。
 *
 * 格式（每行一条 Cookie，字段用制表符分隔）：
 * ```
 * domain \t path \t name \t value \t secure(0/1) \t httpOnly(0/1) \t expiresAtSeconds
 * ```
 * 名字/值/域名/路径中的 `%`、制表符、换行、回车先做百分号转义
 * （`%`→`%25`、`\t`→`%09`、`\n`→`%0A`、`\r`→`%0D`），
 * 因此任意合法 Cookie 值都能无损还原；解码时字段数不对或转义非法
 * 即抛 [IllegalArgumentException]，不返回半条损坏的 Cookie。
 */
object CookieCodec {

    private fun escape(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '%' -> sb.append("%25")
                '\t' -> sb.append("%09")
                '\n' -> sb.append("%0A")
                '\r' -> sb.append("%0D")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun unescape(escaped: String): String {
        val sb = StringBuilder(escaped.length)
        var i = 0
        while (i < escaped.length) {
            val ch = escaped[i]
            if (ch == '%') {
                require(i + 2 < escaped.length) { "Cookie 编码损坏：% 后缺少两位转义" }
                val code = when (escaped.substring(i + 1, i + 3)) {
                    "25" -> '%'
                    "09" -> '\t'
                    "0A" -> '\n'
                    "0D" -> '\r'
                    else -> throw IllegalArgumentException("Cookie 编码损坏：未知转义 %${escaped.substring(i + 1, i + 3)}")
                }
                sb.append(code)
                i += 3
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    /** 编码：Cookie 列表 → UTF-8 字节（调用方须立即加密，不得落盘）。 */
    fun encode(cookies: List<CookieEntry>): ByteArray {
        val text = cookies.joinToString("\n") { c ->
            listOf(
                escape(c.domain),
                escape(c.path),
                escape(c.name),
                escape(c.value),
                if (c.secure) "1" else "0",
                if (c.httpOnly) "1" else "0",
                c.expiresAtSeconds.toString(),
            ).joinToString("\t")
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    /** 解码：解密后的字节 → Cookie 列表；格式损坏时抛异常，不返回脏数据。 */
    fun decode(bytes: ByteArray): List<CookieEntry> {
        val text = bytes.toString(Charsets.UTF_8)
        if (text.isEmpty()) return emptyList()
        return text.split("\n").map { line ->
            val fields = line.split("\t")
            require(fields.size == 7) { "Cookie 编码损坏：期望 7 个字段，实际 ${fields.size} 个" }
            CookieEntry(
                domain = unescape(fields[0]),
                path = unescape(fields[1]),
                name = unescape(fields[2]),
                value = unescape(fields[3]),
                secure = when (fields[4]) {
                    "1" -> true
                    "0" -> false
                    else -> throw IllegalArgumentException("Cookie 编码损坏：secure 字段非法：${fields[4]}")
                },
                httpOnly = when (fields[5]) {
                    "1" -> true
                    "0" -> false
                    else -> throw IllegalArgumentException("Cookie 编码损坏：httpOnly 字段非法：${fields[5]}")
                },
                expiresAtSeconds = fields[6].toLongOrNull()
                    ?: throw IllegalArgumentException("Cookie 编码损坏：expires 字段非法：${fields[6]}"),
            )
        }
    }
}
