package com.tidedl.core.image

import com.tidedl.core.TestHarness
import com.tidedl.core.TestReport
import com.tidedl.core.engine.DownloadOptions
import com.tidedl.core.engine.EngineId
import com.tidedl.core.image.NativeImageExtractor.ImageDownloadRequest
import com.tidedl.core.queue.DownloadTask
import com.tidedl.core.router.MediaKind
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * 原生图片下载器测试（M1，图片下载器）。
 *
 * 只测本模块的纯逻辑：断点续传、失败重试、去重、取消、进度、命名落盘、
 * 引擎接线。网络全部用内存假实现，不发真实请求——不要把“假实现通过”
 * 等同于“真机站点下载通过”（真机验证仍待补）。
 */
object ImageDownloaderTest {

    private fun img(index: Int, url: String, size: Int? = null, ext: String = "jpg"): ImageItem =
        ImageItem(index = index, url = url, width = 100, height = 100, ext = ext, isOriginal = true, fileSizeBytes = size?.toLong())

    private fun req(image: ImageItem, postId: String? = "123", siteId: String? = "x"): ImageDownloadRequest =
        NativeImageExtractor.buildDownloadRequests(listOf(image), postId, siteId).single()

    /** 可配行为的内存假 HTTP 客户端：按 URL 查表，记录请求以便断言。 */
    private class FakeHttpClient(
        var handler: (ImageHttpRequest) -> ImageHttpResponse,
    ) : ImageHttpClient {
        val seenRequests = mutableListOf<ImageHttpRequest>()
        var calls: Int = 0
        override fun get(request: ImageHttpRequest): ImageHttpResponse {
            calls++
            seenRequests += request
            return handler(request)
        }
    }

    private fun okResponse(
        bytes: ByteArray,
        status: Int = 200,
        contentType: String? = "image/jpeg",
        rangeStart: Long? = null,
        contentLength: Long? = null,
        contentRange: String? = null,
    ): ImageHttpResponse {
        val body = if (rangeStart != null && rangeStart > 0) {
            bytes.copyOfRange(rangeStart.toInt(), bytes.size)
        } else {
            bytes
        }
        return ImageHttpResponse(
            statusCode = status,
            contentLength = contentLength ?: body.size.toLong(),
            contentType = contentType,
            body = ByteArrayInputStream(body),
            contentRange = contentRange,
        )
    }

    /** 读到指定字节后抛 IOException 的流，供传输中断重试测试用。 */
    private class FailingInputStream(
        private val bytes: ByteArray,
        private val failAfter: Int,
    ) : InputStream() {
        private var pos = 0
        override fun read(): Int {
            if (pos >= failAfter) throw java.io.IOException("connection reset")
            if (pos >= bytes.size) return -1
            return bytes[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= failAfter) throw java.io.IOException("connection reset")
            if (pos >= bytes.size) return -1
            val n = minOf(len, failAfter - pos, bytes.size - pos)
            bytes.copyInto(b, off, pos, pos + n)
            pos += n
            return n
        }
    }

    /** 每读一块睡一会儿的慢流，供取消测试用。 */
    private class SlowInputStream(
        private val bytes: ByteArray,
        private val delayPerReadMillis: Long = 5,
    ) : InputStream() {
        private var pos = 0
        override fun read(): Int {
            if (pos >= bytes.size) return -1
            Thread.sleep(delayPerReadMillis)
            return bytes[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) return -1
            Thread.sleep(delayPerReadMillis)
            val n = minOf(len, 1024, bytes.size - pos)
            bytes.copyInto(b, off, pos, pos + n)
            pos += n
            return n
        }
    }

    private fun tempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "tidedl-img-test-${System.nanoTime()}").apply { mkdirs() }

    fun runAll(): TestReport {
        val h = TestHarness("ImageDownloaderTest")

        // 1. 单张下载：字节正确、文件名正确、.part 已改名、无残留。
        run {
            val root = tempDir()
            val bytes = ByteArray(10_000) { (it % 256).toByte() }
            val client = FakeHttpClient { okResponse(bytes) }
            val downloader = ImageDownloader(client, sleeper = {})
            val result = downloader.download(
                taskId = "task-1",
                requests = listOf(req(img(0, "https://pbs.twimg.com/media/AAA?format=jpg&name=orig"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val file = File(File(root, "x/someuser/123"), "001.jpg")
            h.eq("单张下载完成数", 1, result.completed.size)
            h.eq("单张下载失败数", 0, result.failed.size)
            h.check("单张下载文件存在且字节正确", file.exists() && file.readBytes().contentEquals(bytes))
            h.check("单张下载无 .part 残留", !File(File(root, "x/someuser/123"), "001.jpg.part").exists())
            h.eq("单张下载落盘目录", File(root, "x/someuser/123").absolutePath, result.outputDir)
            root.deleteRecursively()
        }

        // 2. 断点续传：.part 已有前半段，服务器回 206 续传后半段，文件完整。
        run {
            val root = tempDir()
            val bytes = ByteArray(10_000) { (it % 251).toByte() }
            val dir = File(root, "x/someuser/123").apply { mkdirs() }
            File(dir, "001.jpg.part").writeBytes(bytes.copyOfRange(0, 4000))
            val client = FakeHttpClient { request ->
                h.eq("续传请求带 rangeStart=4000", 4000L, request.rangeStart)
                // 假实现按 rangeStart 切 body、回 206。
                okResponse(bytes, status = 206, rangeStart = request.rangeStart)
            }
            val downloader = ImageDownloader(client, sleeper = {})
            val result = downloader.download(
                taskId = "task-2",
                requests = listOf(req(img(0, "https://example.com/a.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val file = File(dir, "001.jpg")
            h.eq("续传完成数", 1, result.completed.size)
            h.check("续传后文件完整", file.exists() && file.readBytes().contentEquals(bytes))
            root.deleteRecursively()
        }

        // 3. 服务器不支持 Range（回 200）：删 .part 从头下，结果仍完整。
        run {
            val root = tempDir()
            val bytes = ByteArray(5000) { (it % 127).toByte() }
            val dir = File(root, "x/someuser/123").apply { mkdirs() }
            File(dir, "001.jpg.part").writeBytes(ByteArray(2000) { 0x11 })
            val client = FakeHttpClient { okResponse(bytes, status = 200) }
            val downloader = ImageDownloader(client, sleeper = {})
            val result = downloader.download(
                taskId = "task-3",
                requests = listOf(req(img(0, "https://example.com/b.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val file = File(dir, "001.jpg")
            h.eq("不支持 Range 仍完成", 1, result.completed.size)
            h.check("不支持 Range 后文件完整", file.exists() && file.readBytes().contentEquals(bytes))
            root.deleteRecursively()
        }

        // 4. 500 后重试成功：共 2 次调用，最终完成。
        run {
            val root = tempDir()
            val bytes = ByteArray(3000) { 7 }
            var n = 0
            val client = FakeHttpClient {
                n++
                if (n == 1) ImageHttpResponse(500, null, "text/plain", ByteArrayInputStream(ByteArray(0)))
                else okResponse(bytes)
            }
            val downloader = ImageDownloader(client, maxRetries = 3, sleeper = {})
            val result = downloader.download(
                taskId = "task-4",
                requests = listOf(req(img(0, "https://example.com/c.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            h.eq("500 重试后完成", 1, result.completed.size)
            h.eq("500 重试调用次数", 2, n)
            root.deleteRecursively()
        }

        // 5. 404 不重试：只调 1 次，记失败、文件不存在。
        run {
            val root = tempDir()
            val client = FakeHttpClient {
                ImageHttpResponse(404, null, "text/plain", ByteArrayInputStream(ByteArray(0)))
            }
            val downloader = ImageDownloader(client, maxRetries = 3, sleeper = {})
            val result = downloader.download(
                taskId = "task-5",
                requests = listOf(req(img(0, "https://example.com/missing.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            h.eq("404 失败数", 1, result.failed.size)
            h.eq("404 错误码", com.tidedl.core.engine.ErrorCode.NOT_FOUND, result.failed.single().code)
            h.eq("404 只调一次", 1, client.calls)
            h.check("404 不落盘", !File(File(root, "x/someuser/123"), "001.jpg").exists())
            root.deleteRecursively()
        }

        // 6. 去重：dedupKey 已在集合中 → 跳过、不发请求；目标文件已存在 → 不发请求、记完成。
        run {
            val root = tempDir()
            var calls = 0
            val client = FakeHttpClient {
                calls++
                okResponse(ByteArray(100) { 1 })
            }
            val downloader = ImageDownloader(client, sleeper = {})
            val request = req(img(0, "https://example.com/d.jpg"))
            val skipped = downloader.download(
                taskId = "task-6a",
                requests = listOf(request),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
                alreadyDownloadedDedupKeys = setOf(request.dedupKey),
            )
            h.eq("去重跳过数", 1, skipped.skippedDedup.size)
            h.eq("去重不发请求", 0, calls)
            val done = downloader.download(
                taskId = "task-6b",
                requests = listOf(request),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            h.eq("首次下载完成", 1, done.completed.size)
            h.eq("首次下载发 1 次请求", 1, calls)
            val again = downloader.download(
                taskId = "task-6c",
                requests = listOf(request),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            h.eq("文件已存在记完成", 1, again.completed.size)
            h.eq("文件已存在不发请求", 1, calls)
            root.deleteRecursively()
        }

        // 7. 取消：下载中取消，.part 保留、正式文件不存在、结果标 cancelled。
        run {
            val root = tempDir()
            val bytes = ByteArray(200_000) { (it % 253).toByte() }
            val client = FakeHttpClient {
                ImageHttpResponse(200, bytes.size.toLong(), "image/jpeg", SlowInputStream(bytes))
            }
            val downloader = ImageDownloader(client, progressThrottleMillis = 0, sleeper = {})
            var cancelled = false
            val result = downloader.download(
                taskId = "task-7",
                requests = listOf(req(img(0, "https://example.com/e.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
                isCancelled = { cancelled },
                listener = { progress ->
                    if (progress.downloadedBytes >= 10_000) cancelled = true
                },
            )
            h.check("取消后标 cancelled", result.cancelled)
            h.eq("取消后完成数为 0", 0, result.completed.size)
            h.check("取消后 .part 保留", File(File(root, "x/someuser/123"), "001.jpg.part").exists())
            h.check("取消后无正式文件", !File(File(root, "x/someuser/123"), "001.jpg").exists())
            root.deleteRecursively()
        }

        // 8. 进度：字节数递增、最终与总大小一致；总大小未知时 fraction 为 null。
        run {
            val root = tempDir()
            val bytes = ByteArray(9000) { 3 }
            val client = FakeHttpClient { okResponse(bytes) }
            val downloader = ImageDownloader(client, progressThrottleMillis = 0, sleeper = {})
            val seen = mutableListOf<Long>()
            var lastFraction: Float? = null
            val result = downloader.download(
                taskId = "task-8",
                requests = listOf(req(img(0, "https://example.com/f.jpg", size = 9000))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
                listener = { progress ->
                    seen += progress.downloadedBytes
                    lastFraction = progress.fraction
                },
            )
            h.check("进度递增且终点为 9000", seen.isNotEmpty() && seen.zipWithNext().all { (a, b) -> b >= a } && seen.last() == 9000L)
            h.eq("进度终点 fraction 为 1", 1f, lastFraction)
            h.eq("进度测试完成", 1, result.completed.size)
            root.deleteRecursively()
        }

        // 9. 非图片 Content-Type：记失败、不落盘。
        run {
            val root = tempDir()
            val client = FakeHttpClient { okResponse(ByteArray(100), contentType = "text/html") }
            val downloader = ImageDownloader(client, sleeper = {})
            val result = downloader.download(
                taskId = "task-9",
                requests = listOf(req(img(0, "https://example.com/g.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            h.eq("非图片失败数", 1, result.failed.size)
            h.check("非图片不落盘", !File(File(root, "x/someuser/123"), "001.jpg").exists())
            root.deleteRecursively()
        }

        // 10. 多张部分失败：2 张成功、1 张 404 → allSucceeded=false，成功的不受影响。
        run {
            val root = tempDir()
            val client = FakeHttpClient { request ->
                if (request.url.contains("bad")) {
                    ImageHttpResponse(404, null, "text/plain", ByteArrayInputStream(ByteArray(0)))
                } else {
                    okResponse(ByteArray(1000) { 9 })
                }
            }
            val downloader = ImageDownloader(client, sleeper = {})
            val requests = listOf(
                req(img(0, "https://example.com/ok1.jpg")),
                req(img(1, "https://example.com/bad.jpg")),
                req(img(2, "https://example.com/ok2.jpg")),
            )
            val result = downloader.download(
                taskId = "task-10",
                requests = requests,
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            h.eq("部分失败完成数", 2, result.completed.size)
            h.eq("部分失败失败数", 1, result.failed.size)
            h.check("部分失败 allSucceeded=false", !result.allSucceeded)
            root.deleteRecursively()
        }

        // 11. 命名落盘目录：非法字符清理、缺失作者用占位。
        run {
            val downloader = ImageDownloader(FakeHttpClient { okResponse(ByteArray(1)) })
            val dir = downloader.resolveOutputDir(
                File("/dl"), siteId = "x", author = "a/b:c", postId = "99",
            )
            h.eq("目录非法字符清理", File("/dl/x/a_b_c/99").path, dir.path)
            val dir2 = downloader.resolveOutputDir(File("/dl"), siteId = null, author = null, postId = null)
            h.eq("缺失作者用占位（NamingTemplate 设计）", File("/dl/未知作者").path, dir2.path)
            val dir3 = downloader.resolveOutputDir(File("/dl"), siteId = "x", author = "someuser", postId = null)
            h.eq("缺失帖子 ID 时目录止于作者", File("/dl/x/someuser").path, dir3.path)
        }

        // 12. 引擎接线：mediaItemIds 过滤、download() 误用抛错、cancel 语义。
        run {
            val root = tempDir()
            val bytes = ByteArray(2000) { 5 }
            val client = FakeHttpClient { okResponse(bytes) }
            val engine = NativeImageEngine(client)
            val task = DownloadTask.newQueued(
                sourceUrl = "https://x.com/u/status/123",
                normalizedUrl = "https://x.com/u/status/123",
                engine = EngineId.NATIVE_IMAGE,
                type = MediaKind.GALLERY,
                siteId = "x",
                author = "someuser",
                postId = "123",
            ).copy(mediaItemIds = listOf("img-1"))
            val requests = listOf(
                req(img(0, "https://example.com/h0.jpg")),
                req(img(1, "https://example.com/h1.jpg")),
                req(img(2, "https://example.com/h2.jpg")),
            )
            val result = engine.downloadImages(
                task = task,
                requests = requests,
                outputRootDir = root.absolutePath,
                options = DownloadOptions(),
            )
            h.eq("引擎按 mediaItemIds 过滤只下 1 张", 1, result.completed.size)
            h.check("引擎只下 img-1（002.jpg）", File(File(root, "x/someuser/123"), "002.jpg").exists())
            h.check("引擎不下 img-0", !File(File(root, "x/someuser/123"), "001.jpg").exists())
            h.check("引擎 cancel 无在途返回 false", !engine.cancel("task-不存在"))

            var threw = false
            try {
                engine.download(task, root.absolutePath, DownloadOptions())
            } catch (e: IllegalStateException) {
                threw = true
            }
            h.check("引擎 download() 直接调抛错", threw)
            root.deleteRecursively()
        }

        // 13. 引擎取消进行中的下载：另起线程跑 downloadImages，中途 cancel → cancelled。
        run {
            val root = tempDir()
            val bytes = ByteArray(500_000) { (it % 251).toByte() }
            val client = FakeHttpClient {
                ImageHttpResponse(200, bytes.size.toLong(), "image/jpeg", SlowInputStream(bytes, delayPerReadMillis = 2))
            }
            val engine = NativeImageEngine(client)
            val task = DownloadTask.newQueued(
                sourceUrl = "https://x.com/u/status/124",
                normalizedUrl = "https://x.com/u/status/124",
                engine = EngineId.NATIVE_IMAGE,
                type = MediaKind.GALLERY,
                siteId = "x",
                author = "someuser",
                postId = "124",
            )
            var result: ImageDownloadResult? = null
            val thread = Thread {
                result = engine.downloadImages(
                    task = task,
                    requests = listOf(req(img(0, "https://example.com/slow.jpg"), postId = "124")),
                    outputRootDir = root.absolutePath,
                    options = DownloadOptions(),
                )
            }
            thread.start()
            Thread.sleep(100)
            val cancelled = engine.cancel(task.id)
            thread.join(10_000)
            h.check("引擎 cancel 命中在途任务", cancelled)
            h.check("引擎取消后结果 cancelled", result?.cancelled == true)
            root.deleteRecursively()
        }

        // 14. 截断：Content-Length 大于实际 body → 不改名、保留 .part，
        //     重试 Range 续传补齐后完成且文件完整。
        run {
            val root = tempDir()
            val bytes = ByteArray(10_000) { (it % 251).toByte() }
            var n = 0
            val client = FakeHttpClient { request ->
                n++
                if (n == 1) {
                    // 声明 10000、只给 4000 就结束（截断）。
                    ImageHttpResponse(
                        statusCode = 200,
                        contentLength = bytes.size.toLong(),
                        contentType = "image/jpeg",
                        body = ByteArrayInputStream(bytes.copyOfRange(0, 4000)),
                    )
                } else {
                    okResponse(
                        bytes, status = 206, rangeStart = request.rangeStart,
                        contentRange = "bytes ${request.rangeStart}-${bytes.size - 1}/${bytes.size}",
                    )
                }
            }
            val downloader = ImageDownloader(client, maxRetries = 3, sleeper = {})
            val result = downloader.download(
                taskId = "task-14",
                requests = listOf(req(img(0, "https://example.com/trunc.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val file = File(File(root, "x/someuser/123"), "001.jpg")
            h.eq("截断续传后完成", 1, result.completed.size)
            h.eq("截断共请求 2 次", 2, n)
            h.eq("截断重试带 rangeStart=4000", 4000L, client.seenRequests[1].rangeStart)
            h.check("截断续传后文件完整", file.exists() && file.readBytes().contentEquals(bytes))
            root.deleteRecursively()
        }

        // 15. 截断且重试耗尽：记失败、无正式文件、.part 保留供下次续传。
        run {
            val root = tempDir()
            val client = FakeHttpClient { request ->
                val start = (request.rangeStart ?: 0L).toInt()
                ImageHttpResponse(
                    statusCode = if (start > 0) 206 else 200,
                    contentLength = 10_000L - start,
                    contentType = "image/jpeg",
                    body = ByteArrayInputStream(ByteArray(1000) { 1 }),
                    contentRange = if (start > 0) "bytes $start-9999/10000" else null,
                )
            }
            val downloader = ImageDownloader(client, maxRetries = 1, sleeper = {})
            val result = downloader.download(
                taskId = "task-15",
                requests = listOf(req(img(0, "https://example.com/trunc2.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val dir = File(root, "x/someuser/123")
            h.eq("截断耗尽记失败", 1, result.failed.size)
            h.eq("截断耗尽完成数为 0", 0, result.completed.size)
            h.check("截断耗尽无正式文件", !File(dir, "001.jpg").exists())
            h.check("截断耗尽 .part 保留", File(dir, "001.jpg.part").exists())
            root.deleteRecursively()
        }

        // 16. 416 且 .part 非空：视为已下完，直接改名完成、不再请求。
        run {
            val root = tempDir()
            val bytes = ByteArray(5000) { (it % 127).toByte() }
            val dir = File(root, "x/someuser/123").apply { mkdirs() }
            File(dir, "001.jpg.part").writeBytes(bytes)
            val client = FakeHttpClient {
                ImageHttpResponse(416, null, "image/jpeg", ByteArrayInputStream(ByteArray(0)))
            }
            val downloader = ImageDownloader(client, sleeper = {})
            var lastDownloaded = -1L
            val result = downloader.download(
                taskId = "task-16",
                requests = listOf(req(img(0, "https://example.com/done.jpg", size = 5000))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
                listener = { lastDownloaded = it.downloadedBytes },
            )
            val file = File(dir, "001.jpg")
            h.eq("416 视为完成", 1, result.completed.size)
            h.eq("416 完成字节为 .part 大小", 5000L, result.completed.single().bytes)
            h.check("416 后文件即原 .part 内容", file.exists() && file.readBytes().contentEquals(bytes))
            h.check("416 后无 .part 残留", !File(dir, "001.jpg.part").exists())
            h.eq("416 进度终点为文件大小", 5000L, lastDownloaded)
            root.deleteRecursively()
        }

        // 17. 200 空体：判失败重试，不落空文件、不留空 .part。
        run {
            val root = tempDir()
            val client = FakeHttpClient {
                ImageHttpResponse(200, 0L, "image/jpeg", ByteArrayInputStream(ByteArray(0)))
            }
            val downloader = ImageDownloader(client, maxRetries = 2, sleeper = {})
            val result = downloader.download(
                taskId = "task-17",
                requests = listOf(req(img(0, "https://example.com/empty.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val dir = File(root, "x/someuser/123")
            h.eq("空体记失败", 1, result.failed.size)
            h.eq("空体重试到上限共 3 次", 3, client.calls)
            h.check("空体不落正式文件", !File(dir, "001.jpg").exists())
            h.check("空体不留 .part", !File(dir, "001.jpg.part").exists())
            root.deleteRecursively()
        }

        // 18. 206 Content-Range 起点不符：删 .part 从头重下，不拼坏文件。
        run {
            val root = tempDir()
            val bytes = ByteArray(10_000) { (it % 241).toByte() }
            val dir = File(root, "x/someuser/123").apply { mkdirs() }
            File(dir, "001.jpg.part").writeBytes(ByteArray(4000) { 0x22 })
            var n = 0
            val client = FakeHttpClient {
                n++
                if (n == 1) {
                    // 请求的是 Range 4000-，服务器却回 0 起点的区间。
                    okResponse(bytes, status = 206, contentRange = "bytes 0-9999/10000")
                } else {
                    okResponse(bytes, status = 200)
                }
            }
            val downloader = ImageDownloader(client, maxRetries = 3, sleeper = {})
            val result = downloader.download(
                taskId = "task-18",
                requests = listOf(req(img(0, "https://example.com/range.jpg"))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
            )
            val file = File(dir, "001.jpg")
            h.eq("起点不符重下后完成", 1, result.completed.size)
            h.eq("起点不符重下不带 Range", null, client.seenRequests[1].rangeStart)
            h.check("起点不符重下后文件完整", file.exists() && file.readBytes().contentEquals(bytes))
            root.deleteRecursively()
        }

        // 19. 重试 completedBytes 不重复累计：
        //     a) 中断后服务器不支持 Range 回 200 从头下，进度终点仍为文件大小；
        //     b) 中断后 206 续传，进度终点同样为文件大小。
        run {
            val root = tempDir()
            val bytes = ByteArray(10_000) { (it % 239).toByte() }
            var n = 0
            val client = FakeHttpClient {
                n++
                if (n == 1) {
                    ImageHttpResponse(
                        200, bytes.size.toLong(), "image/jpeg",
                        FailingInputStream(bytes, failAfter = 4000),
                    )
                } else {
                    okResponse(bytes, status = 200)
                }
            }
            val downloader = ImageDownloader(client, maxRetries = 3, progressThrottleMillis = 0, sleeper = {})
            var lastDownloaded = -1L
            var maxDownloaded = -1L
            val result = downloader.download(
                taskId = "task-19a",
                requests = listOf(req(img(0, "https://example.com/retry200.jpg", size = 10_000))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
                listener = {
                    lastDownloaded = it.downloadedBytes
                    if (it.downloadedBytes > maxDownloaded) maxDownloaded = it.downloadedBytes
                },
            )
            h.eq("中断后 200 重下完成", 1, result.completed.size)
            h.eq("200 重下进度终点不重复累计", 10_000L, lastDownloaded)
            h.check("200 重下进度从未超过文件大小", maxDownloaded <= 10_000L)
            root.deleteRecursively()
        }
        run {
            val root = tempDir()
            val bytes = ByteArray(10_000) { (it % 233).toByte() }
            var n = 0
            val client = FakeHttpClient { request ->
                n++
                if (n == 1) {
                    ImageHttpResponse(
                        200, bytes.size.toLong(), "image/jpeg",
                        FailingInputStream(bytes, failAfter = 4000),
                    )
                } else {
                    okResponse(
                        bytes, status = 206, rangeStart = request.rangeStart,
                        contentRange = "bytes ${request.rangeStart}-${bytes.size - 1}/${bytes.size}",
                    )
                }
            }
            val downloader = ImageDownloader(client, maxRetries = 3, progressThrottleMillis = 0, sleeper = {})
            var lastDownloaded = -1L
            val result = downloader.download(
                taskId = "task-19b",
                requests = listOf(req(img(0, "https://example.com/retry206.jpg", size = 10_000))),
                outputRootDir = root,
                siteId = "x",
                author = "someuser",
                postId = "123",
                listener = { lastDownloaded = it.downloadedBytes },
            )
            val file = File(File(root, "x/someuser/123"), "001.jpg")
            h.eq("中断后 206 续传完成", 1, result.completed.size)
            h.eq("206 续传进度终点不重复累计", 10_000L, lastDownloaded)
            h.check("206 续传后文件完整", file.exists() && file.readBytes().contentEquals(bytes))
            root.deleteRecursively()
        }

        return h.report()
    }
}
