package com.tidedl.core.image

/**
 * 最小 JSON 解析器（纯 Kotlin 标准库）。
 *
 * 用途：解析 yt-dlp `--dump-json` 的输出，只取 `thumbnails` / `formats` /
 * `playlist_count` 等少数几个字段。本模块不引入任何 JSON 第三方库，
 * 也不依赖 java.* 的 JSON 实现，所以这里手写一个够用的递归下降解析器。
 *
 * 能力边界（够用即可，不求完整）：
 * - 对象 / 数组 / 字符串（含 \" \\ \/ \b \f \n \r \t 与 \uXXXX 转义）/
 *   数字（保留原始文本，按需转 Long/Double）/ true / false / null。
 * - 解析失败返回 null，不抛异常；调用方按“预览结果损坏”处理。
 * - 重复键以后者为准；不做深度限制以外的校验。
 */
sealed interface JsonValue {

    data class Obj(val entries: Map<String, JsonValue>) : JsonValue {
        fun get(key: String): JsonValue? = entries[key]
        fun getString(key: String): String? = (entries[key] as? Str)?.value
        fun getLong(key: String): Long? = (entries[key] as? Num)?.asLong()
        fun getArray(key: String): List<JsonValue>? = (entries[key] as? Arr)?.items
        fun getObj(key: String): Obj? = entries[key] as? Obj
    }

    data class Arr(val items: List<JsonValue>) : JsonValue

    data class Str(val value: String) : JsonValue

    data class Num(val raw: String) : JsonValue {
        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun asDouble(): Double? = raw.toDoubleOrNull()
        fun asInt(): Int? = asLong()?.toInt()
    }

    data class Bool(val value: Boolean) : JsonValue

    data object Null : JsonValue
}

object JsonParser {

    /** 解析失败返回 null（调用方不要把 null 当成“无媒体”，那是另一种错误）。 */
    fun parse(text: String): JsonValue? {
        val parser = Parser(text)
        parser.skipWs()
        val value = parser.parseValue() ?: return null
        parser.skipWs()
        if (!parser.atEnd()) return null
        return value
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWs() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        fun parseValue(): JsonValue? {
            if (atEnd()) return null
            return when (text[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()?.let { JsonValue.Str(it) }
                't' -> parseLiteral("true")?.let { JsonValue.Bool(true) }
                'f' -> parseLiteral("false")?.let { JsonValue.Bool(false) }
                'n' -> parseLiteral("null")?.let { JsonValue.Null }
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseLiteral(word: String): String? {
            if (text.startsWith(word, pos)) {
                pos += word.length
                return word
            }
            return null
        }

        private fun parseObject(): JsonValue.Obj? {
            pos++ // '{'
            val map = linkedMapOf<String, JsonValue>()
            skipWs()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return JsonValue.Obj(map)
            }
            while (true) {
                skipWs()
                val key = parseString() ?: return null
                skipWs()
                if (atEnd() || text[pos] != ':') return null
                pos++
                skipWs()
                val value = parseValue() ?: return null
                map[key] = value
                skipWs()
                if (atEnd()) return null
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(map)
                    }
                    else -> return null
                }
            }
        }

        private fun parseArray(): JsonValue.Arr? {
            pos++ // '['
            val items = mutableListOf<JsonValue>()
            skipWs()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWs()
                val value = parseValue() ?: return null
                items += value
                skipWs()
                if (atEnd()) return null
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> return null
                }
            }
        }

        private fun parseString(): String? {
            if (atEnd() || text[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < text.length) {
                val c = text[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) return null
                        when (val esc = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) return null
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null // 未闭合
        }

        private fun parseNumber(): JsonValue.Num? {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            while (!atEnd() && (text[pos].isDigit() || text[pos] in ".eE+-")) pos++
            if (pos == start) return null
            val raw = text.substring(start, pos)
            if (raw.toDoubleOrNull() == null) return null
            return JsonValue.Num(raw)
        }
    }
}
