package me.yummydroid.app.data

import java.io.EOFException
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

/** CVH's numeric CDN response distinguishes expiry from rate limits and context changes. */
class CvhMediaAccessException(val responseCode: Int, val reasonCode: Int, retryAtEpochMs: Long?) :
    PlaybackHttpException(if (reasonCode == 8) 429 else responseCode, retryAtEpochMs) {
    override val message: String get() = "CVH: ${when (reasonCode) {
        1 -> "media link expired"
        8 -> "request rate limited"
        10 -> "User-Agent changed"
        11 -> "Referer rejected"
        18 -> "IP address changed"
        21 -> "media host changed"
        else -> "media access denied"
    }} (HTTP $responseCode, code $reasonCode)"
}

/** Interpret the selected CDN's responses without issuing another request. */
class CvhMediaResponseInterceptor(private val mediaHost: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.method != "GET" || !request.url.host.equals(mediaHost, ignoreCase = true)) return response
        if (!response.request.url.host.equals(mediaHost, ignoreCase = true) || chain.call().isCanceled()) return response
        if (!response.isSuccessful) {
            val reason = runCatching {
                response.peekBody(65).bytes().takeIf { it.size <= 64 }?.decodeToString()?.trim()
                    ?.takeIf { it in accessFailureTokens }?.toInt()
            }.getOrNull() ?: return response
            val deadline = httpRetryAfterEpochMs(response.headers.toMultimap(), System.currentTimeMillis())
            response.close()
            throw CvhMediaAccessException(response.code, reason, deadline)
        }

        val body = response.body
        if (body.contentLength() < 0L) return response
        return response.newBuilder().body(object : ResponseBody() {
            private val monitoredSource: BufferedSource by lazy {
                object : ForwardingSource(body.source()) {
                    private var received = 0L
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val count = super.read(sink, byteCount)
                        if (count == -1L && received < body.contentLength()) {
                            throw EOFException("Truncated CVH response body")
                        }
                        if (count > 0L) received += count
                        return count
                    }
                }.buffer()
            }

            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source(): BufferedSource = monitoredSource
        }).build()
    }

    private companion object {
        val accessFailureTokens = setOf("1", "8", "10", "11", "18", "21")
    }
}
