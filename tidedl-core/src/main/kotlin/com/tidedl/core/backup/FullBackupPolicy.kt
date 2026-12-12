package com.tidedl.core.backup

import com.tidedl.core.queue.FailedLinkPolicy
import com.tidedl.core.queue.FailedLinkRecord

/**
 * 全量备份策略（第八轮，借鉴 YTDLnis 备份恢复的设计思路，自研实现）。
 *
 * 红线（R2 加密禁令的延伸）：
 * - Cookie 明文、密文、IV、密钥别名**绝不进备份文件**。备份里只允许
 *   [CookieMetadata]：站点、档案名、条数、保存/过期时间。恢复后用户需
 *   重新登录或重新导入 Cookie，app 层必须明示。
 * - 设置只备份白名单键：目录路径、SD 卡 URI、代理 URL（可能含账号
 *   密码）、User-Agent 自定义串、任务列表、失败链接原始存储键等
 *   设备相关/敏感键一律不进备份，导入时即使文件里有也丢弃。
 * - 备份带格式版本号；导入先校验版本与结构，校验不过不许动现有数据
 *   （app 层先 validate 再 apply）。
 */
object FullBackupPolicy {

    /** 当前备份格式版本。结构不兼容变更时递增。 */
    const val FORMAT_VERSION = 1

    /** 本版本 app 能导入的最高备份格式版本。 */
    const val MAX_SUPPORTED_VERSION = 1

    enum class VersionVerdict { OK, LEGACY_NO_VERSION, TOO_NEW, INVALID }

    /**
     * 版本判定：null = 旧版备份（只有模板/历史，无版本号），按旧格式
     * 兼容导入；小于 1 = 文件损坏；大于支持上限 = 未来版本，拒绝导入
     * 并提示升级 app，不要猜着恢复。
     */
    fun checkVersion(formatVersion: Int?): VersionVerdict = when {
        formatVersion == null -> VersionVerdict.LEGACY_NO_VERSION
        formatVersion < 1 -> VersionVerdict.INVALID
        formatVersion > MAX_SUPPORTED_VERSION -> VersionVerdict.TOO_NEW
        else -> VersionVerdict.OK
    }

    /** 可备份的布尔设置键（MMKV key 原样）。 */
    val BOOLEAN_KEYS: Set<String> = setOf(
        "custom_command", "extract_audio", "create_thumbnail", "yt-dlp_update",
        "debug", "configure", "audio_convert", "playlist", "notification",
        "subtitle", "embed_subtitle", "keep_subtitle", "auto_subtitle",
        "translated_subs", "sponsorblock", "aria2c", "cookies", "user_agent",
        "auto_update", "private_mode", "cellular_download", "rate_limit",
        "disable_preview", "crop_artwork", "embed_thumbnail",
        "format_selection", "video_clip",
        "download_archive", "quick_download", "embed_metadata",
        "restrict_filenames", "av1_hardware_accelerated", "force_ipv4",
        "merge_to_mkv", "custom_audio_preset", "multi_audio_stream",
        "dynamic_color", "high_contrast", "sdcard_download",
        "sub-directory", "subdirectory_playlist_title",
    )

    /** 可备份的整数设置键。 */
    val INT_KEYS: Set<String> = setOf(
        "concurrent_fragments", "dark_theme_value", "audio_convert_format",
        "audio_format_preferred", "audio_quality", "video_format", "quality",
        "language", "theme_color", "palette_style", "template_id",
        "max_file_size", "update_channel", "download_type_init",
        "download_type", "yt-dlp_update_channel", "convert_subtitle",
    )

    /** 可备份的长整数设置键。 */
    val LONG_KEYS: Set<String> = setOf("yt-dlp_update_interval")

    /** 可备份的字符串设置键（不含路径/代理/UA 自定义串）。 */
    val STRING_KEYS: Set<String> = setOf(
        "format_sorting", "sorting_fields", "sponsorblock_categories",
        "max_rate", "sub_lang", "output_template", "custom_output_template",
    )

    /** 明确禁止进备份的键（即使未来误加白名单也兜底拦截）。 */
    val FORBIDDEN_KEYS: Set<String> = setOf(
        "download_dir", "audio_dir", "command_directory", "sd_card_uri",
        "proxy_url", "user_agent_string", "task_list", "saved_links",
        "tidedl_failed_links", "yt-dlp_init", "yt-dlp_last_update",
        "welcome_dialog", "private_directory",
    )

    private fun <T> filterKeys(map: Map<String, T>, allowed: Set<String>): Map<String, T> =
        map.filterKeys { it in allowed && it !in FORBIDDEN_KEYS }

    fun filterBooleans(map: Map<String, Boolean>): Map<String, Boolean> =
        filterKeys(map, BOOLEAN_KEYS)

    fun filterInts(map: Map<String, Int>): Map<String, Int> = filterKeys(map, INT_KEYS)

    fun filterLongs(map: Map<String, Long>): Map<String, Long> = filterKeys(map, LONG_KEYS)

    fun filterStrings(map: Map<String, String>): Map<String, String> =
        filterKeys(map, STRING_KEYS).mapValues { it.value.take(MAX_SETTING_STRING_LENGTH) }

    const val MAX_SETTING_STRING_LENGTH = 4096

    /** 备份里的 Cookie 档案元数据。注意：没有密文/IV/明文字段，这是刻意的。 */
    data class CookieMetadata(
        val siteKey: String,
        val label: String?,
        val cookieCount: Int,
        val createdAtMillis: Long,
        val expiresAtMillis: Long?,
    )

    /**
     * 清洗导入的 Cookie 元数据：丢空白站点、条数钳制非负、同站点只保留
     * 最新一份。结果只用于提示「这些站点需重新登录」，绝不据此伪造档案。
     */
    fun sanitizeCookieMetadata(list: List<CookieMetadata>): List<CookieMetadata> =
        list.filter { it.siteKey.isNotBlank() }
            .map {
                it.copy(
                    siteKey = it.siteKey.trim().take(128),
                    label = it.label?.trim()?.take(120)?.ifBlank { null },
                    cookieCount = it.cookieCount.coerceAtLeast(0),
                )
            }
            .groupBy { it.siteKey }
            .values
            .map { group -> group.maxByOrNull { it.createdAtMillis }!! }
            .sortedBy { it.siteKey }

    /**
     * 合并导入的失败链接：导入项先清洗（脱敏 URL/原因），与现有按
     * normalizedUrl 去重，保留 failedAt 较新者，attempts 取较大值，
     * 按时间倒序截到上限。现有记录不因导入被清空。
     */
    fun mergeFailedLinks(
        existing: List<FailedLinkRecord>,
        imported: List<FailedLinkRecord>,
        cap: Int = FailedLinkPolicy.DEFAULT_CAP,
    ): List<FailedLinkRecord> {
        val byKey = linkedMapOf<String, FailedLinkRecord>()
        fun offer(raw: FailedLinkRecord) {
            val clean = raw.copy(
                url = FailedLinkPolicy.sanitizeUrl(raw.url),
                normalizedUrl = FailedLinkPolicy.sanitizeUrl(
                    raw.normalizedUrl.ifBlank { raw.url }
                ),
                title = raw.title?.take(120),
                reason = FailedLinkPolicy.sanitizeReason(raw.reason),
                attempts = raw.attempts.coerceAtLeast(1),
            )
            if (clean.url.isBlank() || clean.normalizedUrl.isBlank()) return
            val prev = byKey[clean.normalizedUrl]
            byKey[clean.normalizedUrl] = when {
                prev == null -> clean
                clean.failedAtMillis >= prev.failedAtMillis ->
                    clean.copy(attempts = maxOf(clean.attempts, prev.attempts))
                else -> prev.copy(attempts = maxOf(clean.attempts, prev.attempts))
            }
        }
        existing.forEach(::offer)
        imported.forEach(::offer)
        return byKey.values
            .sortedByDescending { it.failedAtMillis }
            .take(cap.coerceAtLeast(0))
    }
}
