package com.tidedl.app.ui.page

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.Downloader
import com.tidedl.app.util.PreferenceUtil
import com.tidedl.app.util.PreferenceUtil.getBoolean
import com.tidedl.app.util.PreferenceUtil.getLong
import com.tidedl.app.util.PreferenceUtil.getString
import com.tidedl.app.util.UpdateUtil
import com.tidedl.app.util.YT_DLP_AUTO_UPDATE
import com.tidedl.app.util.YT_DLP_UPDATE_INTERVAL
import com.tidedl.app.util.YT_DLP_UPDATE_TIME
import com.tidedl.app.util.YT_DLP_VERSION
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun YtdlpUpdater() {

    val downloaderState by Downloader.downloaderState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (downloaderState !is Downloader.State.Idle) return@LaunchedEffect

        if (!YT_DLP_AUTO_UPDATE.getBoolean() && YT_DLP_VERSION.getString().isNotEmpty())
            return@LaunchedEffect

        if (!PreferenceUtil.isNetworkAvailableForDownload()) {
            return@LaunchedEffect
        }

        val lastUpdateTime = YT_DLP_UPDATE_TIME.getLong()
        val currentTime = System.currentTimeMillis()

        // 第二轮修复（2026-12-10）：记录版本低于随包下限时绕过每周节流，
        // 立即拉新版；否则已安装用户可能一周内仍在设置页看到旧版本。
        val belowBundledFloor = UpdateUtil.isYtDlpOlderThan(YT_DLP_VERSION.getString())
        if (!belowBundledFloor && currentTime < lastUpdateTime + YT_DLP_UPDATE_INTERVAL.getLong()) {
            return@LaunchedEffect
        }

        runCatching {
                Downloader.updateState(state = Downloader.State.Updating)
                withContext(Dispatchers.IO) { UpdateUtil.updateYtDlp() }
            }
            .onFailure { it.printStackTrace() }
        Downloader.updateState(state = Downloader.State.Idle)
    }
}
