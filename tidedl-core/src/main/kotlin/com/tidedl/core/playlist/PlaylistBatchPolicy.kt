package com.tidedl.core.playlist

import com.tidedl.core.naming.FilenameBudget

/**
 * 播放列表批量编辑口径（第九轮，借鉴 YTDLnis 播放列表设计思路自研）。
 *
 * 只做 entries 实际有的数据：标题/时长/作者（uploader/channel）
 * 一定有（可能为空）；日期仅当 yt-dlp flat entries 带
 * timestamp/upload_date 时才有，缺日期的条目排序时沉底，
 * 不假装有日期。批量设置只影响本次入队的选中项：经每任务的
 * DownloadPreferences 副本与任务字段（videoResolutionCode /
 * audioQualityCode / outputTemplateOverride 等）落地，
 * 不写全局偏好；暂停/继续/重启重建时按任务字段恢复。
 */
object PlaylistBatchPolicy {

    /** 排序字段；DATE 仅在至少一条 entry 有日期时 UI 才展示。 */
    enum class SortField { ORIGINAL, TITLE, DURATION, AUTHOR, DATE }

    /** 排序用条目视图（index 为播放列表原始序号，从 1 起）。 */
    data class EntryInfo(
        val index: Int,
        val title: String?,
        val author: String?,
        val durationSec: Double?,
        /** 上传时间 epoch 秒；yt-dlp 没给时为 null。 */
        val dateEpochSec: Long?,
    )

    fun hasAnyDate(entries: List<EntryInfo>): Boolean =
        entries.any { it.dateEpochSec != null }

    /**
     * 排序：空值（无标题/作者/时长/日期）一律沉底，不分升降序；
     * 同值保持原始序号序（稳定）。ORIGINAL 忽略 ascending。
     */
    fun sorted(
        entries: List<EntryInfo>,
        field: SortField,
        ascending: Boolean = true,
    ): List<EntryInfo> {
        if (field == SortField.ORIGINAL) return entries.sortedBy { it.index }
        val comparator = Comparator<EntryInfo> { a, b ->
            val cmp = when (field) {
                SortField.TITLE -> compareNullable(a.title?.lowercase(), b.title?.lowercase())
                SortField.AUTHOR -> compareNullable(a.author?.lowercase(), b.author?.lowercase())
                SortField.DURATION -> compareNullable(a.durationSec, b.durationSec)
                SortField.DATE -> compareNullable(a.dateEpochSec, b.dateEpochSec)
                SortField.ORIGINAL -> 0
            }
            when {
                cmp != 0 -> if (ascending || isNullSide(a, b, field)) cmp else -cmp
                else -> a.index.compareTo(b.index)
            }
        }
        return entries.sortedWith(comparator)
    }

    private fun <T : Comparable<T>> compareNullable(a: T?, b: T?): Int = when {
        a == null && b == null -> 0
        a == null -> 1 // 空值沉底
        b == null -> -1
        else -> a.compareTo(b)
    }

    /** 任一侧为空时不翻转方向，保证空值在升/降序都沉底。 */
    private fun isNullSide(a: EntryInfo, b: EntryInfo, field: SortField): Boolean = when (field) {
        SortField.TITLE -> a.title == null || b.title == null
        SortField.AUTHOR -> a.author == null || b.author == null
        SortField.DURATION -> a.durationSec == null || b.durationSec == null
        SortField.DATE -> a.dateEpochSec == null || b.dateEpochSec == null
        SortField.ORIGINAL -> false
    }

    /**
     * 本次批量设置。null = 不改（沿用当前偏好）：
     * - extractAudio：批量改下载类型（视频/音频）。
     * - videoResolutionCode / audioQualityCode：沿用现有偏好代码体系
     *   （分辨率 0=最佳 1=2160p … 6=360p；音频码率 0=最佳，
     *   见 PreferenceUtil），只写任务副本不写全局。
     * - playlistSubdir：保存到播放列表名子目录（yt-dlp
     *   `%(playlist).150B/` 前缀，与既有 subdirectoryPlaylistTitle
     *   同口径）。
     * - indexPrefix：文件名前加序号前缀 `001 - `（playlist_index）。
     */
    data class BatchOptions(
        val extractAudio: Boolean? = null,
        val videoResolutionCode: Int? = null,
        val audioQualityCode: Int? = null,
        val playlistSubdir: Boolean = false,
        val indexPrefix: Boolean = false,
    ) {
        val isNoop: Boolean
            get() = extractAudio == null && videoResolutionCode == null &&
                audioQualityCode == null && !playlistSubdir && !indexPrefix
    }

    /**
     * 由基础输出模板生成本次批量模板：子目录前缀 + 序号前缀。
     * 结果仍过 [FilenameBudget.guardOutputTemplate]（下载执行前
     * DownloadUtil 也会再守卫一次，双保险不冲突）。
     * 基础模板为空时用默认 `%(title).140B.%(ext)s`。
     */
    fun outputTemplateFor(baseTemplate: String, options: BatchOptions): String {
        var template = baseTemplate.ifBlank { "%(title).140B.%(ext)s" }
        if (options.indexPrefix && !template.contains("%(playlist_index)")) {
            // 序号只加在最后一段（文件名段）开头，不加到目录段。
            val slash = template.lastIndexOf('/')
            template = if (slash >= 0) {
                template.substring(0, slash + 1) + "%(playlist_index)03d - " +
                    template.substring(slash + 1)
            } else {
                "%(playlist_index)03d - $template"
            }
        }
        if (options.playlistSubdir && !template.contains("%(playlist)")) {
            template = "%(playlist).150B/$template"
        }
        return FilenameBudget.guardOutputTemplate(template)
    }

    /** 批量设置是否改变了模板（决定是否写 outputTemplateOverride）。 */
    fun templateChanged(baseTemplate: String, options: BatchOptions): Boolean =
        outputTemplateFor(baseTemplate, options) !=
            FilenameBudget.guardOutputTemplate(baseTemplate.ifBlank { "%(title).140B.%(ext)s" })
}
