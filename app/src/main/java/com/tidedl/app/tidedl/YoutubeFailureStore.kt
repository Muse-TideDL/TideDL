package com.tidedl.app.tidedl

import android.util.Log
import com.tidedl.core.engine.YoutubeFailureCategory
import com.tidedl.core.engine.YoutubeFailureClassifier
import com.tidedl.core.engine.YoutubeFailureStats
import com.tidedl.core.engine.YoutubeFailureStatsPolicy
import com.tidedl.core.update.IncognitoPolicy
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * YouTube 失败本地统计（第十二轮 alpha.11）。
 *
 * - 只记分类计数与最近失败时间，存 MMKV 单行字符串（编解码在
 *   core [YoutubeFailureStatsPolicy]）；不存链接、标题、Cookie
 *   或任何凭据，不上传，故障排查页可见、可清零。
 * - 口径：只记失败。每次失败记录 +1（同一链接重试再失败再 +1），
 *   成功不计数，所以没有失败率分母，页面只展示次数。
 * - 无痕模式开启时不记录（与失败链接/历史同口径，见
 *   [IncognitoPolicy]）；判定直接读 MMKV private_mode，不碰
 *   PreferenceUtil 对象初始化（理由同 FailedLinkStore）。
 * - 入口统一在 [FailedLinkStore.record]：下载/probe/订阅失败都
 *   经那里落失败链接，统计在此一并记，避免各调用点漏记/重复记。
 *   图片子任务失败（source="image"，原因为合成文本）不计入。
 */
object YoutubeFailureStore {
    private const val TAG = "YoutubeFailureStore"
    private const val KEY = "tidedl_youtube_failure_stats"

    private val kv: MMKV by lazy { MMKV.defaultMMKV() }

    private val _statsFlow = MutableStateFlow(YoutubeFailureStatsPolicy.EMPTY)
    val statsFlow: StateFlow<YoutubeFailureStats> = _statsFlow.asStateFlow()

    @Volatile
    private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _statsFlow.value = runCatching {
            YoutubeFailureStatsPolicy.decode(kv.decodeString(KEY))
        }.onFailure { Log.w(TAG, "读取 YouTube 失败统计失败，按空统计处理", it) }
            .getOrDefault(YoutubeFailureStatsPolicy.EMPTY)
    }

    fun stats(): YoutubeFailureStats {
        ensureLoaded()
        return _statsFlow.value
    }

    /**
     * 记录一次失败：非 YouTube 链接直接忽略；无痕模式不记。
     * [reason] 为原始错误文本（未截断），分类在 core 完成。
     */
    @Synchronized
    fun record(url: String, reason: String?) {
        val category = YoutubeFailureClassifier.classifyForUrl(url, reason) ?: return
        val privateMode = runCatching {
            MMKV.defaultMMKV().decodeBool("private_mode", false)
        }.getOrDefault(false)
        if (!IncognitoPolicy.shouldRecordFailedLink(privateMode)) return
        ensureLoaded()
        val updated = YoutubeFailureStatsPolicy.record(
            _statsFlow.value, category, System.currentTimeMillis()
        )
        persist(updated)
    }

    /** 清零（故障排查页按钮）。 */
    @Synchronized
    fun clear() {
        ensureLoaded()
        persist(YoutubeFailureStatsPolicy.EMPTY)
    }

    private fun persist(stats: YoutubeFailureStats) {
        _statsFlow.value = stats
        runCatching { kv.encode(KEY, YoutubeFailureStatsPolicy.encode(stats)) }
            .onFailure { Log.w(TAG, "保存 YouTube 失败统计失败", it) }
    }
}

/** 分类 → 定向提示文案资源（UNKNOWN 无定向提示，返回 null）。 */
fun youtubeFailureHintRes(category: YoutubeFailureCategory): Int? = when (category) {
    YoutubeFailureCategory.BOT_CHECK -> com.tidedl.app.R.string.tidedl_yt_hint_bot
    YoutubeFailureCategory.LOGIN_REQUIRED -> com.tidedl.app.R.string.tidedl_yt_hint_login
    YoutubeFailureCategory.PO_TOKEN_REQUIRED -> com.tidedl.app.R.string.tidedl_yt_hint_po_token
    YoutubeFailureCategory.AGE_RESTRICTED -> com.tidedl.app.R.string.tidedl_yt_hint_age
    YoutubeFailureCategory.REGION_BLOCKED -> com.tidedl.app.R.string.tidedl_yt_hint_region
    YoutubeFailureCategory.PRIVATE_OR_REMOVED -> com.tidedl.app.R.string.tidedl_yt_hint_private
    YoutubeFailureCategory.RATE_LIMITED -> com.tidedl.app.R.string.tidedl_yt_hint_rate
    YoutubeFailureCategory.NETWORK -> com.tidedl.app.R.string.tidedl_yt_hint_network
    YoutubeFailureCategory.FORMAT_UNAVAILABLE -> com.tidedl.app.R.string.tidedl_yt_hint_format
    YoutubeFailureCategory.UNKNOWN -> null
}

/** 分类 → 故障排查页展示名资源。 */
fun youtubeFailureLabelRes(category: YoutubeFailureCategory): Int = when (category) {
    YoutubeFailureCategory.BOT_CHECK -> com.tidedl.app.R.string.tidedl_yt_cat_bot
    YoutubeFailureCategory.LOGIN_REQUIRED -> com.tidedl.app.R.string.tidedl_yt_cat_login
    YoutubeFailureCategory.PO_TOKEN_REQUIRED -> com.tidedl.app.R.string.tidedl_yt_cat_po_token
    YoutubeFailureCategory.AGE_RESTRICTED -> com.tidedl.app.R.string.tidedl_yt_cat_age
    YoutubeFailureCategory.REGION_BLOCKED -> com.tidedl.app.R.string.tidedl_yt_cat_region
    YoutubeFailureCategory.PRIVATE_OR_REMOVED -> com.tidedl.app.R.string.tidedl_yt_cat_private
    YoutubeFailureCategory.RATE_LIMITED -> com.tidedl.app.R.string.tidedl_yt_cat_rate
    YoutubeFailureCategory.NETWORK -> com.tidedl.app.R.string.tidedl_yt_cat_network
    YoutubeFailureCategory.FORMAT_UNAVAILABLE -> com.tidedl.app.R.string.tidedl_yt_cat_format
    YoutubeFailureCategory.UNKNOWN -> com.tidedl.app.R.string.tidedl_yt_cat_unknown
}
