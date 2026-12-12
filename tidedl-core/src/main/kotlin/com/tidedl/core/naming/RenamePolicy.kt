package com.tidedl.core.naming

/**
 * 下载前改名口径（第九轮，借鉴 YTDLnis 元数据编辑设计思路自研）。
 *
 * 用户在配置页/格式页编辑的是最终文件名**主干**（不含扩展名）。
 * 改名只影响该任务：经 DownloadPreferences.newTitle
 * （yt-dlp `--replace-in-metadata title`）作用于输出模板的
 * `%(title)...`，并持久化到任务字段 customFileStem，暂停/继续/
 * 重启重建时恢复；不改全局模板，快速下载不强制改名。
 *
 * 安全与预算：
 * - 清理路径分隔符与非法字符（/ \ : * ? " < > | 与控制字符），
 *   防改名把文件写到子目录/路径穿越；清理后首尾点与空格去掉
 *   （避免隐藏文件与 Windows 式尾点问题）。
 * - 字节口径与 [FilenameBudget] 一致：默认模板标题预算 140B
 *   （`%(title).140B`），改名主干超 140 UTF-8 字节时按字节截断
 *   并明示截断后效果；自定义模板的守卫预算 150B 更宽，140B
 *   是保守口径，预览与实际一致（实际由模板 .140B 截断）。
 * - 空主干 = 不改名（用原标题），不是把文件名改成空。
 * - 图片任务/混合帖：改名只作用于视频主文件；图片目录名仍按
 *   帖子标题/ID 生成（见图片执行器），不跟随改名，避免图集
 *   目录与去重口径被改名扰动。UI 文案需明示。
 */
object RenamePolicy {

    /** 改名主干字节预算：与默认模板 `%(title).140B` 一致。 */
    const val STEM_BUDGET_BYTES = 140

    private val ILLEGAL = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    data class Evaluation(
        /** 清理非法字符后的主干（未截断）。 */
        val cleaned: String,
        /** 实际生效主干（按预算截断后）；空 = 不改名。 */
        val effective: String,
        /** 清理后主干的 UTF-8 字节数（截断前）。 */
        val cleanedBytes: Int,
        /** 生效主干的 UTF-8 字节数。 */
        val effectiveBytes: Int,
        /** 是否因超预算被截断。 */
        val truncated: Boolean,
        /** 清理是否改动了输入（非法字符/首尾点空格）。 */
        val sanitized: Boolean,
    ) {
        val isRename: Boolean get() = effective.isNotEmpty()
    }

    /** 清理非法字符：替换为下划线，控制字符删除，首尾点/空格去掉。 */
    fun sanitizeStem(input: String): String {
        val sb = StringBuilder()
        for (ch in input) {
            when {
                ch in ILLEGAL -> sb.append('_')
                ch.code < 0x20 || ch.code == 0x7F -> Unit // 控制字符直接丢
                else -> sb.append(ch)
            }
        }
        // 连续下划线/空格不合并（保留用户原意），只去首尾点与空格。
        return sb.toString().trim().trim('.').trim()
    }

    fun evaluate(input: String, budgetBytes: Int = STEM_BUDGET_BYTES): Evaluation {
        val cleaned = sanitizeStem(input)
        val cleanedBytes = FilenameBudget.utf8Bytes(cleaned)
        val effective = FilenameBudget.truncateUtf8(cleaned, budgetBytes).trimEnd().trimEnd('.')
        return Evaluation(
            cleaned = cleaned,
            effective = effective,
            cleanedBytes = cleanedBytes,
            effectiveBytes = FilenameBudget.utf8Bytes(effective),
            truncated = effective != cleaned,
            sanitized = cleaned != input.trim(),
        )
    }

    /**
     * 改名是否与原标题相同（相同则不算改名，入队时 newTitle 留空，
     * 避免无谓的 metadata 替换与任务 id 变化）。
     */
    fun isSameAsOriginal(input: String, originalTitle: String?): Boolean {
        if (originalTitle.isNullOrBlank()) return false
        return evaluate(input).effective == evaluate(originalTitle).effective
    }
}
