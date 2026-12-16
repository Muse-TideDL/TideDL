package com.tidedl.app.ui.page.subscription

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tidedl.app.R
import com.tidedl.app.tidedl.SubscriptionManager
import com.tidedl.app.tidedl.db.SubscriptionEntity
import com.tidedl.app.ui.page.settings.BasePreferencePage
import com.tidedl.app.util.ToastUtil
import com.tidedl.core.queue.SubscriptionMode
import com.tidedl.core.queue.SubscriptionPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 第十一轮订阅管理页：列表、启停、立即检查、删除、最近检查结果。
 * 入口在侧边栏（克制：不占主流程）。后台可靠性边界在页内明示：
 * 厂商省电可能延迟周期检查，可手动立即检查，新内容不丢。
 */
@Composable
fun SubscriptionPage(onNavigateBack: () -> Unit) {
    val manager: SubscriptionManager = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val subscriptions by manager.subscriptions.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var checkingId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<SubscriptionEntity?>(null) }

    LaunchedEffect(Unit) { manager.refresh() }

    BasePreferencePage(
        title = stringResource(R.string.tidedl_subscriptions),
        onBack = onNavigateBack,
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier.padding(paddingValues).padding(horizontal = 16.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.tidedl_subscription_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { showAddDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.tidedl_subscription_add))
                }
                Spacer(Modifier.height(16.dp))
                if (subscriptions.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Subscriptions,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        Text(
                            text = stringResource(R.string.tidedl_subscription_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                }
            }
            items(subscriptions, key = { it.id }) { sub ->
                SubscriptionCard(
                    sub = sub,
                    checking = checkingId == sub.id,
                    onEnabledChange = { enabled ->
                        scope.launch { manager.setEnabled(sub.id, enabled) }
                    },
                    onCheckNow = {
                        scope.launch {
                            checkingId = sub.id
                            val outcome = manager.checkNow(sub.id)
                            checkingId = null
                            ToastUtil.makeToastSuspend(outcome.message)
                        }
                    },
                    onDelete = { pendingDelete = sub },
                )
                Spacer(Modifier.height(12.dp))
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showAddDialog) {
        AddSubscriptionDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { url, mode, interval, wifiOnly, firstLatest ->
                scope.launch {
                    manager.add(url, mode, interval, wifiOnly, firstLatest)
                        .onSuccess {
                            showAddDialog = false
                            ToastUtil.makeToastSuspend(
                                context.getString(R.string.tidedl_subscription_added),
                            )
                        }
                        .onFailure { e ->
                            ToastUtil.makeToastSuspend(
                                e.message
                                    ?: context.getString(R.string.tidedl_subscription_add_failed),
                            )
                        }
                }
            },
        )
    }

    pendingDelete?.let { sub ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.tidedl_subscription_delete)) },
            text = {
                Text(
                    stringResource(
                        R.string.tidedl_subscription_delete_confirm,
                        sub.title ?: sub.sourceUrl,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch { manager.delete(sub.id) }
                        pendingDelete = null
                    },
                ) {
                    Text(stringResource(R.string.tidedl_subscription_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun SubscriptionCard(
    sub: SubscriptionEntity,
    checking: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    onDelete: () -> Unit,
) {
    val modeLabel = stringResource(
        when (sub.mode) {
            SubscriptionMode.AUDIO.name -> R.string.tidedl_subscription_mode_audio
            SubscriptionMode.IMAGE.name -> R.string.tidedl_subscription_mode_image
            else -> R.string.tidedl_subscription_mode_video
        },
    )
    val intervalLabel = stringResource(
        when (sub.intervalMinutes) {
            60 -> R.string.tidedl_subscription_interval_1h
            1440 -> R.string.tidedl_subscription_interval_daily
            else -> R.string.tidedl_subscription_interval_6h
        },
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = sub.title ?: sub.sourceUrl,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                    )
                    Text(
                        text = sub.sourceUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Switch(checked = sub.enabled, onCheckedChange = onEnabledChange)
            }
            Spacer(Modifier.height(8.dp))
            val disabledLabel = stringResource(R.string.tidedl_subscription_disabled)
            Text(
                text = buildString {
                    append(modeLabel)
                    append(" · ")
                    append(intervalLabel)
                    if (sub.wifiOnly) append(" · Wi-Fi")
                    if (!sub.enabled) append(" · ").append(disabledLabel)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sub.lastCheckAtMillis > 0L) {
                val time = remember(sub.lastCheckAtMillis) {
                    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                        .format(Date(sub.lastCheckAtMillis))
                }
                Text(
                    text = stringResource(R.string.tidedl_subscription_last_check, time),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            sub.lastResult?.let { result ->
                Text(
                    text = result,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (SubscriptionPolicy.shouldNoticeFailures(sub.consecutiveFailures)) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (SubscriptionPolicy.shouldNoticeFailures(sub.consecutiveFailures)) {
                Text(
                    text = stringResource(
                        R.string.tidedl_subscription_failures,
                        sub.consecutiveFailures,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onCheckNow, enabled = !checking) {
                    if (checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = null)
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(
                            if (checking) {
                                R.string.tidedl_subscription_checking
                            } else {
                                R.string.tidedl_subscription_check_now
                            },
                        ),
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(
                            R.string.tidedl_subscription_delete,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AddSubscriptionDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, SubscriptionMode, Int, Boolean, Int) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(SubscriptionMode.VIDEO) }
    var interval by remember { mutableStateOf(360) }
    var wifiOnly by remember { mutableStateOf(false) }
    var firstLatest by remember { mutableStateOf(0) }
    val urlValid = SubscriptionPolicy.validateSourceUrl(url) == null
    // 非空且无效时就地红字给原因（空输入先不报错，避免一打开就红）。
    val showUrlError = url.isNotBlank() && !urlValid

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tidedl_subscription_add)) },
        text = {
            Column {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = false,
                    isError = showUrlError,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.tidedl_subscription_url)) },
                    supportingText = {
                        if (showUrlError) {
                            Text(
                                text = stringResource(
                                    R.string.tidedl_subscription_url_invalid
                                ),
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Text(stringResource(R.string.tidedl_subscription_url_hint))
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tidedl_subscription_mode),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(
                        SubscriptionMode.VIDEO to R.string.tidedl_subscription_mode_video,
                        SubscriptionMode.AUDIO to R.string.tidedl_subscription_mode_audio,
                        SubscriptionMode.IMAGE to R.string.tidedl_subscription_mode_image,
                    ).forEach { (value, labelRes) ->
                        FilterChip(
                            selected = mode == value,
                            onClick = { mode = value },
                            label = { Text(stringResource(labelRes)) },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tidedl_subscription_interval),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(
                        60 to R.string.tidedl_subscription_interval_1h,
                        360 to R.string.tidedl_subscription_interval_6h,
                        1440 to R.string.tidedl_subscription_interval_daily,
                    ).forEach { (value, labelRes) ->
                        FilterChip(
                            selected = interval == value,
                            onClick = { interval = value },
                            label = { Text(stringResource(labelRes)) },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tidedl_subscription_first_run),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(
                        0 to R.string.tidedl_subscription_first_none,
                        1 to R.string.tidedl_subscription_first_1,
                        3 to R.string.tidedl_subscription_first_3,
                        5 to R.string.tidedl_subscription_first_5,
                    ).forEach { (value, labelRes) ->
                        FilterChip(
                            selected = firstLatest == value,
                            onClick = { firstLatest = value },
                            label = { Text(stringResource(labelRes)) },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = wifiOnly, onCheckedChange = { wifiOnly = it })
                    Text(
                        text = stringResource(R.string.tidedl_subscription_wifi_only),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(url, mode, interval, wifiOnly, firstLatest) },
                enabled = urlValid,
            ) {
                Text(stringResource(R.string.tidedl_subscription_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
