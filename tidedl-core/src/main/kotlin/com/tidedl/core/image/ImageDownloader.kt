package com.tidedl.core.image

import com.tidedl.core.engine.DownloadProgress
import com.tidedl.core.engine.ErrorCode
import com.tidedl.core.engine.ProgressListener
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.naming.NamingTemplate
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** 一张已下载完成的图片。 */
data class CompletedImage(
    val request: ImageDownloadRequest,
    val filePath: String,
    val bytes: Long,
)

/** 一张下载失败的图片（单项失败不拖垮整组，调用方可单独重试）。 */
data class FailedImage(
    val request: ImageDownloadRequest,
    val code: ErrorCode,
    val message: String,
)

/** 一次图片子任务的执行结果。 */
data class ImageDownloadResult(
    val taskId: String,
    /** 下载完成的图片（含本次新下 + 去重命中已存在的文件）。 */
    val completed: List<CompletedImage>,
    /** 去重跳过的请求（调用方已提供的 dedupKey 集合命中）。 */
    val skippedDedup: List<ImageDownloadRequest>,
    val failed: List<FailedImage>,
    /** 是否被取消（取消时 .part 保留，下次可断点续传）。 */
    val cancelled: Boolean,
    /** 本次图片实际落盘的目录（图集模板解析后的绝对路径）。 */
    val outputDir: String,
) {
    val completedCount: Int get() = completed.size
    val failedCount: Int get() = failed.size
    /** 全部成功（含去重跳过）时为 true；部分失败时为 false，调用方按失败处理以便重试补下。 */
    val allSucceeded: Boolean get() = failed.isEmpty() && !cancelled
}

/**
 * 原生图片下载器（M1，图片下载器；方案 B：不引入 gallery-dl）。
 *
 * 纯 Kotlin + JVM 标准库：网络经 [ImageHttpClient] 注入（壳工程给 OkHttp
 * 实现），文件经 java.io；不依赖协程/Android，跑在调用方的后台线程。
 *
 * 行为：
 * - 按 [ImageDownloadRequest] 逐张下载；文件名即请求里的 `001.jpg` 形式，
 *   落盘目录按计划书图集模板 `{站点}/{作者}/{帖子ID}/` 解析
 *   （[resolveOutputDir]，非法字符清理走 [NamingTemplate]）。
 * - 去重：调用方已提供的 dedupKey 命中则跳过；目标文件已存在且非空也跳过
 *   （同 URL 重复入队不再重复下载）；同一次执行内重复 dedupKey 只下一张。
 * - 断点续传：在途文件写 `<name>.part`，存在 .part 时发 `Range` 续传；
 *   服务器不支持 Range（回 200）时删 .part 从头下；成功后 .part 改名
 *   为正式文件；取消/失败都保留 .part 供下次续传。
 * - 失败重试：网络异常 / 5xx / 429 按 [maxRetries] 重试（线性退避）；
 *   404、403、非图片 Content-Type、其它 4xx 不重试，直接记失败。
 * - 进度：[ProgressListener] 按已完成字节聚合上报（总大小全部已知时
 *   才有 fraction，否则为 null、UI 显示不定进度）；回调节流
 *   [progressThrottleMillis]，单项完成时必报一次。
 * - 取消：每读一块检查 [isCancelled]，取消后立即停，保留 .part。
 *
 * 注意：本类不写 Room、不调 insertInfo；完成后的入库（历史 + 媒体库扫描）
 * 由壳工程的 TideDlImageExecutor 做。
 */
class ImageDownloader(
    private val client: ImageHttpClient,
    private val maxRetries: Int = 3,
    private val retryDelayMillis: Long = 500,
    private val progressThrottleMillis: Long = 200,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    fun download(
        taskId: String,
        requests: List<ImageDownloadRequest>,
        outputRootDir: File,
        siteId: String?,
        author: String?,
        postId: String?,
        alreadyDownloadedDedupKeys: Set<String> = emptySet(),
        headers: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false },
        listener: ProgressListener = {},
    ): ImageDownloadResult {
        val outputDir = resolveOutputDir(outputRootDir, siteId, author, postId)
        outputDir.mkdirs()
        val completed = mutableListOf<CompletedImage>()
        val skipped = mutableListOf<ImageDownloadRequest>()
        val failed = mutableListOf<FailedImage>()
        val doneDedupKeys = alreadyDownloadedDedupKeys.toMutableSet()
        var cancelled = false

        // 总大小：全部已知才有意义（否则 UI 显示不定进度）。
        val knownTotalBytes =
            if (requests.isNotEmpty() && requests.all { it.image.fileSizeBytes != null }) {
                requests.sumOf { it.image.fileSizeBytes!! }
            } else {
                null
            }
        var completedBytes = 0L
        var lastReportMillis = 0L
        fun report(force: Boolean = false) {
            val now = nowMillis()
            if (!force && now - lastReportMillis < progressThrottleMillis) return
            lastReportMillis = now
            listener(
                DownloadProgress(
                    taskId = taskId,
                    downloadedBytes = completedBytes,
                    totalBytes = knownTotalBytes,
                ),
            )
        }

        for (request in requests) {
            if (isCancelled()) {
                cancelled = true
                break
            }
            if (request.dedupKey in doneDedupKeys) {
                skipped += request
                continue
            }
            val target = File(outputDir, request.fileName)
            val part = File(outputDir, request.fileName + ".part")
            if (target.exists() && target.length() > 0) {
                // 已存在完整文件：去重命中，不重复下载。
                completed += CompletedImage(request, target.absolutePath, target.length())
                completedBytes += target.length()
                doneDedupKeys += request.dedupKey
                report(force = true)
                continue
            }
            if (target.exists()) target.delete()
            when (
                val outcome = downloadOne(
                    request = request,
                    target = target,
                    part = part,
                    headers = headers,
                    isCancelled = isCancelled,
                    onBytes = { bytes ->
                        completedBytes += bytes
                        report()
                    },
                )
            ) {
                is OneOutcome.Done -> {
                    completed += CompletedImage(request, target.absolutePath, outcome.bytes)
                    doneDedupKeys += request.dedupKey
                    report(force = true)
                }
                is OneOutcome.Failed -> failed += FailedImage(request, outcome.code, outcome.message)
                is OneOutcome.Cancelled -> {
                    cancelled = true
                    break
                }
            }
        }
        report(force = true)
        return ImageDownloadResult(
            taskId = taskId,
            completed = completed,
            skippedDedup = skipped,
            failed = failed,
            cancelled = cancelled,
            outputDir = outputDir.absolutePath,
        )
    }

    /** 图集落盘目录：`<root>/<站点>/<作者>/<帖子ID>/`，段清理走 NamingTemplate。 */
    fun resolveOutputDir(
        outputRootDir: File,
        siteId: String?,
        author: String?,
        postId: String?,
    ): File {
        val relative = NamingTemplate.render(
            "{site}/{author}/{postId}",
            NamingTemplate.Vars(site = siteId, author = author, postId = postId),
        )
        return if (relative.isBlank()) outputRootDir else File(outputRootDir, relative)
    }

    private sealed interface OneOutcome {
        data class Done(val bytes: Long) : OneOutcome
        data class Failed(val code: ErrorCode, val message: String) : OneOutcome
        data object Cancelled : OneOutcome
    }

    /** 单张图的执行步：重试时返回 Retry（带上次失败原因），由外层 while 循环再试一次。 */
    private sealed interface StepOutcome {
        data class Finish(val outcome: OneOutcome) : StepOutcome
        data class Retry(val message: String) : StepOutcome
    }

    private fun downloadOne(
        request: ImageDownloadRequest,
        target: File,
        part: File,
        headers: Map<String, String>,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): OneOutcome {
        var attempt = 0
        var lastMessage = "下载失败"
        while (true) {
            if (isCancelled()) return OneOutcome.Cancelled
            when (val step = downloadAttempt(request, target, part, headers, isCancelled, onBytes)) {
                is StepOutcome.Finish -> return step.outcome
                is StepOutcome.Retry -> {
                    lastMessage = step.message
                    attempt++
                    if (attempt > maxRetries) {
                        return OneOutcome.Failed(ErrorCode.NETWORK, lastMessage)
                    }
                    sleeper(retryDelayMillis * attempt)
                }
            }
        }
    }

    private fun downloadAttempt(
        request: ImageDownloadRequest,
        target: File,
        part: File,
        headers: Map<String, String>,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): StepOutcome {
        val partSize = if (part.exists()) part.length() else 0L
        val response = try {
            client.get(
                ImageHttpRequest(
                    url = request.url,
                    headers = headers,
                    rangeStart = partSize.takeIf { it > 0 },
                ),
            )
        } catch (e: IOException) {
            return StepOutcome.Retry("网络错误：${e.message ?: "连接失败"}")
        } catch (e: Exception) {
            return StepOutcome.Finish(OneOutcome.Failed(ErrorCode.UNKNOWN, "下载异常：${e.message ?: "未知错误"}"))
        }
        response.use { resp ->
            when (resp.statusCode) {
                404 -> return StepOutcome.Finish(OneOutcome.Failed(ErrorCode.NOT_FOUND, "图片不存在或已被删除"))
                403 -> return StepOutcome.Finish(OneOutcome.Failed(ErrorCode.NEED_LOGIN, "需要登录后才能下载该图片"))
                429 -> return StepOutcome.Retry("请求过于频繁，稍后重试")
                in 400..499 -> return StepOutcome.Finish(
                    OneOutcome.Failed(ErrorCode.UNKNOWN, "下载失败（HTTP ${resp.statusCode}）"),
                )
                in 500..599 -> return StepOutcome.Retry("服务器错误（HTTP ${resp.statusCode}）")
                200, 206 -> {
                    // 200 = 服务器不支持 Range：删 .part 从头下（只在续传偏移 >0 时发生）。
                    if (resp.statusCode == 200 && partSize > 0) {
                        part.delete()
                    }
                    val contentType = resp.contentType
                    if (contentType != null && !contentType.trim().lowercase().startsWith("image/")) {
                        return StepOutcome.Finish(
                            OneOutcome.Failed(ErrorCode.UNKNOWN, "服务器返回的不是图片（$contentType）"),
                        )
                    }
                    val append = resp.statusCode == 206 && partSize > 0
                    return try {
                        val written = copyStream(
                            input = resp.body,
                            part = part,
                            append = append,
                            isCancelled = isCancelled,
                            onBytes = onBytes,
                        )
                        if (written == null) {
                            StepOutcome.Finish(OneOutcome.Cancelled)
                        } else {
                            val totalBytes = (if (append) partSize else 0L) + written
                            if (!part.renameTo(target)) {
                                // 改名失败（如目标突然出现）：删目标再试一次。
                                target.delete()
                                if (!part.renameTo(target)) {
                                    return StepOutcome.Finish(OneOutcome.Failed(ErrorCode.UNKNOWN, "保存文件失败"))
                                }
                            }
                            StepOutcome.Finish(OneOutcome.Done(totalBytes))
                        }
                    } catch (e: IOException) {
                        StepOutcome.Retry("网络错误：${e.message ?: "传输中断"}")
                    }
                }
                else -> return StepOutcome.Finish(
                    OneOutcome.Failed(ErrorCode.UNKNOWN, "下载失败（HTTP ${resp.statusCode}）"),
                )
            }
        }
    }

    /**
     * 流式写盘：每块检查取消；取消返回 null（.part 保留）。
     * 返回本次写入的字节数。
     */
    private fun copyStream(
        input: java.io.InputStream,
        part: File,
        append: Boolean,
        isCancelled: () -> Boolean,
        onBytes: (Long) -> Unit,
    ): Long? {
        val buffer = ByteArray(8192)
        var written = 0L
        FileOutputStream(part, append).use { out ->
            while (true) {
                if (isCancelled()) return null
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                written += read
                onBytes(read.toLong())
            }
            out.flush()
        }
        return written
    }
}
