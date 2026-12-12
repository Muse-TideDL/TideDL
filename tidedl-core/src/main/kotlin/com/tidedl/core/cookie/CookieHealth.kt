package com.tidedl.core.cookie

/**
 * Cookie 档案健康状态（第八轮，借鉴 YTDLnis Cookie 管理的设计思路）。
 *
 * 只看元数据（保存时间、过期时间、清除标记）与失败信号，**绝不解密、
 * 绝不读 Cookie 明文内容**判断。登录态实际有效期各站不同，这里给的是
 * 保守提醒：保存越久越可能已被站点轮换/撤销，提前提醒重新登录，
 * 好过下载敏感帖失败时才猜。
 */
object CookieHealth {

    enum class Status {
        /** 近期保存，大概率可用。 */
        FRESH,

        /** 保存有一阵了，建议有空刷新登录。 */
        AGING,

        /** 保存很久了，很可能已失效，建议重新登录。 */
        STALE,

        /** 已过档案过期时间，下载时不会被使用。 */
        EXPIRED,

        /** 已清除。 */
        CLEARED,
    }

    const val AGING_AFTER_DAYS = 30L
    const val STALE_AFTER_DAYS = 90L
    private const val DAY_MILLIS = 86_400_000L

    fun assess(
        createdAtMillis: Long,
        expiresAtMillis: Long?,
        cleared: Boolean,
        nowMillis: Long,
    ): Status = when {
        cleared -> Status.CLEARED
        expiresAtMillis != null && nowMillis >= expiresAtMillis -> Status.EXPIRED
        else -> {
            val ageDays = (nowMillis - createdAtMillis).coerceAtLeast(0L) / DAY_MILLIS
            when {
                ageDays >= STALE_AFTER_DAYS -> Status.STALE
                ageDays >= AGING_AFTER_DAYS -> Status.AGING
                else -> Status.FRESH
            }
        }
    }

    fun assess(profile: CookieProfile, nowMillis: Long): Status = assess(
        createdAtMillis = profile.createdAtMillis,
        expiresAtMillis = profile.expiresAtMillis,
        cleared = profile.cleared,
        nowMillis = nowMillis,
    )

    /** 保存天数（向下取整，未来时间按 0）。 */
    fun ageDays(createdAtMillis: Long, nowMillis: Long): Long =
        (nowMillis - createdAtMillis).coerceAtLeast(0L) / DAY_MILLIS

    fun needsReloginHint(status: Status): Boolean =
        status == Status.STALE || status == Status.EXPIRED

    private val LOGIN_FAILURE_HINTS = listOf(
        "login", "log in", "sign in", "cookie", "unauthorized",
        "authentication", "401", "403", "private", "sensitive",
        "age-restricted", "age restricted", "members-only", "members only",
        "登录", "登陆", "敏感", "私密", "会员",
    )

    /**
     * 失败原因是否像登录态问题（敏感/私密/需登录/401/403 等）。
     * 只匹配原因摘要文本，不接触 Cookie 内容；命中时 UI 提示去
     * Cookie 页重新登录，而不是只报一个看不懂的错误。
     */
    fun looksLikeLoginFailure(reason: String?): Boolean {
        if (reason.isNullOrBlank()) return false
        val lower = reason.lowercase()
        return LOGIN_FAILURE_HINTS.any { it in lower }
    }
}
