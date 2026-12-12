package com.tidedl.core.queue

import com.tidedl.core.engine.EngineId
import com.tidedl.core.router.MediaKind

/**
 * 下载守卫纯逻辑（第七轮：借鉴 YTDLnis 的思路自研，未搬其代码）：
 * 1. 失败链接保存与重试（[FailedLinkRecord] / [FailedLinkPolicy]）；
 * 2. 重复下载判定（[DuplicatePolicy]）；
 * 3. 快速下载计划（[QuickDownloadPolicy]）。
 *
 * 本文件只用 Kotlin 标准库、无 Android 类型，app 层负责持久化与 UI，
 * 这里只做可单测的纯函数决策。
 */

// ---------------------------------------------------------------------------
// 1. 失败链接
// ---------------------------------------------------------------------------

/**
 * 一条保存下来的失败链接，供用户事后查看与重试。
 *
 * [url] / [reason] 入库前必须先过 [FailedLinkPolicy.sanitizeUrl] /
 * [FailedLinkPolicy.sanitizeReason] 脱敏；[normalizedUrl] 是去重键
 * （LinkRouter 的归一化结果，同样应为脱敏后的值）。
 * [source] 标记来源，如 "quick"（快速下载）/ "preset"（预设）/ "share"（分享），
 * 由 app 层约定取值，core 不校验。
 */
data class FailedLinkRecord(
    val url: String,
    val normalizedUrl: String,
    val title: String?,
    val reason: String,
    val failedAtMillis: Long,
    val attempts: Int,
    val source: String,
)

object FailedLinkPolicy {

    /** 失败链接默认保留上限（条）。 */
    const val DEFAULT_CAP = 50

    /** sanitizeUrl 的长度上限（字符）。 */
    const val MAX_URL_LENGTH = 2048

    /** sanitizeReason 的长度上限（字符）。 */
    const val MAX_REASON_LENGTH = 300

    /**
     * 敏感 query 参数键名片段（小写匹配，键名包含任一片段即整参删除）。
     * 注意 "key" 会误伤如 "monkey" 之类键名——失败链接是给人重试看的，
     * 宁可多删一个无害参数，也不能把签名/令牌落盘。
     */
    private val SENSITIVE_KEY_PARTS = listOf(
        "token", "auth", "cookie", "sig", "signature", "expires",
        "key", "password", "session", "secret",
    )

    /**
     * URL 脱敏：删除敏感 query 参数、fragment（OAuth 隐式流程的 token
     * 常藏在 fragment 里）与 userinfo（https://user:pass@host 的整段），
     * 保留其余参数与路径原样（不做归一化、不改参数顺序）。
     *
     * 非法输入（空白、含空格/换行等控制字符）原样返回、只截断到
     * [MAX_URL_LENGTH]；合法输入脱敏后同样截断到该上限。
     */
    fun sanitizeUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return url.take(MAX_URL_LENGTH)
        }
        // 去 fragment
        val noFragment = trimmed.substringBefore('#')
        val base = noFragment.substringBefore('?')
        val query = noFragment.substringAfter('?', "")
        if (base.isEmpty()) return url.take(MAX_URL_LENGTH)

        val keptParams = if (query.isEmpty()) {
            emptyList()
        } else {
            query.split('&').filter { pair ->
                if (pair.isEmpty()) return@filter false
                val key = pair.substringBefore('=').lowercase()
                SENSITIVE_KEY_PARTS.none { part -> part in key }
            }
        }
        val cleanBase = stripUserInfo(base)
        val result = if (keptParams.isEmpty()) {
            cleanBase
        } else {
            cleanBase + "?" + keptParams.joinToString("&")
        }
        return result.take(MAX_URL_LENGTH)
    }

    /** 去掉 scheme://userinfo@host 里的 userinfo；无 userinfo 时原样返回。 */
    private fun stripUserInfo(base: String): String {
        val schemeEnd = base.indexOf("://")
        if (schemeEnd < 0) return base
        val authorityStart = schemeEnd + 3
        val pathStart = base.indexOf('/', authorityStart)
        val authorityEnd = if (pathStart < 0) base.length else pathStart
        val at = base.lastIndexOf('@', authorityEnd - 1)
        if (at < authorityStart) return base
        return base.substring(0, authorityStart) + base.substring(at + 1)
    }

    // sanitizeReason 的简单脱敏规则（顺序执行，均为大小写不敏感）：
    //  a) Cookie 头整行：cookie: xxx / cookie=xxx 到行尾全部抹掉
    //     （Cookie 值含 ';' 分隔，无法可靠判断边界，宁可吃掉行尾）；
    //  b) Authorization 头：authorization: Bearer/Basic xxx；
    //  c) 敏感键值对：token/auth/secret/password/session/api-key 等
    //     形如 key=value 或 key: value 的，只抹值、保留键名便于排查；
    //  d) 长 token 串：连续 40+ 个 [A-Za-z0-9_\\-+/=] 字符视为令牌抹掉
    //     （代价：无斜杠分隔的超长 URL 片段也可能被抹，可接受）。
    private val COOKIE_HEADER = Regex("""(?i)\bcookie\b\s*[:=][^\r\n]*""")
    private val AUTH_HEADER = Regex("""(?i)\bauthorization\b\s*[:=]\s*\S+(?:\s+\S+)?""")
    private val SENSITIVE_KV = Regex(
        """(?i)\b(token|auth|secret|password|passwd|session|api[-_]?key|access[-_]?key)\b(\s*[:=]\s*)\S+""",
    )
    private val LONG_TOKEN = Regex("""[A-Za-z0-9_\-+/=]{40,}""")

    private const val REDACTED = "***"

    /**
     * 失败原因脱敏：按上方 a–d 规则抹掉疑似 Cookie 头 / 令牌串，
     * 最后截断到 [MAX_REASON_LENGTH] 字符。先脱敏后截断，
     * 避免截断把长 token 切成两半漏过 d 规则。
     */
    fun sanitizeReason(reason: String): String {
        var text = COOKIE_HEADER.replace(reason, "cookie=$REDACTED")
        text = AUTH_HEADER.replace(text, "authorization: $REDACTED")
        text = SENSITIVE_KV.replace(text) { m -> "${m.groupValues[1]}${m.groupValues[2]}$REDACTED" }
        text = LONG_TOKEN.replace(text, REDACTED)
        return text.take(MAX_REASON_LENGTH)
    }

    /**
     * 把一条失败记录并入列表（不可变风格，返回新列表，不改入参）：
     * - 按 [FailedLinkRecord.normalizedUrl] 去重，旧记录被新记录取代；
     * - 新记录置顶（列表按最近失败在前排序）；
     * - 若已有同链接旧记录，attempts = 旧 attempts + 1（忽略新记录自带值）；
     *   首次失败则保留新记录的 attempts（至少记 1 次）；
     * - 超过 [cap] 时截尾（丢最旧的）。
     */
    fun upsert(
        list: List<FailedLinkRecord>,
        record: FailedLinkRecord,
        cap: Int = DEFAULT_CAP,
    ): List<FailedLinkRecord> {
        val existing = list.firstOrNull { it.normalizedUrl == record.normalizedUrl }
        val merged = if (existing != null) {
            record.copy(attempts = existing.attempts + 1)
        } else {
            record.copy(attempts = record.attempts.coerceAtLeast(1))
        }
        val rest = list.filter { it.normalizedUrl != record.normalizedUrl }
        return (listOf(merged) + rest).take(cap.coerceAtLeast(0))
    }

    /** 按 normalizedUrl 删除一条（重试成功后清理）；不存在时原样返回新列表。 */
    fun remove(list: List<FailedLinkRecord>, normalizedUrl: String): List<FailedLinkRecord> =
        list.filter { it.normalizedUrl != normalizedUrl }
}

// ---------------------------------------------------------------------------
// 2. 重复下载判定
// ---------------------------------------------------------------------------

/** 重复判定结论：放行 / 提示“已在队列” / 提示“已下载过”。 */
enum class DuplicateDecision { ALLOW, PROMPT_ACTIVE, PROMPT_COMPLETED }

/** 已有任务的判定视图（app 层从 DownloadTask 投影过来）。 */
data class ExistingDownload(
    val normalizedUrl: String,
    val siteId: String?,
    val postId: String?,
    val engine: EngineId,
    val type: MediaKind,
    /** 选中格式 ID；null/空白 = 预设（引擎默认最佳）。 */
    val selectedFormatId: String?,
    val status: TaskStatus,
    val title: String?,
)

/** 本次想下的候选（app 层从路由/预览结果投影过来）。 */
data class DownloadCandidate(
    val normalizedUrl: String,
    val siteId: String?,
    val postId: String?,
    val engine: EngineId,
    val type: MediaKind,
    /** 选中格式 ID；null/空白 = 预设（引擎默认最佳）。 */
    val selectedFormatId: String?,
)

object DuplicatePolicy {

    /**
     * 判定候选是否与已有任务重复。口径：
     * - 身份匹配：normalizedUrl 相同（非空），或 siteId+postId 都非空且相同
     *   （同一帖子换了分享参数/短链也能认出）；
     * - 引擎不同不算重复（同帖视频 yt-dlp 与图片原生提取可共存）；
     * - AUDIO 与 VIDEO/MIXED_POST 互不算重复（音频版与视频版可共存），
     *   其余类型组合视为同类；
     * - selectedFormatId 两边都非空且不同 => 不算重复（换清晰度重下合理）；
     *   任一为空（预设）视为同格式；
     * - 状态 QUEUED/DOWNLOADING/PAUSED => [DuplicateDecision.PROMPT_ACTIVE]，
     *   COMPLETED => [DuplicateDecision.PROMPT_COMPLETED]，
     *   FAILED/CANCELLED 不拦；
     * - ACTIVE 优先于 COMPLETED（既在下又下过，先提示在下）。
     */
    fun decide(candidate: DownloadCandidate, existing: List<ExistingDownload>): DuplicateDecision =
        when (findMatch(candidate, existing)?.status) {
            TaskStatus.QUEUED, TaskStatus.DOWNLOADING, TaskStatus.PAUSED ->
                DuplicateDecision.PROMPT_ACTIVE
            TaskStatus.COMPLETED -> DuplicateDecision.PROMPT_COMPLETED
            else -> DuplicateDecision.ALLOW
        }

    /**
     * 返回触发判定的那条已有任务（供 UI 显示标题等），无触发时返回 null。
     * 多条命中时优先返回 ACTIVE 的第一条（按入参顺序），其次 COMPLETED 的第一条。
     */
    fun findMatch(candidate: DownloadCandidate, existing: List<ExistingDownload>): ExistingDownload? {
        val matches = existing.filter { isDuplicateOf(candidate, it) }
        return matches.firstOrNull {
            it.status == TaskStatus.QUEUED ||
                it.status == TaskStatus.DOWNLOADING ||
                it.status == TaskStatus.PAUSED
        } ?: matches.firstOrNull { it.status == TaskStatus.COMPLETED }
    }

    private fun isDuplicateOf(candidate: DownloadCandidate, other: ExistingDownload): Boolean {
        if (candidate.engine != other.engine) return false
        if (!sameIdentity(candidate, other)) return false
        if (!typesCompatible(candidate.type, other.type)) return false
        if (!formatsCompatible(candidate.selectedFormatId, other.selectedFormatId)) return false
        // 只有 ACTIVE / COMPLETED 状态才拦；FAILED / CANCELLED 放行重下。
        return other.status != TaskStatus.FAILED && other.status != TaskStatus.CANCELLED
    }

    private fun sameIdentity(candidate: DownloadCandidate, other: ExistingDownload): Boolean {
        if (candidate.normalizedUrl.isNotBlank() &&
            candidate.normalizedUrl == other.normalizedUrl
        ) {
            return true
        }
        return !candidate.siteId.isNullOrBlank() && !candidate.postId.isNullOrBlank() &&
            candidate.siteId == other.siteId && candidate.postId == other.postId
    }

    private fun typesCompatible(a: MediaKind, b: MediaKind): Boolean {
        fun isAudioVsVideo(x: MediaKind, y: MediaKind): Boolean =
            x == MediaKind.AUDIO && (y == MediaKind.VIDEO || y == MediaKind.MIXED_POST)
        return !isAudioVsVideo(a, b) && !isAudioVsVideo(b, a)
    }

    private fun formatsCompatible(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return true
        return a == b
    }
}

// ---------------------------------------------------------------------------
// 3. 快速下载计划
// ---------------------------------------------------------------------------

/** 快速下载（点一下直接下、不进预览页）的执行计划。 */
enum class QuickPlan {
    /** 立即按预设入队视频（或音频/未知站的 yt-dlp 预设）。 */
    ENQUEUE_VIDEO,

    /** 视频立即入队，图片后台提取后再入队（混合帖不静默丢图）。 */
    ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES,

    /** 后台 probe 抽图后入队，不阻塞点击（纯图/只要图）。 */
    BACKGROUND_IMAGE_EXTRACTION,

    /** 直链图片直接入队原生图片下载。 */
    DIRECT_IMAGE,

    /** 图集引擎延期（gallery-dl M2），如实提示暂不支持。 */
    DEFERRED_NOTICE,

    /** 回落到预设解析流程（播放列表快速模式不直接整表入队）。 */
    FALLBACK_PRESET,
}

object QuickDownloadPolicy {

    /**
     * 快速下载计划。口径（按优先级）：
     * 1. 直链图片 => [QuickPlan.DIRECT_IMAGE]；
     * 2. 延期图集且（只要图或纯图集）=> [QuickPlan.DEFERRED_NOTICE]；
     * 3. 延期图集的混合帖/视频且非只要图 => [QuickPlan.ENQUEUE_VIDEO]
     *    （视频先下，图片延期由 app 层提示）；延期播放列表回落预设；
     * 4. 只要图或纯图集 => [QuickPlan.BACKGROUND_IMAGE_EXTRACTION]；
     * 5. 混合帖 => [QuickPlan.ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES]；
     * 6. 播放列表 => [QuickPlan.FALLBACK_PRESET]；
     * 7. 其余 VIDEO/AUDIO/UNSUPPORTED => [QuickPlan.ENQUEUE_VIDEO]。
     *
     * @param kind 路由分类（RouteResult.kind）
     * @param imageOnly 用户在快速下载里选了“只要图片”
     * @param isDirectImage 直链图片文件（后缀命中且非站点帖子）
     * @param isDeferredGallery 该站图集需 gallery-dl、当前延期到 M2
     */
    fun plan(
        kind: MediaKind,
        imageOnly: Boolean,
        isDirectImage: Boolean,
        isDeferredGallery: Boolean,
    ): QuickPlan = when {
        isDirectImage -> QuickPlan.DIRECT_IMAGE
        isDeferredGallery && (imageOnly || kind == MediaKind.GALLERY) ->
            QuickPlan.DEFERRED_NOTICE
        isDeferredGallery && kind == MediaKind.PLAYLIST -> QuickPlan.FALLBACK_PRESET
        isDeferredGallery -> QuickPlan.ENQUEUE_VIDEO
        imageOnly || kind == MediaKind.GALLERY -> QuickPlan.BACKGROUND_IMAGE_EXTRACTION
        kind == MediaKind.MIXED_POST -> QuickPlan.ENQUEUE_VIDEO_WITH_BACKGROUND_IMAGES
        kind == MediaKind.PLAYLIST -> QuickPlan.FALLBACK_PRESET
        else -> QuickPlan.ENQUEUE_VIDEO
    }
}
