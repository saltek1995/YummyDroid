package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Stop on a provider restriction throughout both discovery and transfer. */
class DownloadSourceRequestPolicy(
    private val checkSource: () -> Unit = {},
    private val restrict: (Int) -> IOException = { downloadHttpFailure(it) },
) : HttpRequestPolicy() {
    @Volatile private var restriction: IOException? = null

    override fun beforeRequest() {
        restriction?.let { throw it }
        checkSource()
    }

    override fun onResponse(statusCode: Int) {
        if (statusCode == 403 || statusCode == 429) {
            val failure = restrict(statusCode)
            restriction = failure
            throw failure
        }
    }
}

/**
 * One provider session per transfer attempt. The resolver can hand off a socket whose
 * credentials change between segments, even when the stream URL stays the same.
 */
suspend fun <T> OkHttpClient.withDownloadSession(
    stream: ResolvedVideoStream,
    transfer: suspend OkHttpClient.() -> T,
): T {
    val descriptor = stream.sessionDescriptor ?: return transfer()
    currentCoroutineContext().ensureActive()
    return descriptor.open(this).use { session ->
        // Run after the ordinary origin/redirect checks, on every network hop. Never
        // forward the previous hop's session values or the resolver's stale snapshot.
        val scoped = newBuilder().addNetworkInterceptor { chain ->
            val request = chain.request()
            val outgoing = request.newBuilder()
                .removeHeader("Accepts-Controls")
                .removeHeader("Authorizations")
            if (session.permitsMediaOrigin(request.url)) {
                session.requestHeaders(request.url.toString()).forEach { (name, value) ->
                    outgoing.header(name, value)
                }
            }
            chain.proceed(outgoing.build())
        }.build()
        scoped.transfer()
    }
}

/** Carry the resolver's request context to every playlist, track and segment. */
fun ResolvedVideoStream.downloadRequest(url: String, byteRange: LongRange? = null): Request {
    val origin = this.url.toHttpUrl()
    val target = url.toHttpUrl()
    return Request.Builder().url(target)
        .headers(headers.toOkHttpHeaders())
        .tag(DownloadOrigin::class.java, DownloadOrigin(origin))
        .removeHeader("Range").removeHeader("If-Range")
        .header("Accept-Encoding", "identity")
        .apply { if (byteRange != null) header("Range", "bytes=${byteRange.first}-${byteRange.last}") }
        .build()
}

fun ResolvedVideoStream.downloadQualityInfo() =
    DownloadQualityInfo(url, selectedVideoHeight, maxVideoHeight, availableQualities)

data class DownloadMediaPlaylist(val url: String, val text: String, val variant: HlsVariant?)

private const val MAX_PLAYLIST_BYTES = 1024L * 1024

/** Relative variants and segments are always relative to the final URL after redirects. */
suspend fun OkHttpClient.downloadMediaPlaylist(
    stream: ResolvedVideoStream,
    quality: PreferredQuality,
    variants: (String, String) -> List<HlsVariant> = { text, base -> text.hlsVariants(base) },
    validateUrl: (String) -> Unit = {},
): DownloadMediaPlaylist {
    suspend fun fetch(url: String, variant: HlsVariant?): DownloadMediaPlaylist {
        validateUrl(url)
        return withCancellableResponse(stream.downloadRequest(url)) { response ->
            if (response.code != 200) throw downloadHttpFailure(response.code)
            val actualUrl = response.request.url.toString()
            validateUrl(actualUrl)
            val length = response.body.contentLength()
            val source = response.body.source()
            if (length > MAX_PLAYLIST_BYTES || source.request(MAX_PLAYLIST_BYTES + 1)) {
                throw IOException("HLS playlist is too large")
            }
            val bytes = source.readByteArray()
            if (bytes.isEmpty() || (length >= 0 && length != bytes.size.toLong())) throw IOException("Incomplete HLS playlist")
            DownloadMediaPlaylist(actualUrl, bytes.decodeToString(throwOnInvalidSequence = true), variant)
        }
    }
    val master = fetch(stream.url, null)
    val selected = variants(master.text, master.url).selectDownloadVariant(quality, stream.downloadQualityInfo())
    return selected?.let { fetch(it.url, it) } ?: master
}
