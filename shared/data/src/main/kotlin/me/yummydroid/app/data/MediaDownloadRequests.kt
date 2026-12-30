package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Space request starts across concurrent downloads, independently of the user's byte limit. */
internal class AllohaDownloadPacer(
    private val nowNanos: () -> Long = System::nanoTime,
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
) {
    private val gate = Mutex()
    private var lastStart: Long? = null

    suspend fun beforeRequest(request: Request) {
        if (request.tag(DownloadOrigin::class.java)?.provider != PlaybackProvider.Alloha) return
        gate.withLock {
            val previous = lastStart
            if (previous != null) {
                while (true) {
                    val remaining = INTERVAL_NANOS - (nowNanos() - previous)
                    if (remaining <= 0L) break
                    sleepMs(1L + (remaining - 1L) / 1_000_000L)
                }
            }
            currentCoroutineContext().ensureActive()
            lastStart = nowNanos()
        }
    }

    companion object {
        private const val INTERVAL_NANOS = 1_250_000_000L
        val shared = AllohaDownloadPacer()
    }
}

/** Stop on a provider restriction throughout both discovery and transfer. */
class DownloadSourceRequestPolicy(
    private val checkSource: () -> Unit = {},
    private val restrict: ((Int, Map<String, List<String>>) -> IOException)? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : HttpRequestPolicy() {
    @Volatile private var restriction: IOException? = null

    override fun beforeRequest() {
        restriction?.let { throw it }
        checkSource()
    }

    override fun onResponse(statusCode: Int) = onResponse(statusCode, emptyMap())

    override fun onResponse(statusCode: Int, headers: Map<String, List<String>>) {
        if (statusCode != 403 && statusCode != 429 && statusCode != 503) return
        val now = clockMs()
        val retryAt = httpRetryAfterEpochMs(headers, now)?.takeIf { it > now }
        if (statusCode == 503 && retryAt == null) return
        val failure = restrict?.invoke(statusCode, headers)
            ?: retryAt?.let { DownloadSourceCoolingDown(it, statusCode) }
            ?: downloadHttpFailure(statusCode)
        restriction = failure
        throw failure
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
    return descriptor.openForDownload(this, stream.selectedVideoHeight, stream.providerAudioId).use { session ->
        // Run after the ordinary origin/redirect checks, on every network hop. Never
        // forward the previous hop's session values or the resolver's stale snapshot.
        val origin = stream.url.toHttpUrl()
        val cookies = PlaybackCookies()
        val scoped = newBuilder().addNetworkInterceptor { chain ->
            val request = chain.request()
            val outgoing = request.newBuilder()
                .removeHeader("Accepts-Controls")
                .removeHeader("Authorizations")
            // The page snapshot is only the initial Cookie. A later Set-Cookie can replace
            // or expire individual names. Never carry the snapshot across a redirect.
            val sameOrigin = origin.sameMediaOrigin(request.url)
            outgoing.removeHeader("Cookie")
            if (sameOrigin) {
                cookies.header(request.url, request.header("Cookie"))?.takeIf { it.isNotEmpty() }?.let {
                    outgoing.header("Cookie", it)
                }
            }
            if (session.permitsMediaOrigin(request.url)) {
                session.requestHeaders(request.url.toString()).forEach { (name, value) ->
                    outgoing.header(name, value)
                }
            }
            chain.proceed(outgoing.build()).also { response ->
                if (sameOrigin) cookies.saveFromResponse(request.url, Cookie.parseAll(request.url, response.headers))
            }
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
        .tag(DownloadOrigin::class.java, DownloadOrigin(origin, provider))
        .removeHeader("Range").removeHeader("If-Range")
        .header("Accept-Encoding", "identity")
        .apply { if (byteRange != null) header("Range", "bytes=${byteRange.first}-${byteRange.last}") }
        .build()
}

fun ResolvedVideoStream.downloadQualityInfo() =
    DownloadQualityInfo(url, selectedVideoHeight, maxVideoHeight, availableQualities)

data class DownloadMediaPlaylist(
    val url: String,
    val text: String,
    val variant: HlsVariant?,
    val separateTracks: SegmentedMp4Plan? = null,
)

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
    val choices = variants(master.text, master.url)
    val info = stream.downloadQualityInfo()
    val selected = choices.selectDownloadVariant(quality, info) ?: return master
    val audioUrl = selected.audioPlaylistUrl ?: return fetch(selected.url, selected)
    val height = selected.height ?: throw IOException("Missing HLS picture height")
    if (audioUrl == selected.url || publicWebUri(selected.url) == null) {
        throw IOException("Invalid HLS picture or audio address")
    }
    val video = fetch(selected.url, selected)
    val (picture, videoPlan) = video.separateTrack(audio = false)
    val sound = fetch(audioUrl, null)
    val (audio, audioPlan) = sound.separateTrack(audio = true)
    if (sound.url == video.url || kotlin.math.abs(videoPlan.durationMs - audioPlan.durationMs) > 250L) {
        throw IOException("Incompatible HLS picture and audio playlists")
    }
    val plan = SegmentedMp4Plan(
        picture, audio, height, maxOf(videoPlan.durationMs, audioPlan.durationMs) * 1000,
        hlsRenewals = video.trackRenewals(stream, videoPlan, audioPlan),
    )
    return video.copy(separateTracks = plan)
}
