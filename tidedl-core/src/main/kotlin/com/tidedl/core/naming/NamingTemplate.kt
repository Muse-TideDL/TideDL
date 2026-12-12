package com.tidedl.core.naming

/**
 * 命名归档模板（计划书第 4 章“命名与归档（默认即好用）”）。
 *
 * 默认模板（计划书原文）：
 * - 视频：`{作者}/{日期} {标题} [{清晰度}].{ext}`
 * - 图集：`{站点}/{作者}/{帖子ID}/{序号}.{ext}`
 *
 * 本文件是纯 Kotlin，不碰文件系统：[resolveUniquePath] 只拿一个
 * “已存在路径集合”做同名判断，调用方（MediaStore / SAF 写入处）
 * 把真实目录的已有文件列出来传进来即可。
 *
 * 安全规则：
 * - 非法字符（Windows / Android 通用禁集 `\/:*?"<>|` 与控制字符）→ `_`。
 * - 段首尾的空格与 `.` 去掉（Windows 会静默截断尾点，易丢文件）。
 * - 单个路径段（目录名/文件名不含扩展名）最长
 *   [FilenameBudget.MAX_SEGMENT_BYTES] **字节**（第四轮修复：100 字符的
 *   中文段有 300 字节，同样会撞 255 字节上限），截断时保留扩展名，
 *   且不劈开多字节字符/代理对。
 * - 标题/作者为空时用占位（"未知标题"/"未知作者"），不生成空目录名。
 */
object NamingTemplate {

    const val VIDEO_TEMPLATE = "{author}/{date} {title} [{quality}].{ext}"
    const val AUDIO_TEMPLATE = "{author}/{date} {title}.{ext}"
    const val GALLERY_TEMPLATE = "{site}/{author}/{postId}/{indexPadded}.{ext}"
    const val PLAYLIST_TEMPLATE = "{author}/{title}/{indexPadded} {itemTitle}.{ext}"

    /** 单个路径段最长字节数；超过则截断并加 "…"。见 [FilenameBudget]。 */
    const val MAX_SEGMENT_BYTES = FilenameBudget.MAX_SEGMENT_BYTES

    /** 占位符 → 值的映射键。调用方按需提供，缺失的键渲染为空（再清理）。 */
    data class Vars(
        val author: String? = null,
        /** 上传/发布日期，建议 "yyyy-MM-dd"；也接受 "yyyyMMdd"（自动转换）。 */
        val date: String? = null,
        val title: String? = null,
        val quality: String? = null,
        val ext: String? = null,
        val site: String? = null,
        val postId: String? = null,
        /** 图集序号，从 1 开始。 */
        val index: Int? = null,
        val itemTitle: String? = null,
    ) {
        /** 序号补零到 3 位，如 7 → "007"（图集/播放列表排序用）。 */
        val indexPadded: String? get() = index?.toString()?.padStart(3, '0')
    }

    private val ILLEGAL_CHARS = Regex("""[/\\:*?"<>|]""")
    private val CONTROL_CHARS = Regex("""[\u0000-\u001F\u007F]""")

    /** 清理单个路径段：去非法字符/控制字符、压空白、去首尾空格与点。 */
    fun sanitizeComponent(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw
            .replace(Regex("[\\t\\n\\r]"), " ")
            .replace(ILLEGAL_CHARS, "_")
            .replace(CONTROL_CHARS, "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', ' ')
        // 连续下划线合并，避免 "a___b" 这种难看的名字。
        cleaned = cleaned.replace(Regex("_{2,}"), "_")
        return cleaned
    }

    /** 截断单个路径段到 [maxBytes] 字节（UTF-8），截断处加 "…"（占 3 字节）。 */
    fun truncateSegment(segment: String, maxBytes: Int = MAX_SEGMENT_BYTES): String {
        if (FilenameBudget.utf8Bytes(segment) <= maxBytes) return segment
        return FilenameBudget.truncateUtf8(segment, maxBytes - 3) + "…"
    }

    /** 把 "20261206" / "2026/12/06" 统一成 "2026-12-06"；已是该格式则原样返回。 */
    fun normalizeDate(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val digits = raw.filter { it.isDigit() }
        if (digits.length == 8) {
            return "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
        }
        return raw.trim()
    }

    /**
     * 渲染模板。未知占位符保持原样（便于调用方发现拼写错误），
     * 已知占位符缺失时按空处理，随后清理空段与多余空格。
     * 返回相对路径（不含根目录），段与段之间用 "/" 连接。
     */
    fun render(template: String, vars: Vars): String {
        val values = mapOf(
            "author" to (vars.author?.takeIf { it.isNotBlank() } ?: "未知作者"),
            "date" to (normalizeDate(vars.date) ?: ""),
            "title" to (vars.title?.takeIf { it.isNotBlank() } ?: "未知标题"),
            "quality" to (vars.quality ?: ""),
            "ext" to (vars.ext?.trimStart('.') ?: ""),
            "site" to (vars.site ?: ""),
            "postId" to (vars.postId ?: ""),
            "index" to (vars.index?.toString() ?: ""),
            "indexPadded" to (vars.indexPadded ?: ""),
            "itemTitle" to (vars.itemTitle ?: ""),
        )
        var rendered = template
        for ((key, value) in values) {
            rendered = rendered.replace("{$key}", sanitizeComponent(value))
        }
        // 清理渲染后留下的空段："作者/ 标题 [].mp4" 这类情况。
        val segments = rendered.split("/")
            .map { it.trim() }
            .map { segment ->
                var s = segment
                // "[] "、"()" 这类空括号占位去掉；"标题 []" → "标题"。
                s = s.replace(Regex("""\s*\[\s*\]"""), "")
                    .replace(Regex("""\s*\(\s*\)"""), "")
                    .trim()
                // 文件名段（含扩展名）单独处理：截断时保留扩展名。
                val dot = s.lastIndexOf('.')
                if (dot > 0 && dot < s.length - 1) {
                    val name = truncateSegment(s.substring(0, dot))
                    val ext = s.substring(dot + 1)
                    "$name.$ext"
                } else {
                    truncateSegment(s)
                }
            }
            .filter { it.isNotEmpty() && it != "." }
        return segments.joinToString("/")
    }

    /** 视频默认路径：`{作者}/{日期} {标题} [{清晰度}].{ext}`。 */
    fun videoPath(vars: Vars): String = render(VIDEO_TEMPLATE, vars)

    /** 音频默认路径：`{作者}/{日期} {标题}.{ext}`。 */
    fun audioPath(vars: Vars): String = render(AUDIO_TEMPLATE, vars)

    /** 图集默认路径：`{站点}/{作者}/{帖子ID}/{序号}.{ext}`。 */
    fun galleryPath(vars: Vars): String = render(GALLERY_TEMPLATE, vars)

    /**
     * 同名加序号：`base` 已存在时依次试 `name (2).ext`、`name (3).ext`……
     * [existingPaths] 是调用方提供的“目标目录下已存在相对路径”集合
     * （大小写敏感与否由调用方按文件系统决定，这里按原样比较）。
     * 返回保证不在集合中的路径。
     */
    fun resolveUniquePath(base: String, existingPaths: Set<String>): String {
        if (base !in existingPaths) return base
        val slash = base.lastIndexOf('/')
        val dir = if (slash >= 0) base.substring(0, slash + 1) else ""
        val file = if (slash >= 0) base.substring(slash + 1) else base
        val dot = file.lastIndexOf('.')
        val name = if (dot > 0) file.substring(0, dot) else file
        val ext = if (dot > 0) file.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = "$dir$name ($n)$ext"
            if (candidate !in existingPaths) return candidate
            n++
        }
    }

    /**
     * 示例（供设置页“实时预览示例”与 README 用）：
     * - 视频：`Kurzgesagt/2026-12-06 宇宙的尽头 [1080p].mp4`
     * - 图集：`pixiv/米山舞/12345678/001.jpg`
     */
    fun examples(): Map<String, String> = mapOf(
        "视频" to videoPath(
            Vars(author = "Kurzgesagt", date = "20261206", title = "宇宙的尽头", quality = "1080p", ext = "mp4"),
        ),
        "音频" to audioPath(
            Vars(author = "播客小站", date = "2026-12-01", title = "第 42 期：深夜电台", ext = "mp3"),
        ),
        "图集" to galleryPath(
            Vars(site = "pixiv", author = "米山舞", postId = "12345678", index = 1, ext = "jpg"),
        ),
    )
}
