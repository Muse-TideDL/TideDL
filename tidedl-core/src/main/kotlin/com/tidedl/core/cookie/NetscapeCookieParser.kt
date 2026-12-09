package com.tidedl.core.cookie

/**
 * Netscape cookies.txt 解析器（Stage-0 Cookie 接入用）。
 *
 * 两个输入来源，都是壳工程从公开渠道拿到的文本，不碰 WebView 私有库：
 * 1. 用户手动粘贴的 Netscape 格式文本（CookieProfilesPage 的编辑框），
 *    经 [parseNetscape] 解析后走 CookieVault.importCookies 加密入库。
 * 2. WebView 登录后 `CookieManager.getCookie(url)` 返回的
 *    "name=value; name2=value2" 头，经 [parseCookieHeader] 解析后入库。
 *
 * 解析失败的行/段一律跳过并计数，不抛异常、不返回脏数据；调用方用
 * skipped 判断是否要提示用户“部分 Cookie 无法识别”。
 */
object NetscapeCookieParser {

    data class ParseOutcome(val entries: List<CookieEntry>, val skipped: Int)

    /**
     * 解析 Netscape cookies.txt 文本：每行 7 个制表符字段
     * `domain \t flag \t path \t secure \t expires \t name \t value`。
     * `#` 开头为注释（`#HttpOnly_` 前缀的域名表示 httpOnly）。
     * 字段不足 7 个、域名/名字为空、过期时间不是数字的行跳过。
     */
    fun parseNetscape(text: String): ParseOutcome {
        val entries = mutableListOf<CookieEntry>()
        var skipped = 0
        for (rawLine in text.lines()) {
            val line = rawLine.trimEnd('\r', '\n')
            if (line.isBlank() || line.startsWith("#") && !line.startsWith("#HttpOnly_")) {
                continue
            }
            var httpOnly = false
            var body = line
            if (body.startsWith("#HttpOnly_")) {
                httpOnly = true
                body = body.removePrefix("#HttpOnly_")
            }
            val fields = body.split('\t')
            if (fields.size < 7) {
                skipped++
                continue
            }
            val domain = fields[0].trim()
            val path = fields[2].trim().ifBlank { "/" }
            val secure = fields[3].trim().equals("TRUE", ignoreCase = true)
            val expires = fields[4].trim().toLongOrNull()
            val name = fields[5].trim()
            val value = fields[6]
            if (domain.isBlank() || name.isBlank() || expires == null) {
                skipped++
                continue
            }
            if (name.any { it == '\t' || it == '\n' || it == '\r' } ||
                value.any { it == '\t' || it == '\n' || it == '\r' }
            ) {
                skipped++
                continue
            }
            entries += CookieEntry(
                name = name,
                value = value,
                domain = domain,
                path = path,
                secure = secure,
                httpOnly = httpOnly,
                expiresAtSeconds = expires,
            )
        }
        return ParseOutcome(entries, skipped)
    }

    /**
     * 解析 `CookieManager.getCookie(url)` 返回的请求头：
     * `name=value; name2=value2`（值里可含 `=`，只按第一个 `=` 切分）。
     * 头里没有域名/路径/过期信息：域名用调用方传入的 host，路径默认为 `/`，
     * 过期写 0（会话 Cookie）。名字为空的段跳过。
     */
    fun parseCookieHeader(header: String, domain: String): ParseOutcome {
        val entries = mutableListOf<CookieEntry>()
        var skipped = 0
        if (domain.isBlank()) return ParseOutcome(emptyList(), 0)
        for (segment in header.split(';')) {
            val part = segment.trim()
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            if (eq <= 0) {
                skipped++
                continue
            }
            val name = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (name.isBlank()) {
                skipped++
                continue
            }
            entries += CookieEntry(
                name = name,
                value = value,
                domain = domain,
                path = "/",
                secure = false,
                httpOnly = false,
                expiresAtSeconds = 0,
            )
        }
        return ParseOutcome(entries, skipped)
    }
}
