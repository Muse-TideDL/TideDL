package com.junkfood.seal.ui.page.settings.network

import android.util.Log
import android.webkit.CookieManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.junkfood.seal.tidedl.TideDlBridge
import com.tidedl.core.cookie.CookieProfile
import com.tidedl.core.cookie.CookieVault
import com.tidedl.core.cookie.NetscapeCookieParser
import com.tidedl.core.router.SiteCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "CookiesViewModel"

/**
 * Stage-0 Cookie 设置页 ViewModel：vault-backed。
 *
 * 旧版用 Room 明文 CookieProfile（DatabaseUtil）+ WebView 私有 SQLite 直读，
 * 已按 R2 禁令废弃：档案只走 CookieVault（Keystore 加密 + SharedPreferences
 * 存密文），登录态只从 WebView 的公开 CookieManager API 取回。
 * 旧 Room CookieProfile 表保留但不再使用（stage-1 再定迁移/删除）。
 */
class CookiesViewModel(
    private val cookieVault: CookieVault,
    private val tideDlBridge: TideDlBridge,
) : ViewModel() {

    data class ViewState(
        /** 正在编辑/删除的已有档案；null = 新建。 */
        val editingProfile: CookieProfile? = null,
        /** WebView 登录页要打开的 URL（新建默认 https://，编辑时取档案的登录 URL）。 */
        val editingLoginUrl: String = "https://",
        /** 手动粘贴的 Netscape 文本（备用导入途径）。 */
        val editingContent: String = "",
    )

    private val mutableCookiesFlow = MutableStateFlow<List<CookieProfile>>(emptyList())
    /** 全部 vault 档案（仅元数据 + 密文，不解密）。 */
    val cookiesFlow = mutableCookiesFlow.asStateFlow()

    private val mutableStateFlow = MutableStateFlow(ViewState())
    val stateFlow = mutableStateFlow.asStateFlow()
    private val state
        get() = stateFlow.value

    init {
        refresh()
    }

    /** 从 vault 重读档案列表（IO）。 */
    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            mutableCookiesFlow.update { cookieVault.listAllProfiles() }
        }
    }

    fun setEditingProfile(profile: CookieProfile? = null) {
        mutableStateFlow.update {
            it.copy(
                editingProfile = profile,
                editingLoginUrl = profile?.let { SiteCatalog.loginUrlForSiteKey(it.siteKey) }
                    ?: "https://",
                editingContent = "",
            )
        }
    }

    fun deleteCookieProfile(profile: CookieProfile? = state.editingProfile) {
        val target = profile ?: return
        viewModelScope.launch(Dispatchers.IO) {
            cookieVault.deleteSite(target.siteKey)
            refresh()
        }
    }

    /**
     * WebView 登录后：用公开 CookieManager API 取回该站 Cookie，加密进 vault。
     * 不读 WebView 私有 SQLite（禁令）。无 Cookie / 解析为空时静默跳过。
     */
    fun refreshFromWebView(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val header = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (header.isNullOrBlank()) return@launch
            val domain = runCatching { android.net.Uri.parse(url).host }.getOrNull().orEmpty()
            val entries = NetscapeCookieParser.parseCookieHeader(header, domain).entries
            if (entries.isEmpty()) return@launch
            val siteKey = tideDlBridge.cookieSiteKey(url)
            runCatching { cookieVault.importCookies(siteKey, entries) }
                .onSuccess { Log.d(TAG, cookieVault.safeDescription(it)) }
                .onFailure { Log.w(TAG, "WebView Cookie 导入失败：$siteKey", it) }
            refresh()
        }
    }

    /** 手动粘贴 Netscape 文本导入（备用途径）：按当前编辑 URL 的站点隔离存放。 */
    fun generateNewCookies(content: String) {
        viewModelScope.launch(Dispatchers.IO) { importNetscape(content) }
    }

    fun updateUrl(url: String) {
        mutableStateFlow.update { it.copy(editingLoginUrl = url) }
    }

    fun updateContent(content: String) {
        mutableStateFlow.update { it.copy(editingContent = content) }
    }

    /** 保存当前编辑：把 editingContent（Netscape 文本）导入 vault。 */
    fun updateCookieProfile() {
        viewModelScope.launch(Dispatchers.IO) { importNetscape(state.editingContent) }
    }

    /** 一键清除：删除全部 vault 档案（WebView 侧的清除由调用页另行处理）。 */
    fun clearAll() {
        viewModelScope.launch(Dispatchers.IO) {
            cookieVault.clearAll()
            refresh()
        }
    }

    /** 导出全部档案的 Netscape 文本（调用方须在 IO 线程调用，写入用户选定的文件）。 */
    fun exportAllNetscape(): String =
        mutableCookiesFlow.value.joinToString("\n") { cookieVault.exportNetscape(it.siteKey) }

    private fun importNetscape(content: String) {
        val outcome = NetscapeCookieParser.parseNetscape(content)
        if (outcome.entries.isEmpty()) return
        val siteKey = tideDlBridge.cookieSiteKey(state.editingLoginUrl)
        runCatching { cookieVault.importCookies(siteKey, outcome.entries) }
            .onSuccess { Log.d(TAG, cookieVault.safeDescription(it)) }
            .onFailure { Log.w(TAG, "Cookie 导入失败：$siteKey", it) }
        refresh()
    }
}
