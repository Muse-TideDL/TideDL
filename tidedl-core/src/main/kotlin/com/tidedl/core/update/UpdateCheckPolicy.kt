package com.tidedl.core.update

/**
 * 更新检查策略（第八轮，借鉴 YTDLnis 更新通知的设计思路，自研）。
 *
 * 原则：只提示、不静默自更新、不骚扰。自动检查有最小间隔；同一个
 * 新版本只提醒一次（用户忽略后不再弹，直到出现更新的版本）；手动
 * 点「检查更新」不受节流限制。yt-dlp 本体更新仍走既有应用内更新，
 * 这里只管检查节奏与提醒去重。
 */
object UpdateCheckPolicy {

    /** 自动检查最小间隔：24 小时。 */
    const val AUTO_CHECK_INTERVAL_MILLIS = 86_400_000L

    fun shouldAutoCheck(
        lastCheckMillis: Long,
        nowMillis: Long,
        intervalMillis: Long = AUTO_CHECK_INTERVAL_MILLIS,
    ): Boolean {
        if (lastCheckMillis <= 0L) return true
        // 时钟回拨时不要卡死检查。
        if (nowMillis < lastCheckMillis) return true
        return nowMillis - lastCheckMillis >= intervalMillis
    }

    /**
     * 是否该提醒这个新版本：latest 比 current 新，且没提醒过这个
     * 版本（或提醒过的是更旧的版本）。版本号按点分段比较，
     * alpha/beta 后缀按段内数字处理，无法解析的段按 0 计。
     */
    fun shouldNotify(
        currentVersion: String,
        latestVersion: String,
        lastNotifiedVersion: String?,
    ): Boolean {
        if (latestVersion.isBlank()) return false
        if (compareVersions(latestVersion, currentVersion) <= 0) return false
        if (lastNotifiedVersion.isNullOrBlank()) return true
        return compareVersions(latestVersion, lastNotifiedVersion) > 0
    }

    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V")
                .split('.', '-', '_', '+')
                .map { segment ->
                    segment.filter { it.isDigit() }.toIntOrNull() ?: 0
                }
        val pa = parts(a)
        val pb = parts(b)
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}

/**
 * 无痕模式策略（第八轮顺手补齐）：开启后不记下载历史、不记失败链接。
 * 视频路径原有 privateMode 只挡历史；这里统一口径供图片执行器与
 * 失败链接存储共用，避免各写一份判断漂移。
 */
object IncognitoPolicy {
    fun shouldRecordHistory(privateMode: Boolean): Boolean = !privateMode
    fun shouldRecordFailedLink(privateMode: Boolean): Boolean = !privateMode
}
