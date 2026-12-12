package com.tidedl.core.naming

/**
 * 文件名模板实时预览（第八轮，借鉴 YTDLnis 模板预览的设计思路，自研）。
 *
 * 编辑输出模板时，用一条中文长标题示例即时渲染最终文件名，让用户在
 * 保存前就看到字节截断后的效果。渲染口径与真实下载一致：先过
 * [FilenameBudget.guardOutputTemplate]（长文本总预算 150 字节），再按
 * yt-dlp 占位符语义替换示例字段（`.NB` 按 UTF-8 字节截、`.Ns` 按
 * 字符截）。未知字段用字段名占位并在结果里列出，不假装知道其值。
 */
object FilenamePreview {

    /** 示例长中文标题（复刻第四轮事故形态：长到必然触发截断）。 */
    const val SAMPLE_TITLE: String =
        "时常都觉得自己好没用 什么事都无法做到 无法控制 好的就珍惜 " +
            "坏的做什么都不能改变 从小到大什么事都不能自己掌控 " +
            "只能服从别人的意志 这是一个很长很长的中文标题示例用来预览截断效果"

    val SAMPLE_FIELDS: Map<String, String> = mapOf(
        "title" to SAMPLE_TITLE,
        "fulltitle" to SAMPLE_TITLE,
        "alt_title" to SAMPLE_TITLE,
        "uploader" to "示例作者",
        "channel" to "示例频道",
        "creator" to "示例作者",
        "artist" to "示例艺人",
        "album" to "示例专辑",
        "track" to "示例曲目",
        "playlist" to "示例播放列表",
        "playlist_title" to "示例播放列表",
        "playlist_uploader" to "示例作者",
        "section_title" to "示例章节",
        "chapter" to "示例章节",
        "id" to "2130906662970253312",
        "ext" to "mp4",
        "format_id" to "fhls-audio-128000-Audio",
        "upload_date" to "20261212",
        "playlist_index" to "3",
        "section_number" to "2",
        "duration" to "183",
        "view_count" to "12345",
        "extractor" to "twitter",
        "extractor_key" to "Twitter",
    )

    data class Preview(
        /** 渲染后的完整相对路径（可能含目录段）。 */
        val renderedPath: String,
        /** 最后一段文件名。 */
        val fileName: String,
        /** 文件名 UTF-8 字节数。 */
        val fileNameBytes: Int,
        /** 是否超过 255 字节上限（守卫后仍超 = 模板字面量太长等）。 */
        val overLimit: Boolean,
        /** 有字段被截断（示例值比渲染结果长）。 */
        val truncated: Boolean,
        /** 守卫改写后的模板（与输入不同说明预算生效）。 */
        val guardedTemplate: String,
        /** 示例里没有的未知字段名。 */
        val unknownFields: List<String>,
    )

    private val PLACEHOLDER = Regex("""%\(([^)]+)\)(?:\.(\d+)([Bs])|([a-zA-Z%]))""")

    fun render(
        template: String,
        fields: Map<String, String> = SAMPLE_FIELDS,
    ): Preview {
        val guarded = FilenameBudget.guardOutputTemplate(template)
        val unknown = linkedSetOf<String>()
        var truncated = false
        val rendered = PLACEHOLDER.replace(guarded) { m ->
            val expr = m.groupValues[1]
            // 回退列表 title,uploader / 默认值 field|默认：取第一个有示例的。
            val candidates = expr.split(',', '|').map { it.trim() }
            val field = candidates.firstOrNull { it in fields }
            val rawValue: String = when {
                field != null -> fields.getValue(field)
                candidates.size > 1 && candidates.last().isNotBlank() &&
                    candidates.last() !in fields -> candidates.last()
                else -> {
                    unknown += candidates.firstOrNull().orEmpty()
                    "<${candidates.firstOrNull().orEmpty()}>"
                }
            }
            val limit = m.groupValues[2].toIntOrNull()
            val kind = m.groupValues[3]
            val value = when {
                limit == null -> rawValue
                kind == "B" -> FilenameBudget.truncateUtf8(rawValue, limit)
                else -> rawValue.take(limit)
            }
            if (value.length < rawValue.length) truncated = true
            value
        }.replace("%%", "%")
        val fileName = rendered.substringAfterLast('/')
        val bytes = FilenameBudget.utf8Bytes(fileName)
        return Preview(
            renderedPath = rendered,
            fileName = fileName,
            fileNameBytes = bytes,
            overLimit = bytes > FilenameBudget.MAX_FILENAME_BYTES,
            truncated = truncated,
            guardedTemplate = guarded,
            unknownFields = unknown.filter { it.isNotBlank() },
        )
    }
}
