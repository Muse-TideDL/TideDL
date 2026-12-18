package com.tidedl.core.queue

import com.tidedl.core.engine.EngineId
import com.tidedl.core.image.GallerySitePolicy
import com.tidedl.core.router.LinkRouter
import com.tidedl.core.router.MediaKind

/**
 * 下载守卫纯逻辑（第七轮：借鉴 YTDLnis 的思路自研，未搬其代码）：
 * 1. 失败链接保存与重试（[FailedLinkRecord] / [FailedLinkPolicy]）；
 * 2. 重复下载判定（[DuplicatePolicy] 宽松提示 / [isSameDownloadIdentity] 严格身份）；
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
     * 含空白/换行/控制字符的输入（分享文案、日志行里混着链接）先取出
     * 第一个含 `://` 的 URL token 再脱敏，绝不原样返回——原样返回会把
     * token 参数一并落盘。找不到 URL token 的非法输入（如纯文本）原样
     * 截断到 [MAX_URL_LENGTH]；脱敏结果同样截断到该上限。
     */
    fun sanitizeUrl(url: String): String {
        val token = extractUrlToken(url)
            ?: return if (url.isBlank()) "" else url.take(MAX_URL_LENGTH)
        // 去 fragment
        val noFragment = token.substringBefore('#')
        val base = noFragment.substringBefore('?')
        val query = noFragment.substringAfter('?', "")
        // 只有 query/fragment、没有 base 的输入没有可保留的安全部分，
        // 返回空串而不是把 query 里的 token 原样带出去。
        if (base.isEmpty()) return ""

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

    /**
     * 取出输入中的 URL token：按空白/控制字符切分，返回第一个含 `://`
     * 的片段；无空白的单 token 输入直接返回其本身（无 scheme 的相对
     * 路径也走脱敏）；多 token 且无一含 `://` 时返回 null（纯文本，
     * 不是链接）。首尾空白先 trim，不影响单链接输入。
     */
    private fun extractUrlToken(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.none { it.isWhitespace() || it.isISOControl() }) return trimmed
        return trimmed
            .split(Regex("""[\s\p{Cc}]+"""))
            .firstOrNull { "://" in it }
    }

    /** 去掉 scheme://userinfo@host（或 //userinfo@host）里的 userinfo；无则原样返回。 */
    private fun stripUserInfo(base: String): String {
        val schemeEnd = base.indexOf("://")
        val authorityStart = when {
            schemeEnd >= 0 -> schemeEnd + 3
            base.startsWith("//") -> 2
            else -> return base
        }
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
    /** 播放列表条目索引；非播放列表任务为 null（见 [isSameDownloadIdentity]）。 */
    val playlistIndex: Int? = null,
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
    /** 播放列表条目索引；非播放列表候选为 null（见 [isSameDownloadIdentity]）。 */
    val playlistIndex: Int? = null,
)

/**
 * 两次下载是否为“同一次下载”的严格身份判定（入队去重用，app 层调用）：
 * normalizedUrl（非空）与 engine 相同，且 type、selectedFormatId、
 * playlistIndex 全相同，才算同一下载。
 *
 * 与 [DuplicatePolicy] 的宽松提示口径不同，这里是硬去重：任一维度
 * 不同都不互拦——播放列表不同 index 是不同条目、视频与音频是不同
 * 产物、不同格式（包括预设 null 与指定格式）是不同下载。selectedFormatId
 * 的 null 与空白视为同为预设；normalizedUrl 为空不算身份（空串相等
 * 不能证明是同一链接）。
 */
fun isSameDownloadIdentity(a: DownloadTask, b: DownloadTask): Boolean =
    isSameDownloadIdentity(
        normalizedUrlA = a.normalizedUrl, engineA = a.engine, typeA = a.type,
        selectedFormatIdA = a.selectedFormatId, playlistIndexA = a.playlistIndex,
        normalizedUrlB = b.normalizedUrl, engineB = b.engine, typeB = b.type,
        selectedFormatIdB = b.selectedFormatId, playlistIndexB = b.playlistIndex,
    )

/** [isSameDownloadIdentity] 的候选/已有视图版，口径同上。 */
fun isSameDownloadIdentity(candidate: DownloadCandidate, existing: ExistingDownload): Boolean =
    isSameDownloadIdentity(
        normalizedUrlA = candidate.normalizedUrl, engineA = candidate.engine,
        typeA = candidate.type, selectedFormatIdA = candidate.selectedFormatId,
        playlistIndexA = candidate.playlistIndex,
        normalizedUrlB = existing.normalizedUrl, engineB = existing.engine,
        typeB = existing.type, selectedFormatIdB = existing.selectedFormatId,
        playlistIndexB = existing.playlistIndex,
    )

private fun isSameDownloadIdentity(
    normalizedUrlA: String, engineA: EngineId, typeA: MediaKind,
    selectedFormatIdA: String?, playlistIndexA: Int?,
    normalizedUrlB: String, engineB: EngineId, typeB: MediaKind,
    selectedFormatIdB: String?, playlistIndexB: Int?,
): Boolean =
    normalizedUrlA.isNotBlank() &&
        normalizedUrlA == normalizedUrlB &&
        engineA == engineB &&
        typeA == typeB &&
        selectedFormatIdA?.takeIf { it.isNotBlank() } ==
            selectedFormatIdB?.takeIf { it.isNotBlank() } &&
        playlistIndexA == playlistIndexB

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

/**
 * 从链接提取重复检查身份（siteId + postId），供填充
 * [DownloadCandidate] / [ExistingDownload] 的 siteId/postId：
 *
 * - Pixiv 单作品 / Danbooru 单帖走 [GallerySitePolicy.identityForUrl]：
 *   旧式 member_illust.php、语言前缀、带 query 的分享链接与规范链接
 *   提取出同一身份；作者页/标签/pool 等批量链接返回 null
 *   （批量 ID 不是帖子身份，不能拿来误拦单作品）。
 * - 其余站点走 [LinkRouter] 的 site/postId（如 X status、YouTube v）；
 *   路由未提取到 postId 时返回 null，调用方退回 normalizedUrl 判定。
 */
object DownloadIdentityExtractor {

    /** 返回 (siteId, postId)；提取不到返回 null。 */
    fun sitePostIdForUrl(url: String): Pair<String, String>? {
        GallerySitePolicy.identityForUrl(url)?.let { return it.siteId to it.postId }
        // Pixiv/Danbooru 的批量/不支持链接不退回路由 postId，避免误认身份。
        if (GallerySitePolicy.classify(url) !is
            com.tidedl.core.image.GalleryLink.NotGallerySite
        ) {
            return null
        }
        val route = LinkRouter.route(url)
        val siteId = route.site?.id ?: return null
        val postId = route.postId?.takeIf { it.isNotBlank() } ?: return null
        return siteId to postId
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
