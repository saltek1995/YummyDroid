package me.yummydroid.app.ui

import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.TimeUnit
import me.yummydroid.app.data.CvhMediaResponseInterceptor
import me.yummydroid.app.data.PlaybackProvider
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer

internal val RecordedRequest.mediaOffset: Long
    get() = getHeader("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L

internal val RecordedRequest.mediaFileName: String
    get() = path!!.substringBefore('?').substringAfterLast('/')

internal fun mediaFixture(path: String): ByteArray =
    BufferingPlayback::class.java.getResourceAsStream("/media/$path")!!.use { it.readBytes() }

internal fun ByteArray.mediaResponse(offset: Long, mimeType: String = "audio/mp4"): MockResponse {
    val start = offset.toInt()
    val response = MockResponse().setResponseCode(if (offset > 0) 206 else 200)
        .setHeader("Content-Type", mimeType)
        .setHeader("Accept-Ranges", "bytes")
        .setBody(Buffer().write(this, start, size - start))
    if (offset > 0) response.setHeader("Content-Range", "bytes $offset-$lastIndex/$size")
    return response
}

internal fun ByteArray.truncatedResponse(length: Int, mimeType: String): MockResponse =
    MockResponse().setResponseCode(200)
        .setHeader("Content-Type", mimeType)
        .setHeader("Accept-Ranges", "bytes")
        .setBody(Buffer().write(this, 0, length))
        .setHeader("Content-Length", size)
        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)

internal fun hlsFixtureResponse(directory: String, path: String, offset: Long): MockResponse {
    val mimeType = if (path.endsWith("m3u8")) "application/vnd.apple.mpegurl" else "audio/mp4"
    return mediaFixture("$directory/$path").mediaResponse(offset, mimeType)
}

internal fun withMediaServer(dispatcher: Dispatcher, block: (MockWebServer) -> Unit) {
    MockWebServer().use { server ->
        server.dispatcher = dispatcher
        server.start()
        block(server)
    }
}

internal fun fixtureClientBuilder() = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS)

internal fun OkHttpClient.progressiveFixtureSource(withCvh: Boolean): ProgressiveMediaSource.Factory {
    val factory = ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(this))
    if (withCvh) factory.setLoadErrorHandlingPolicy(PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Cvh))
    return factory
}

internal fun MockWebServer.progressiveFixtureUri(path: String): String =
    url(path).newBuilder().host("primary.test").build().toString()

internal data class ProgressiveRequest(val host: String, val offset: Long, val atMs: Long)

/** Record each range and its timestamp together, on the clock used by the scenario. */
internal abstract class ProgressiveFixtureDispatcher : Dispatcher() {
    private val requests = Collections.synchronizedList(mutableListOf<ProgressiveRequest>())

    fun captured() = synchronized(requests) { requests.toList() }

    final override fun dispatch(request: RecordedRequest): MockResponse {
        val host = request.getHeader("Host")!!.substringBefore(':')
        val offset = request.mediaOffset
        requests += ProgressiveRequest(host, offset, requestTimeMs())
        return respond(offset)
    }

    protected abstract fun requestTimeMs(): Long
    protected abstract fun respond(offset: Long): MockResponse
}

internal fun OkHttpClient.Builder.loopbackClient(withCvh: Boolean): OkHttpClient =
    dns(object : Dns {
        override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
    }).apply {
        if (withCvh) addInterceptor(CvhMediaResponseInterceptor("primary.test"))
    }.build()

internal fun OkHttpClient.useFixtureClient(block: (OkHttpClient) -> Unit) {
    try {
        block(this)
    } finally {
        connectionPool.evictAll()
        dispatcher.executorService.shutdownNow()
    }
}
