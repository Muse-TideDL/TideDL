package com.tidedl.app

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.util.Log
import com.tidedl.app.ui.page.downloadv2.configure.DownloadDialogViewModel
import com.tidedl.app.util.DownloadUtil
import com.tidedl.app.util.VideoClip
import com.tidedl.core.queue.AutomationPolicy
import org.koin.androidx.viewmodel.ext.android.getViewModel

private const val TAG = "AutomationActivity"

/**
 * 第十轮自动化 Intent 入口（借鉴 YTDLnis 自动化设计思路，自研实现）：
 * 供 Tasker / 快捷指令类工具后台触发下载，不打开主界面。
 *
 * 接口（action = com.tidedl.app.action.DOWNLOAD）：
 * - url (String, 必填)：http/https 链接。
 * - mode (String, 可选)：quick（默认）/ preset / image / audio。
 * - schedule_at_millis (Long, 可选)：定时开始的绝对时刻（epoch 毫秒）。
 * - delay_minutes (Long, 可选)：延迟分钟数（与绝对时刻二选一）。
 * - clip (String, 可选)：裁剪区间，如 "0:30-1:00"，多段逗号分隔。
 * - clip_precise (Boolean, 可选)：精确裁剪（重编码）。
 *
 * 安全边界：参数经 core AutomationPolicy 白名单校验；只接受
 * http/https 链接与四种模式；出现 command/template/args 等命令类
 * extras 整体拒绝——自定义命令绝不经 Intent 暴露。校验失败只
 * toast 明示原因，不建任务。
 *
 * 示例（adb）：
 * adb shell am start -a com.tidedl.app.action.DOWNLOAD \
 *   -n com.tidedl.app.debug/com.tidedl.app.AutomationActivity \
 *   --es url "https://x.com/example/status/123" --es mode quick
 */
class AutomationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.startService()
        val extras = mutableMapOf<String, Any?>()
        intent.extras?.keySet()?.forEach { key ->
            @Suppress("DEPRECATION")
            extras[key] = intent.extras?.get(key)
        }
        // 也接受 data URI 作为链接（自动化工具常用写法），extras 优先。
        if (extras[AutomationPolicy.EXTRA_URL] == null) {
            intent.dataString?.let { extras[AutomationPolicy.EXTRA_URL] = it }
        }
        when (val result = AutomationPolicy.parse(extras, System.currentTimeMillis())) {
            is AutomationPolicy.Result.Rejected -> {
                Log.w(TAG, "自动化请求被拒绝：${result.reason}")
                android.widget.Toast.makeText(
                    applicationContext,
                    getString(R.string.tidedl_automation_rejected, result.reason),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            is AutomationPolicy.Result.Ok -> {
                val request = result.request
                val viewModel: DownloadDialogViewModel = getViewModel()
                val preferences = DownloadUtil.DownloadPreferences.createFromPreferences()
                    .copy(
                        extractAudio = request.mode == AutomationPolicy.Mode.AUDIO,
                        scheduledAtMillis = request.scheduledAtMillis ?: 0L,
                        videoClips = request.clipSections.map {
                            VideoClip(it.startSec, it.endSec)
                        },
                        clipPrecise = request.clipPrecise,
                    )
                val action = when (request.mode) {
                    AutomationPolicy.Mode.QUICK, AutomationPolicy.Mode.AUDIO ->
                        DownloadDialogViewModel.Action.DownloadQuick(
                            urlList = listOf(request.url),
                            preferences = preferences,
                        )
                    AutomationPolicy.Mode.PRESET ->
                        DownloadDialogViewModel.Action.DownloadWithPreset(
                            urlList = listOf(request.url),
                            preferences = preferences,
                        )
                    AutomationPolicy.Mode.IMAGE ->
                        DownloadDialogViewModel.Action.DownloadQuick(
                            urlList = listOf(request.url),
                            preferences = preferences,
                            imageOnly = true,
                        )
                }
                viewModel.postAction(action)
                Log.i(TAG, "自动化下载已入队：mode=${request.mode} url=${request.url}")
            }
        }
        finish()
    }
}
