package com.tidedl.app.ui.component

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tidedl.app.R
import com.tidedl.app.tidedl.FrameExporter
import com.tidedl.app.util.ToastUtil
import com.tidedl.core.frame.FrameExportPolicy
import com.tidedl.core.frame.FrameExportPolicy.FrameFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 第十三轮：单帧导出底部卡。滑杆 + 时间输入双向同步，停稳 400ms 后
 * 生成预览帧；导出按钮固定在卡片底部，键盘弹起时 imePadding 顶起，
 * 内容区独立滚动，不会被挤出屏幕。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FrameExportSheet(
    videoPath: String,
    videoTitle: String,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var durationSec by remember(videoPath) { mutableDoubleStateOf(-1.0) }
    var timeSec by remember(videoPath) { mutableDoubleStateOf(0.0) }
    var timeText by remember(videoPath) { mutableStateOf("00:00") }
    var format by remember { mutableStateOf(FrameFormat.JPG) }
    var preview by remember(videoPath) { mutableStateOf<Bitmap?>(null) }
    var previewLoading by remember(videoPath) { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    LaunchedEffect(videoPath) {
        val duration = FrameExporter.probeDurationSec(context, videoPath)
        durationSec = duration
        if (duration > 0) {
            // 默认落在 10% 处，避开片头黑帧。
            val initial = FrameExportPolicy.clampTime(duration * 0.1, duration)
            timeSec = initial
            timeText = FrameExportPolicy.formatTimestamp(initial)
        }
    }

    // 预览防抖：滑杆/输入停稳后才跑 ffmpeg，避免拖动时连发进程。
    LaunchedEffect(videoPath, timeSec) {
        if (durationSec < 0) return@LaunchedEffect
        previewLoading = true
        delay(400)
        preview = FrameExporter.previewFrame(context, videoPath, timeSec)
        previewLoading = false
    }

    val parsedTime = FrameExportPolicy.parseTimeInput(timeText)
    val timeValid = parsedTime != null

    TideDLModalBottomSheet(
        onDismissRequest = { if (!exporting) onDismissRequest() },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Text(
                text = stringResource(R.string.tidedl_frame_export_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = videoTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Spacer(Modifier.height(16.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = preview
                    when {
                        // 探测期（durationSec<0）不是预览失败：转圈 + 正在读取。
                        durationSec < 0 -> Column(
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            Text(
                                text = stringResource(R.string.tidedl_frame_reading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        bitmap != null -> Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                            contentScale = ContentScale.Crop,
                        )
                        previewLoading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            Text(
                                text = stringResource(R.string.tidedl_frame_preview_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = stringResource(R.string.tidedl_frame_preview_failed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }

                if (durationSec > 0) {
                    Slider(
                        value = timeSec.toFloat(),
                        onValueChange = { value ->
                            val clamped = FrameExportPolicy.clampTime(value.toDouble(), durationSec)
                            timeSec = clamped
                            timeText = FrameExportPolicy.formatTimestamp(clamped)
                        },
                        valueRange = 0f..durationSec.toFloat(),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = FrameExportPolicy.formatTimestamp(timeSec),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.tidedl_frame_duration,
                                FrameExportPolicy.formatTimestamp(durationSec),
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (durationSec == 0.0) {
                    Text(
                        text = stringResource(R.string.tidedl_frame_duration_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }

                OutlinedTextField(
                    value = timeText,
                    onValueChange = { text ->
                        timeText = text
                        FrameExportPolicy.parseTimeInput(text)?.let { parsed ->
                            timeSec = FrameExportPolicy.clampTime(parsed, durationSec)
                        }
                    },
                    label = { Text(stringResource(R.string.tidedl_frame_time_label)) },
                    isError = !timeValid,
                    supportingText = {
                        if (!timeValid) {
                            Text(stringResource(R.string.tidedl_frame_time_invalid))
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )

                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.tidedl_frame_format),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    FilterChip(
                        selected = format == FrameFormat.JPG,
                        onClick = { format = FrameFormat.JPG },
                        label = { Text("JPG") },
                    )
                    FilterChip(
                        selected = format == FrameFormat.PNG,
                        onClick = { format = FrameFormat.PNG },
                        label = { Text("PNG") },
                    )
                }
                Spacer(Modifier.height(16.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismissRequest, enabled = !exporting) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = {
                        exporting = true
                        scope.launch {
                            val target = FrameExportPolicy.clampTime(timeSec, durationSec)
                            val result = FrameExporter.exportFrame(
                                context, videoPath, videoTitle, target, format,
                            )
                            exporting = false
                            result.fold(
                                onSuccess = { saved ->
                                    ToastUtil.makeToast(
                                        context.getString(
                                            R.string.tidedl_frame_export_done, saved,
                                        )
                                    )
                                    onDismissRequest()
                                },
                                onFailure = {
                                    ToastUtil.makeToast(
                                        context.getString(R.string.tidedl_frame_export_failed)
                                    )
                                },
                            )
                        }
                    },
                    enabled = timeValid && !exporting && durationSec >= 0,
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    if (exporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.tidedl_frame_exporting),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    } else {
                        Text(stringResource(R.string.tidedl_frame_export))
                    }
                }
            }
        }
    }
}
