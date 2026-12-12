package com.tidedl.core.naming

/**
 * 文件名**字节**预算守卫（第四轮修复，2026-12-12）。
 *
 * 背景：用户真机下载长中文标题 X 视频失败，`Errno 36 File name too long`。
 * 当时模板是 `%(title).200B [%(id)s].%(ext)s`：yt-dlp 的 `.200B` 确实按
 * UTF-8 字节把标题截到 200 字节，但之后还要拼上 ` [2130906662970253312]`
 * （22 字节）、yt-dlp 合并分轨时插入的格式后缀
 * `.fhls-audio-128000-Audio.mp4`（28 字节）、分片下载的
 * `.part-Frag10.part`（17 字节），总计 267 字节，超过文件系统
 * 单文件名 255 字节上限。中文一字 3 字节，按字符数截断远远不够。
 *
 * 为什么不用 yt-dlp 的 `--trim-filenames`：实测（随包 yt-dlp 2026.12.06
 * 源码 `YoutubeDL._prepare_filename`）它是**字符**截断
 * （`no_ext[:trim_file_name]`），100 字符的中文名仍有 226 字节；压到
 * 能保证字节数的值（≤70 字符）又会把 ASCII 标题和末尾的 `[id]` 一起截掉。
 * 所以走模板字节预算：长文本字段统一改写为 `%(field).NB`（yt-dlp 按
 * UTF-8 字节截断，且不劈开多字节字符，已用随包二进制实测），
 * 每段长文本总预算 [TEXT_BUDGET_BYTES]，其余 105 字节留给
 * ` [id]`、`.f<format_id>`、`.ext`、`.part-FragNNNNN.part`、
 * 字幕 `.zh-Hans.srt`、缩略图等 yt-dlp 后追加的后缀。
 *
 * 自定义模板兜底：[guardOutputTemplate] 在下载执行前改写用户模板——
 * 无上限的长文本字段加上字节上限、过大的 `.NB`/`.Ns` 压到预算内
 * （`.Ns` 是字符截断，统一换成同数值的 `.NB`，ASCII 行为不变、
 * 中文不再溢出）、同一路径段里多个长文本字段按水位法分摊预算，
 * 避免 `%(uploader)s - %(title)s` 两段各 150 字节叠加溢出。
 * `[%(id)s]`、`%(ext)s` 等短字段不改，保证 id 完整保留。
 */
object FilenameBudget {

    /** 文件系统单文件名上限（ext4 / Android 外置存储均为 255 字节）。 */
    const val MAX_FILENAME_BYTES = 255

    /**
     * 每个路径段里长文本字段（title/uploader/playlist 等）的总字节预算。
     * 255 - 150 = 105 字节预留给 yt-dlp 后追加后缀：
     * ` [id]`（X 的 19 位 id 约 22 字节，长 UUID 约 39）、
     * `.f<format_id>`（实测 `.fhls-audio-128000-Audio` 25 字节）、
     * `.ext`、`.part-FragNNNNN.part`（≤21 字节）、字幕语言后缀等。
     * 真实事故用例：150 + 22 + 28 + 17 = 217 字节，余量 38。
     */
    const val TEXT_BUDGET_BYTES = 150

    /** [NamingTemplate] 单段（含目录名）字节上限，留余量给扩展名与同名序号。 */
    const val MAX_SEGMENT_BYTES = 180

    /** 可能很长的文本字段；不在表内的字段（id/ext/format_id 等）不改写。 */
    private val LONG_TEXT_FIELDS = setOf(
        "title", "fulltitle", "alt_title", "uploader", "channel", "creator",
        "artist", "album_artist", "album", "track", "playlist",
        "playlist_title", "playlist_uploader", "section_title", "chapter",
        "series", "episode", "season", "description",
    )

    // %(field) / %(field).200B / %(field).50s / %(field)03d 等占位符。
    // field 内部可含回退列表（title,uploader）、默认值（field|默认）等。
    // 注意 yt-dlp 语法：%(title).200B 的 B 本身就是转换符（按字节截断），
    // 后面没有额外的 s；%(title)s / %(id)s 则是无精度的转换符。
    private val PLACEHOLDER = Regex("""%\(([^)]+)\)(?:\.(\d+)([Bs])|([a-zA-Z%]))""")

    /** UTF-8 字节数。 */
    fun utf8Bytes(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    /**
     * 按 UTF-8 字节截断，不劈开代理对/多字节字符。
     * [maxBytes] 小于等于 0 时返回空串。
     */
    fun truncateUtf8(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (utf8Bytes(s) <= maxBytes) return s
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val cpBytes = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (used + cpBytes > maxBytes) break
            sb.appendCodePoint(cp)
            used += cpBytes
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private fun isLongTextField(fieldExpr: String): Boolean {
        // 回退列表 title,uploader / 带默认值 title|无标题 / 转换 title>... 任一命中即算长文本。
        return fieldExpr.split(',', '|', '>', ':', '&')
            .map { it.trim() }
            .any { it in LONG_TEXT_FIELDS }
    }

    /**
     * 改写 yt-dlp 输出模板，使每个路径段的长文本总字节数不超过
     * [TEXT_BUDGET_BYTES]（扣除段内字面量字节）。已合规的模板原样返回，
     * 因此对默认模板和用户已设好的短模板无副作用；旧版默认模板
     * `%(title).200B [%(id)s].%(ext)s`（可能已存进偏好）会被压到 150B。
     */
    fun guardOutputTemplate(template: String): String {
        if (template.isBlank()) return template
        return template.split('/').joinToString("/") { guardSegment(it) }
    }

    private fun guardSegment(segment: String): String {
        val matches = PLACEHOLDER.findAll(segment).toList()
        val longMatches = matches.filter { isLongTextField(it.groupValues[1]) }
        if (longMatches.isEmpty()) return segment

        // 段内字面量（占位符之外的文字）先占预算；短占位符（id/ext 等）
        // 由 TEXT_BUDGET 之外的 105 字节预留覆盖，这里不计。
        val literalBytes = utf8Bytes(PLACEHOLDER.replace(segment, ""))
        val budget = (TEXT_BUDGET_BYTES - literalBytes).coerceAtLeast(30)

        // 每个长字段的期望上限：无上限 → 预算；.NB/.Ns → min(N, 预算)。
        val desired = longMatches.map { m ->
            val n = m.groupValues[2].toIntOrNull()
            if (n == null) budget else minOf(n, budget)
        }
        val caps = waterFill(desired, budget)

        var index = 0
        return PLACEHOLDER.replace(segment) { m ->
            if (!isLongTextField(m.groupValues[1])) {
                m.value
            } else {
                val cap = caps[index++]
                "%(${m.groupValues[1]}).${cap}B"
            }
        }
    }

    /**
     * 水位法分摊：找最大水位 L 使 sum(min(desired_i, L)) <= budget，
     * 每项上限 = min(desired_i, L)。小字段保留原值，大字段被压平，
     * 不会把用户设的小上限反向放大。
     */
    private fun waterFill(desired: List<Int>, budget: Int): List<Int> {
        if (desired.sum() <= budget) return desired
        var lo = 0
        var hi = budget
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (desired.sumOf { minOf(it, mid) } <= budget) lo = mid else hi = mid - 1
        }
        return desired.map { minOf(it, lo) }
    }
}
