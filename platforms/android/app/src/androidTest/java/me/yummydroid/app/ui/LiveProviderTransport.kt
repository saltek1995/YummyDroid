package me.yummydroid.app.ui

import android.os.Bundle
import android.os.SystemClock
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal const val LIVE_PROVIDER_LOG = "LiveProviderBuffering"

/** Scope request limits and redacted observations to a single opt-in playback. */
internal class LiveProviderTransport(
    private val arguments: Bundle,
    private val rawJournal: LiveAllohaHttpJournal?,
    private val observedBrowserLanguage: String?,
) {
    val terminal = AtomicBoolean(false)
    val terminalReason = AtomicReference<String?>()
    val requestCount = AtomicInteger()
    val mediaHost = AtomicReference<String?>()
    val requests = Collections.synchronizedList(mutableListOf<RequestObservation>())
    private val observationStarted = SystemClock.elapsedRealtime()
    private val observedTokens = mutableMapOf<String, Int>()
    private val observedResources = mutableMapOf<String, Int>()
    private val observedIdentityHosts = Collections.synchronizedSet(mutableSetOf<String>())

    // OkHttp does not run network interceptors for WebSocket upgrades.
    // Observe the handshake separately, without logging SID, cookies or tokens.
    val socketInterceptor = Interceptor { chain ->
        val request = withLanguage(chain.request())
        if (!request.header("Upgrade").equals("websocket", ignoreCase = true)) {
            chain.proceed(request)
        } else {
            observeHandshake(chain, request)
        }
    }

    private fun withLanguage(original: Request): Request =
        if (observedBrowserLanguage == null) original else original.newBuilder()
            .header("Accept-Language", observedBrowserLanguage).build()

    private fun observeHandshake(chain: Interceptor.Chain, request: Request): Response {
        return try {
            rawJournal?.request(request)
            val response = chain.proceed(request)
            rawJournal?.response(response)
            android.util.Log.i(LIVE_PROVIDER_LOG, "socketHandshake host=${request.url.host} " +
                "status=${response.code} headers=${request.headers.names()} " +
                "origin=${request.header("Origin")} server=${response.header("Server")}")
            if (response.code != 101) {
                terminalReason.set("socket-HTTP${response.code}")
                terminal.set(true)
            }
            response
        } catch (error: IOException) {
            android.util.Log.i(LIVE_PROVIDER_LOG, "socketHandshake failure=${error.javaClass.simpleName}")
            terminalReason.set("socket-${error.javaClass.simpleName}")
            terminal.set(true)
            throw error
        }
    }

    val networkInterceptor = Interceptor { chain ->
        if (terminal.get()) throw IOException("Live test transport already stopped")
        val count = requestCount.incrementAndGet()
        if (count > MAX_REQUESTS) {
            terminal.compareAndSet(false, true)
            terminalReason.set("request-cap")
            throw IOException("Live test request cap reached")
        }
        val started = SystemClock.elapsedRealtime()
        val request = applyRange(withLanguage(chain.request()))
        // Compare repeated loads without writing signed URLs or path credentials.
        val resourceId = synchronized(observedResources) {
            observedResources.getOrPut(request.url.toString()) { observedResources.size + 1 }
        }
        logIdentity(request)
        try {
            rawJournal?.request(request)
            val response = chain.proceed(request)
            rawJournal?.response(response)
            recordResponse(request, response, started, resourceId)
            if (response.code == 403 || response.code == 429) recordRejection(request, response)
            response
        } catch (error: IOException) {
            rawJournal?.failure(request, error)
            requests += RequestObservation(request.url.host, request.method,
                request.header("Range")?.take(RANGE_LOG_LIMIT), null,
                SystemClock.elapsedRealtime() - started, resourceId = resourceId,
                failure = error.javaClass.simpleName, startedMs = started - observationStarted)
            throw error
        }
    }

    private fun applyRange(originalRequest: Request): Request {
        return if (arguments.getString("forceInitialRange") == "true" &&
            originalRequest.url.host == mediaHost.get() && originalRequest.header("Range") == null) {
            originalRequest.newBuilder().header("Range", "bytes=0-").build()
        } else originalRequest
    }

    private fun logIdentity(request: Request) {
        if (observedIdentityHosts.add(request.url.host)) {
            val identity = listOf("User-Agent", "Accept-Language", "sec-ch-ua", "sec-ch-ua-mobile",
                "sec-ch-ua-platform", "Sec-Fetch-Dest", "Sec-Fetch-Mode", "Sec-Fetch-Site", "Origin")
                .mapNotNull { name -> request.header(name)?.let { name to it } }.toMap()
            android.util.Log.i(LIVE_PROVIDER_LOG, "clientIdentity host=${request.url.host} headers=$identity")
        }
    }

    private fun recordResponse(request: Request, response: Response, started: Long, resourceId: Int) {
        val status = response.code
        requests += RequestObservation(
            host = request.url.host,
            method = request.method,
            range = request.header("Range")?.take(RANGE_LOG_LIMIT),
            status = status,
            elapsedMs = SystemClock.elapsedRealtime() - started,
            contentRange = response.header("Content-Range"),
            contentLength = response.header("Content-Length"),
            contentType = response.header("Content-Type"),
            controlsVersion = request.header("Accepts-Controls")?.let { token ->
                synchronized(observedTokens) { observedTokens.getOrPut(token) { observedTokens.size + 1 } }
            },
            extension = request.url.pathSegments.lastOrNull()?.substringAfterLast('.', "")
                ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,5}")) },
            retryAfter = response.header("Retry-After"),
            startedMs = started - observationStarted,
            resourceId = resourceId,
            protocol = response.protocol.toString(),
        )
    }

    private fun recordRejection(request: Request, response: Response) {
        val status = response.code
        val body = runCatching { response.peekBody(1_024).string().lowercase() }.getOrDefault("")
        val keywords = listOf("token", "expired", "forbidden", "denied", "rate", "limit", "signature", "session")
            .filter(body::contains)
        val denialCode = response.header("X-VD")?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,48}")) }
        android.util.Log.i(LIVE_PROVIDER_LOG, "rejection status=$status bodyKeywords=$keywords " +
            "denialCode=$denialCode requestHeaders=${request.headers.names()} responseHeaders=${response.headers.names()}")
        terminal.compareAndSet(false, true)
        terminalReason.set("HTTP$status")
    }

    fun logRequestBatches() {
        // Android log entries have a size limit; HLS/DASH request lists exceed it.
        val observations = synchronized(requests) { requests.toList() }
        observations.chunked(8).forEachIndexed { index, batch ->
            android.util.Log.i(LIVE_PROVIDER_LOG, "requestBatch[$index]=$batch")
        }
    }

    internal data class RequestObservation(
        val host: String,
        val method: String,
        val range: String?,
        val status: Int?,
        val elapsedMs: Long,
        val contentRange: String? = null,
        val contentLength: String? = null,
        val contentType: String? = null,
        val controlsVersion: Int? = null,
        val extension: String? = null,
        val retryAfter: String? = null,
        val startedMs: Long? = null,
        val resourceId: Int? = null,
        val protocol: String? = null,
        val failure: String? = null,
    )

    companion object {
        const val MAX_REQUESTS = 1_200
        private const val RANGE_LOG_LIMIT = 96
    }
}
