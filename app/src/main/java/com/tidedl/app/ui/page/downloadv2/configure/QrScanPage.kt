package com.tidedl.app.ui.page.downloadv2.configure

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.tidedl.app.R
import com.tidedl.app.util.findURLsFromString
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "QrScanDialog"

/**
 * TideDL 二维码扫码入口（P0）：CameraX 取景 + ZXing 离线解码，不依赖 Play Services。
 * 扫到含链接的二维码后把全部链接交给调用方（由调用方一次入队）；扫到无链接的
 * 二维码时只提示、不关闭。相机权限被拒时显示提示，不静默失败。
 */
@Composable
fun QrScanDialog(
    onResult: (List<String>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    var noLinkMessage by remember { mutableStateOf(false) }
    val handled = remember { AtomicBoolean(false) }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            hasPermission = granted
            permissionDenied = !granted
        }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { cameraExecutor.shutdown() } }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (hasPermission) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val previewView = PreviewView(ctx)
                            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                            cameraProviderFuture.addListener(
                                {
                                    val cameraProvider = cameraProviderFuture.get()
                                    val preview =
                                        Preview.Builder().build().also {
                                            it.setSurfaceProvider(previewView.surfaceProvider)
                                        }
                                    val imageAnalysis =
                                        ImageAnalysis.Builder()
                                            .setBackpressureStrategy(
                                                ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                                            )
                                            .build()
                                            .also { analysis ->
                                                analysis.setAnalyzer(
                                                    cameraExecutor,
                                                    QrCodeAnalyzer { text ->
                                                        if (!handled.compareAndSet(false, true)) {
                                                            return@QrCodeAnalyzer
                                                        }
                                                        val urls =
                                                            findURLsFromString(text).toSet().toList()
                                                        if (urls.isNotEmpty()) {
                                                            onResult(urls)
                                                        } else {
                                                            handled.set(false)
                                                            noLinkMessage = true
                                                        }
                                                    },
                                                )
                                            }
                                    try {
                                        cameraProvider.unbindAll()
                                        cameraProvider.bindToLifecycle(
                                            lifecycleOwner,
                                            CameraSelector.DEFAULT_BACK_CAMERA,
                                            preview,
                                            imageAnalysis,
                                        )
                                    } catch (e: Exception) {
                                        Log.e(TAG, "绑定相机失败", e)
                                    }
                                },
                                ContextCompat.getMainExecutor(ctx),
                            )
                            previewView
                        },
                    )
                }
                // 顶栏：标题 + 关闭。
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            // 半透明衬底：取景画面再亮，标题/关闭按钮也可辨认。
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                            .statusBarsPadding()
                            .padding(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.tidedl_qr_scan_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                    )
                    IconButton(
                        onClick = onDismissRequest,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.close),
                        )
                    }
                }
                // 底部提示：扫码说明 / 无链接 / 权限被拒。
                val hint =
                    when {
                        permissionDenied ->
                            stringResource(R.string.tidedl_qr_camera_permission_required)
                        noLinkMessage -> stringResource(R.string.tidedl_qr_no_link_found)
                        else -> stringResource(R.string.tidedl_qr_scan_hint)
                    }
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 48.dp)
                            .background(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                                MaterialTheme.shapes.medium,
                            )
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** ZXing 二维码解码器：取 Y 平面亮度，行距不一致时先按行拷成紧凑数组。 */
private class QrCodeAnalyzer(
    private val onDecoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {
    private val decoding = AtomicBoolean(false)
    private val reader = QRCodeReader()
    private val hints =
        mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to
                listOf(com.google.zxing.BarcodeFormat.QR_CODE),
        )

    override fun analyze(image: ImageProxy) {
        if (!decoding.compareAndSet(false, true)) {
            image.close()
            return
        }
        try {
            val yuvImage = image.image ?: return
            val yPlane = yuvImage.planes[0]
            val yBuffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val width = image.width
            val height = image.height
            val yuvData =
                if (rowStride == width) {
                    ByteArray(yBuffer.remaining()).also { yBuffer.get(it) }
                } else {
                    // 逐行拷，跳过每行尾部的填充字节。
                    val packed = ByteArray(width * height)
                    val row = ByteArray(rowStride)
                    yBuffer.rewind()
                    for (y in 0 until height) {
                        yBuffer.get(row, 0, rowStride)
                        row.copyInto(packed, y * width, 0, width)
                    }
                    packed
                }
            val source = PlanarYUVLuminanceSource(yuvData, width, height, 0, 0, width, height, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            runCatching { reader.decode(bitmap, hints) }
                .onSuccess { result -> onDecoded(result.text) }
        } catch (e: Exception) {
            // 未扫到二维码时 ZXing 抛 NotFoundException：正常情况，忽略即可。
            if (e !is com.google.zxing.NotFoundException) {
                Log.w(TAG, "二维码解码异常", e)
            }
        } finally {
            decoding.set(false)
            image.close()
        }
    }
}
