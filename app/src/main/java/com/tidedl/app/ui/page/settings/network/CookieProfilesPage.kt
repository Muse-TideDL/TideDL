package com.tidedl.app.ui.page.settings.network

import android.content.res.Configuration
import android.webkit.CookieManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.GeneratingTokens
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.R
import com.tidedl.core.cookie.CookieProfile
import com.tidedl.app.ui.common.HapticFeedback.slightHapticFeedback
import com.tidedl.app.ui.common.booleanState
import com.tidedl.app.ui.component.BackButton
import com.tidedl.app.ui.component.ConfirmButton
import com.tidedl.app.ui.component.DialogSwitchItem
import com.tidedl.app.ui.component.DismissButton
import com.tidedl.app.ui.component.HelpDialog
import com.tidedl.app.ui.component.PasteFromClipBoardButton
import com.tidedl.app.ui.component.PreferenceItemVariant
import com.tidedl.app.ui.component.PreferenceSwitchWithContainer
import com.tidedl.app.ui.component.TideDLDialog
import com.tidedl.app.ui.component.TextButtonWithIcon
import com.tidedl.app.ui.theme.TideDLTheme
import com.tidedl.app.ui.theme.generateLabelColor
import com.tidedl.app.util.COOKIES
import com.tidedl.app.util.PreferenceUtil.getBoolean
import com.tidedl.app.util.PreferenceUtil.updateBoolean
import com.tidedl.app.util.USER_AGENT
import com.tidedl.app.util.matchUrlFromClipboard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CookieProfilePage(
    cookiesViewModel: CookiesViewModel,
    navigateToCookieGeneratorPage: () -> Unit = {},
    onNavigateBack: () -> Unit = {},
) {
    val scrollBehavior =
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
            rememberTopAppBarState(),
            canScroll = { true },
        )
    val cookies = cookiesViewModel.cookiesFlow.collectAsState(emptyList()).value
    val scope = rememberCoroutineScope()
    val hapticFeedback = LocalHapticFeedback.current
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val state by cookiesViewModel.stateFlow.collectAsStateWithLifecycle()
    var showClearCookieDialog by remember { mutableStateOf(false) }
    var isCookieEnabled by remember { mutableStateOf(COOKIES.getBoolean()) }
    val cookieManager = CookieManager.getInstance()
    var showHelpDialog by remember { mutableStateOf(false) }
    val view = LocalView.current

    var shouldUpdateCookies by remember { mutableStateOf(false) }

    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    // Stage-0：不再从 WebView 私有 SQLite 读 Cookie、也不再写明文 cookies.txt。
    // 档案只在 vault 里（Keystore 加密）；这里只做一次重读刷新。
    DisposableEffect(shouldUpdateCookies) {
        cookiesViewModel.refresh()
        onDispose { shouldUpdateCookies = false }
    }

    val exportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/plain")
        ) { uri ->
            uri?.let {
                scope.launch(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(cookiesViewModel.exportAllNetscape().toByteArray())
                    }
                }
            }
        }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(modifier = Modifier, text = stringResource(id = R.string.cookies)) },
                navigationIcon = { BackButton { onNavigateBack() } },
                actions = {
                    var expanded by remember { mutableStateOf(false) }
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(
                            imageVector = Icons.Outlined.HelpOutline,
                            contentDescription = stringResource(R.string.how_does_it_work),
                        )
                    }
                    IconButton(onClick = { expanded = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = stringResource(R.string.show_more_actions),
                        )
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        var userAgent by USER_AGENT.booleanState
                        fun toggleUserAgent(boolean: Boolean = !userAgent) {
                            expanded = false
                            userAgent = boolean
                            USER_AGENT.updateBoolean(boolean)
                        }
                        DropdownMenuItem(
                            modifier =
                                Modifier.toggleable(
                                    value = userAgent,
                                    onValueChange = ::toggleUserAgent,
                                ),
                            leadingIcon = {
                                Checkbox(
                                    checked = userAgent,
                                    onCheckedChange = null,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            },
                            text = { Text(stringResource(id = R.string.ua_header)) },
                            onClick = ::toggleUserAgent,
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.FileCopy, null) },
                            text = { Text(stringResource(id = R.string.export_to_file)) },
                            enabled = cookies.isNotEmpty(),
                            onClick = {
                                expanded = false
                                exportLauncher.launch(
                                    "cookies_exported${System.currentTimeMillis()}.txt"
                                )
                            },
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.DeleteForever, null) },
                            text = { Text(stringResource(id = R.string.clear_all_cookies)) },
                            onClick = {
                                expanded = false
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                showClearCookieDialog = true
                            },
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        LazyColumn(modifier = Modifier, contentPadding = paddingValues) {
            item {
                PreferenceSwitchWithContainer(
                    title = stringResource(R.string.use_cookies),
                    icon = null,
                    isChecked = isCookieEnabled,
                    onClick = {
                        if (isCookieEnabled) {
                            isCookieEnabled = false
                            COOKIES.updateBoolean(false)
                        } else if (
                            (cookies.isEmpty() || !cookieManager.hasCookies()) && !isCookieEnabled
                        ) {
                            showHelpDialog = true
                        } else {
                            isCookieEnabled = true
                            COOKIES.updateBoolean(true)
                        }
                    },
                )
            }
            // 第八轮：老旧/过期档案横幅提醒（只看保存时间元数据）。
            val nowMillis = System.currentTimeMillis()
            val staleProfiles = cookies.filter {
                com.tidedl.core.cookie.CookieHealth.needsReloginHint(
                    com.tidedl.core.cookie.CookieHealth.assess(it, nowMillis)
                )
            }
            if (staleProfiles.isNotEmpty()) {
                item {
                    PreferenceItemVariant(
                        modifier = Modifier.padding(vertical = 4.dp),
                        title = stringResource(id = R.string.tidedl_cookie_stale_banner),
                        description = staleProfiles.joinToString(", ") {
                            it.label ?: it.siteKey
                        },
                        // 点击直达第一个过期档案的重新登录对话框，不再是假动作。
                        onClick = {
                            cookiesViewModel.setEditingProfile(staleProfiles.first())
                            showEditDialog = true
                        },
                        onClickLabel = stringResource(id = R.string.generate_new_cookies),
                    )
                }
            }
            itemsIndexed(cookies) { _, item ->
                val health = com.tidedl.core.cookie.CookieHealth.assess(item, nowMillis)
                val healthText = stringResource(
                    id = when (health) {
                        com.tidedl.core.cookie.CookieHealth.Status.FRESH ->
                            R.string.tidedl_cookie_fresh
                        com.tidedl.core.cookie.CookieHealth.Status.AGING ->
                            R.string.tidedl_cookie_aging
                        com.tidedl.core.cookie.CookieHealth.Status.STALE ->
                            R.string.tidedl_cookie_stale
                        com.tidedl.core.cookie.CookieHealth.Status.EXPIRED ->
                            R.string.tidedl_cookie_expired
                        com.tidedl.core.cookie.CookieHealth.Status.CLEARED ->
                            R.string.tidedl_cookie_cleared
                    }
                )
                PreferenceItemVariant(
                    modifier = Modifier.padding(vertical = 4.dp),
                    title = item.label ?: item.siteKey,
                    description = listOfNotNull(
                        item.label?.let { item.siteKey },
                        stringResource(
                            id = R.string.tidedl_cookie_saved_days,
                            com.tidedl.core.cookie.CookieHealth.ageDays(
                                item.createdAtMillis, nowMillis
                            ),
                            item.cookieCount,
                        ),
                        healthText,
                    ).joinToString(" · "),
                    onClick = {
                        cookiesViewModel.setEditingProfile(item)
                        showEditDialog = true
                    },
                    onClickLabel = stringResource(id = R.string.edit),
                    onLongClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        cookiesViewModel.setEditingProfile(item)
                        showDeleteDialog = true
                    },
                    onLongClickLabel = stringResource(R.string.remove),
                )
            }

            item {
                PreferenceItemVariant(
                    title = stringResource(id = R.string.generate_new_cookies),
                    icon = Icons.Outlined.Add,
                ) {
                    cookiesViewModel.setEditingProfile()
                    showEditDialog = true
                }
            }
            item {
                androidx.compose.material3.HorizontalDivider()
                val cookiesCount = cookies.sumOf { it.cookieCount }
                val siteCount = cookies.size
                Text(
                    text = stringResource(R.string.cookies_in_database, cookiesCount, siteCount),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (showEditDialog) {
        CookieGeneratorDialog(
            cookiesViewModel = cookiesViewModel,
            navigateToCookieGeneratorPage = {
                navigateToCookieGeneratorPage()
            },
        ) {
            showEditDialog = false
            shouldUpdateCookies = true
        }
    }

    if (showDeleteDialog) {
        DeleteCookieDialog(cookiesViewModel) { showDeleteDialog = false }
    }

    if (showHelpDialog) {
        HelpDialog(
            text = stringResource(id = R.string.cookies_usage_msg),
            onDismissRequest = { showHelpDialog = false },
        )
    }
    if (showClearCookieDialog) {
        ClearCookiesDialog(onDismissRequest = { showClearCookieDialog = false }) {
            view.slightHapticFeedback()
            // WebView 侧清 Cookie + vault 侧清档案；两者都清才算“清除全部”。
            cookiesViewModel.clearAll()
            scope
                .launch(Dispatchers.IO) { CookieManager.getInstance().removeAllCookies(null) }
                .invokeOnCompletion { shouldUpdateCookies = true }
        }
    }
}

@Composable
fun CookieGeneratorDialog(
    cookiesViewModel: CookiesViewModel,
    navigateToCookieGeneratorPage: () -> Unit = {},
    onDismissRequest: () -> Unit,
) {

    val state by cookiesViewModel.stateFlow.collectAsStateWithLifecycle()
    val url = state.editingLoginUrl

    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CookieManager.getInstance().flush() } }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        icon = { Icon(Icons.Outlined.Cookie, null) },
        title = { Text(stringResource(R.string.cookies)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    value = url,
                    label = { Text("URL") },
                    onValueChange = { cookiesViewModel.updateUrl(it) },
                    trailingIcon = {
                        PasteFromClipBoardButton {
                            cookiesViewModel.updateUrl(matchUrlFromClipboard(it))
                        }
                    },
                    maxLines = 1,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )

                TextButtonWithIcon(
                    onClick = { navigateToCookieGeneratorPage() },
                    icon = Icons.Outlined.GeneratingTokens,
                    text = stringResource(id = R.string.generate_new_cookies),
                )
            }
        },
        // 对话框本身不收 Netscape 文本（无内容可存），登录态导入在
        // WebView 页关闭时由 refreshFromWebView 完成；按钮如实叫「关闭」，
        // 不再用「确认」假装保存，也不再与「取消」重复。
        confirmButton = {
            ConfirmButton(text = stringResource(id = R.string.close)) {
                onDismissRequest()
            }
        },
    )
}

@Composable
fun DeleteCookieDialog(cookiesViewModel: CookiesViewModel, onDismissRequest: () -> Unit = {}) {
    val state by cookiesViewModel.stateFlow.collectAsState()
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.remove)) },
        text = {
            Text(
                stringResource(R.string.remove_cookie_profile_desc)
                    .format(
                        state.editingProfile?.label ?: state.editingProfile?.siteKey
                            ?: state.editingLoginUrl
                    ),
                style = LocalTextStyle.current.copy(lineBreak = LineBreak.Paragraph),
            )
        },
        dismissButton = { DismissButton { onDismissRequest() } },
        confirmButton = {
            ConfirmButton {
                cookiesViewModel.deleteCookieProfile()
                onDismissRequest()
            }
        },
        icon = { Icon(Icons.Outlined.Delete, null) },
    )
}

@Composable
fun ClearCookiesDialog(onDismissRequest: () -> Unit = {}, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.clear_all_cookies)) },
        text = {
            Text(
                stringResource(R.string.clear_all_cookies_desc),
                style = MaterialTheme.typography.bodyLarge,
            )
        },
        dismissButton = { DismissButton { onDismissRequest() } },
        confirmButton = {
            ConfirmButton {
                onConfirm()
                onDismissRequest()
            }
        },
        icon = { Icon(Icons.Outlined.DeleteForever, null) },
    )
}

@Composable
fun CookiesQuickSettingsDialog(
    onDismissRequest: () -> Unit = {},
    onConfirm: () -> Unit = {},
    cookieProfiles: List<CookieProfile> = emptyList(),
    onCookieProfileClicked: (CookieProfile) -> Unit = {},
    isCookiesEnabled: Boolean = false,
    onCookiesToggled: (Boolean) -> Unit = {},
) {
    TideDLDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            ConfirmButton(
                text = stringResource(id = androidx.appcompat.R.string.abc_action_mode_done)
            ) {
                onDismissRequest()
                onConfirm()
            }
        },
        icon = { Icon(imageVector = Icons.Outlined.Cookie, contentDescription = null) },
        title = {
            Text(text = stringResource(id = R.string.cookies), textAlign = TextAlign.Center)
        },
        text = {
            Column {
                Text(
                    text = stringResource(id = R.string.refresh_cookies_desc),
                    modifier = Modifier.padding(horizontal = 24.dp),
                    //                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.height(12.dp))
                androidx.compose.material3.HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                LazyColumn() {
                    items(items = cookieProfiles) {
                        Row(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .clickable { onCookieProfileClicked(it) }
                                    .padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                    Modifier.padding(end = 12.dp)
                                        .size(16.dp)
                                        .background(
                                            color = it.siteKey.hashCode().generateLabelColor(),
                                            shape = CircleShape,
                                        )
                                        .clearAndSetSemantics {}
                            ) {}
                            Text(
                                text = it.label ?: it.siteKey
                                //                                , style =
                                // MaterialTheme.typography.labelLarge
                                ,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                androidx.compose.material3.HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
                DialogSwitchItem(
                    text = stringResource(id = R.string.use_cookies),
                    value = isCookiesEnabled,
                    onValueChange = onCookiesToggled,
                )
            }
        },
    )
}

@Preview
@Preview(name = "Dark Mode", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun CookiesQuickSettingsDialogPreview() {
    TideDLTheme {
        var isCookiesEnabled by remember { mutableStateOf(false) }
        CookiesQuickSettingsDialog(
            cookieProfiles =
                mutableListOf<CookieProfile>().apply {
                    repeat(4) {
                        add(
                            CookieProfile(
                                id = "preview-$it",
                                siteKey = "example$it.com",
                                label = null,
                                ciphertextBase64 = "preview-ciphertext",
                                ivBase64 = "preview-iv",
                                keyAlias = "preview",
                                cookieCount = 3,
                                createdAtMillis = 0L,
                            )
                        )
                    }
                },
            isCookiesEnabled = isCookiesEnabled,
            onCookiesToggled = { isCookiesEnabled = it },
        )
    }
}
