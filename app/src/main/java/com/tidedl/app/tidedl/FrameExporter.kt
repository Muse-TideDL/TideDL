package com.tidedl.app.tidedl

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.tidedl.app.util.DownloadUtil
import com.tidedl.core.frame.FrameExportPolicy
import com.tidedl.core.frame.FrameExportPolicy.FrameFormat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 第十三轮：单帧导出执行层。纯策略在 core [FrameExportPolicy]，
 * 这里只做 Android 侧：时长探测、ffmpeg 进程、相册写入。
 *
 * 输出位置：Pictures/TideDL（API 29+ 走 MediaStore RELATIVE_PATH，
 * 旧系统写公共 Pictures/TideDL 后 MediaScanner 入库），相册可见。
 * 失败不留半成品：先写 cache 临时文件，成功才入库，失败删临时文件。
 */
object FrameExporter {

    private const val TAG = "FrameExporter"
    private const val ALBUM_DIR = "TideDL"

    /** 探测视频时长（秒）；探测不到返回 0（UI 只钳下限并明示）。 */
    suspend fun probeDurationSec(context: Context, videoPath: String): Double =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                val file = File(videoPath)
                if (file.isFile) {
                    retriever.setDataSource(file.absolutePath)
                } else {
                    retriever.setDataSource(context, Uri.parse(videoPath))
                }
                val millis =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                millis / 1000.0
            } catch (e: Exception) {
                Log.w(TAG, "时长探测失败：$videoPath", e)
                0.0
            } finally {
                runCatching { retriever.release() }
            }
        }

    /**
     * 生成预览帧（限宽 640 的 JPG 位图）。失败返回 null，UI 显示占位，
     * 不阻塞导出本身。
     */
    suspend fun previewFrame(
        context: Context,
        videoPath: String,
        timeSec: Double,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val temp = File(context.cacheDir, "frame_preview_${System.nanoTime()}.jpg")
        try {
            val ok = runFfmpegFrame(context, videoPath, temp, timeSec, FrameFormat.JPG, preview = true)
            if (ok) BitmapFactory.decodeFile(temp.absolutePath) else null
        } catch (e: Exception) {
            Log.w(TAG, "预览帧生成失败", e)
            null
        } finally {
            runCatching { temp.delete() }
        }
    }

    /**
     * 导出单帧到相册。成功返回展示名（如 `Pictures/TideDL/xxx.jpg`），
     * 失败返回 Result.failure，调用方如实 toast，不留半成品。
     */
    suspend fun exportFrame(
        context: Context,
        videoPath: String,
        videoTitle: String,
        timeSec: Double,
        format: FrameFormat,
    ): Result<String> = withContext(Dispatchers.IO) {
        val stem = videoTitle.ifBlank { File(videoPath).nameWithoutExtension }
        val displayName = FrameExportPolicy.outputFileName(stem, timeSec, format)
        val temp = File(context.cacheDir, "frame_export_${System.nanoTime()}.${format.extension}")
        try {
            val ok = runFfmpegFrame(context, videoPath, temp, timeSec, format, preview = false)
            if (!ok || !temp.isFile || temp.length() == 0L) {
                return@withContext Result.failure(
                    IllegalStateException("ffmpeg frame export failed")
                )
            }
            val saved = saveToAlbum(context, temp, displayName, format)
            if (saved == null) {
                Result.failure(IllegalStateException("save to album failed"))
            } else {
                Result.success(saved)
            }
        } catch (e: Exception) {
            Log.w(TAG, "单帧导出失败", e)
            Result.failure(e)
        } finally {
            runCatching { temp.delete() }
        }
    }

    /**
     * 跑 ffmpeg 取帧到 [output]。输入是 SAF Uri 时先拷到 cache 临时文件
     * （ffmpeg 读不了 content://），用后删除。
     */
    private fun runFfmpegFrame(
        context: Context,
        videoPath: String,
        output: File,
        timeSec: Double,
        format: FrameFormat,
        preview: Boolean,
    ): Boolean {
        val ffmpeg = DownloadUtil.findFfmpegBinary() ?: run {
            Log.w(TAG, "未找到随包 ffmpeg")
            return false
        }
        var copiedSource: File? = null
        try {
            val input = File(videoPath)
            val inputPath = if (input.isFile) {
                input.absolutePath
            } else {
                val doc = DocumentFile.fromSingleUri(context, Uri.parse(videoPath))
                val name = doc?.name ?: "video.mp4"
                val ext = name.substringAfterLast('.', "mp4")
                val copy = File(context.cacheDir, "frame_src_${System.nanoTime()}.$ext")
                val stream = context.contentResolver.openInputStream(Uri.parse(videoPath))
                    ?: return false
                stream.use { inputStream ->
                    copy.outputStream().use { inputStream.copyTo(it) }
                }
                copiedSource = copy
                copy.absolutePath
            }
            val args = FrameExportPolicy.ffmpegArgs(
                inputPath, output.absolutePath, timeSec, format, preview,
            )
            val libraryDirs = mutableListOf(context.applicationInfo.nativeLibraryDir)
            runCatching {
                context.filesDir.walkTopDown().maxDepth(4)
                    .filter { it.isFile && it.name.startsWith("libavcodec") }
                    .forEach { it.parentFile?.absolutePath?.let(libraryDirs::add) }
            }
            val process = ProcessBuilder(listOf(ffmpeg.absolutePath) + args)
                .redirectErrorStream(true)
                .apply {
                    environment()["LD_LIBRARY_PATH"] =
                        libraryDirs.distinct().joinToString(":")
                }
                .start()
            val tail = StringBuilder()
            process.inputStream.bufferedReader().forEachLine { line ->
                tail.append(line).append('\n')
                if (tail.length > 4096) tail.delete(0, tail.length - 4096)
            }
            val exit = process.waitFor()
            if (exit != 0) {
                Log.w(TAG, "ffmpeg 取帧失败 exit=$exit：${tail.takeLast(500)}")
            }
            return exit == 0 && output.isFile && output.length() > 0L
        } catch (e: Exception) {
            Log.w(TAG, "ffmpeg 取帧异常", e)
            return false
        } finally {
            copiedSource?.let { runCatching { it.delete() } }
        }
    }

    /** 写入 Pictures/TideDL 并入库；同名自动加序号（MediaStore 自带去重，旧系统手动）。 */
    private fun saveToAlbum(
        context: Context,
        source: File,
        displayName: String,
        format: FrameFormat,
    ): String? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/$ALBUM_DIR",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { it.copyTo(out) }
                } ?: throw IllegalStateException("openOutputStream null")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "${Environment.DIRECTORY_PICTURES}/$ALBUM_DIR/$displayName"
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore 写入失败，删除半成品", e)
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                ALBUM_DIR,
            )
            if (!dir.exists() && !dir.mkdirs()) return null
            var dest = File(dir, displayName)
            var index = 1
            while (dest.exists()) {
                val stem = displayName.substringBeforeLast('.')
                dest = File(dir, "$stem ($index).${format.extension}")
                index++
            }
            try {
                source.inputStream().use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
                MediaScannerConnection.scanFile(
                    context, arrayOf(dest.absolutePath), arrayOf(format.mimeType), null,
                )
                "${Environment.DIRECTORY_PICTURES}/$ALBUM_DIR/${dest.name}"
            } catch (e: Exception) {
                Log.w(TAG, "写入 Pictures 失败，删除半成品", e)
                runCatching { dest.delete() }
                null
            }
        }
    }
}
