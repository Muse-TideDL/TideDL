package com.tidedl.app.tidedl

import com.tidedl.core.image.ImageHttpClient
import com.tidedl.core.image.ImageHttpRequest
import com.tidedl.core.image.ImageHttpResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream

/**
 * [ImageHttpClient] 的 OkHttp 实现（M1，图片下载器）。
 *
 * 只做薄薄一层转接：URL/头/Range 原样透传，响应体以流式返回
 * （不整段读进内存）；关闭响应即关闭 body 流。Cookie、User-Agent
 * 等头由调用方（TideDlImageExecutor 按每请求 host 过滤后）拼好
 * 传进来，本类不自己拼 Cookie。
 *
 * alpha.14 重定向口径：不再用 OkHttp 默认自动跟随——默认跟随会把
 * 初始请求上的 Cookie 头原样带到重定向后的任意 host（登录态泄露
 * 给 CDN/第三方）。改为手动跟随（最多 [MAX_REDIRECTS] 跳）：
 * 跨 host 或 https→http 降级时剥离 Cookie、Authorization 与
 * Referer（alpha.15：pximg 的 Pixiv Referer 同样不跟去别的 host），
 * 同 host 跳转保留。Range 头全程保留（断点续传语义不变）。
 */
class OkHttpImageHttpClient(
    client: OkHttpClient = OkHttpClient(),
) : ImageHttpClient {

    /** 关掉自动跟随，改手动处理以便跨 host 剥离敏感头。 */
    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override fun get(request: ImageHttpRequest): ImageHttpResponse {
        var url = request.url
        var headers = request.headers
        var redirects = 0
        while (true) {
            val builder = Request.Builder().url(url)
            headers.forEach { (name, value) -> builder.header(name, value) }
            request.rangeStart?.let { builder.header("Range", "bytes=$it-") }
            val response = client.newCall(builder.build()).execute()
            val location = response.header("Location")
            if (response.code in REDIRECT_CODES && location != null) {
                if (redirects >= MAX_REDIRECTS) {
                    response.close()
                    throw java.io.IOException("图片请求重定向超过 $MAX_REDIRECTS 跳：${request.url}")
                }
                val current = url.toHttpUrlOrNull()
                val next = current?.resolve(location)
                response.close()
                if (next == null) {
                    throw java.io.IOException("图片请求重定向地址非法：$location")
                }
                val crossHost = current == null ||
                    !next.host.equals(current.host, ignoreCase = true)
                val downgrade = current?.isHttps == true && !next.isHttps
                if (crossHost || downgrade) {
                    // 登录态不跟去别的 host（也不降级到明文 http）。
                    headers = headers.filterKeys { name ->
                        !name.equals("Cookie", ignoreCase = true) &&
                            !name.equals("Authorization", ignoreCase = true) &&
                            !name.equals("Referer", ignoreCase = true)
                    }
                }
                url = next.toString()
                redirects++
                continue
            }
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
                contentRange = response.header("Content-Range"),
                body = body.byteStream(),
                onClose = { response.close() },
            )
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 20
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
