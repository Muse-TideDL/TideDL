package com.tidedl.core.image

import java.io.Closeable
import java.io.InputStream

/**
 * 图片下载的 HTTP 传输抽象（M1，图片下载器）。
 *
 * tidedl-core 保持纯 Kotlin 标准库、零第三方依赖，所以 OkHttp 不进本模块：
 * 壳工程（Seal app 模块，已有 OkHttp 5.x 依赖）提供实现
 * （见 seal-copy 的 `OkHttpImageHttpClient`），经 [NativeImageEngine]
 * 注入；测试用内存假实现。
 *
 * 约定：[get] 是同步阻塞调用，由调用方的后台线程驱动；返回的
 * [ImageHttpResponse] 必须由调用方关闭（[ImageDownloader] 负责）。
 */
interface ImageHttpClient {
    fun get(request: ImageHttpRequest): ImageHttpResponse
}

/** 一次图片 GET 请求。 */
data class ImageHttpRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** 断点续传偏移（字节）；null = 从头下载。 */
    val rangeStart: Long? = null,
)

/** 一次图片 GET 响应。body 未消费完时关闭即取消该请求。 */
class ImageHttpResponse(
    val statusCode: Int,
    /** 响应体总长（本次响应范围的长度，206 时是剩余长度）；未知为 null。 */
    val contentLength: Long?,
    val contentType: String?,
    val body: InputStream,
    /**
     * 原始 `Content-Range` 头（如 `bytes 4000-9999/10000`）；无此头为 null。
     * 206 续传时下载器据此校验服务器实际返回的起点与请求的 Range 起点
     * 一致，不一致说明 .part 与响应体对不上、拼起来必坏，必须重下。
     * 壳工程实现应透传该头；不透传（null）时下载器跳过起点校验
     * （兼容旧实现），但截断/空体校验仍按 [contentLength] 执行。
     */
    val contentRange: String? = null,
    private val onClose: () -> Unit = {},
) : Closeable {
    override fun close() {
        runCatching { body.close() }
        runCatching { onClose() }
    }
}
