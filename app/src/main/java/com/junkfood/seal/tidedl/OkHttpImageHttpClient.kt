package com.junkfood.seal.tidedl

import com.tidedl.core.image.ImageHttpClient
import com.tidedl.core.image.ImageHttpRequest
import com.tidedl.core.image.ImageHttpResponse
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream

/**
 * [ImageHttpClient] 的 OkHttp 实现（M1，图片下载器）。
 *
 * 只做薄薄一层转接：URL/头/Range 原样透传，响应体以流式返回
 * （不整段读进内存）；关闭响应即关闭 body 流。重定向由 OkHttp
 * 默认跟随（最多 20 跳）。Cookie、User-Agent 等头由调用方
 * （TideDlImageExecutor）拼好传进来，本类不自己拼 Cookie。
 */
class OkHttpImageHttpClient(
    private val client: OkHttpClient = OkHttpClient(),
) : ImageHttpClient {

    override fun get(request: ImageHttpRequest): ImageHttpResponse {
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        request.rangeStart?.let { builder.header("Range", "bytes=$it-") }
        val response = client.newCall(builder.build()).execute()
        val body = response.body
        if (body == null) {
            response.close()
            return ImageHttpResponse(
                statusCode = response.code,
                contentLength = null,
                contentType = response.header("Content-Type"),
                body = ByteArrayInputStream(ByteArray(0)),
            )
        }
        return ImageHttpResponse(
            statusCode = response.code,
            contentLength = body.contentLength().takeIf { it >= 0 },
            contentType = response.header("Content-Type"),
            body = body.byteStream(),
            onClose = { response.close() },
        )
    }
}
