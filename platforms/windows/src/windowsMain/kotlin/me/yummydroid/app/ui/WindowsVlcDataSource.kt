package me.yummydroid.app.ui

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.CvhMediaResponseInterceptor
import me.yummydroid.app.data.MAX_DASH_MANIFEST_BYTES
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlaybackRuntimeSession
import me.yummydroid.app.data.isDashManifestBody
import me.yummydroid.app.data.yummyDashAudioRole
import me.yummydroid.app.data.isHlsManifestBody
import me.yummydroid.app.data.mimeTypeFromUrl
import me.yummydroid.app.data.parseDashDocument
import me.yummydroid.app.data.playbackMimeType
import me.yummydroid.app.data.videoPlaylistLines
import me.yummydroid.app.playbackHttpFailure
import me.yummydroid.app.playbackSourceFailure
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.mergePlaybackRequestHeaders
import me.yummydroid.app.player.publicPlaybackHeaders
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * LibVLC 3 opens manifest children itself and has no per-request header callback. Give each
 * resource an opaque loopback URL scoped to this input. Only the resolved manifest and
 * its validated links can create entries. No upstream URL is accepted from a caller.
 */
internal class WindowsVlcDataSource(
    input: VideoInput,
    private val session: PlaybackRuntimeSession? = null,
    client: OkHttpClient = desktopDownloadClient,
) : Closeable {
    private enum class Manifest(val extension: String, val type: String) {
        Hls(".m3u8", "application/vnd.apple.mpegurl"),
        Dash(".mpd", "application/dash+xml"),
    }

    private data class Resource(val url: HttpUrl, val manifest: Manifest?)

    private val origin = requireNotNull(desktopWebUri(input.location)).toString().toHttpUrl()
    private val inspectManifest = input.mimeType.playbackMimeType() == null && input.location.mimeTypeFromUrl() == null
    private val headers = input.headers
    private val audioRole = input.provider.yummyDashAudioRole(input.providerAudioId)
    private val transport = client.newBuilder()
        .followRedirects(false)
        .apply {
            if (input.provider == PlaybackProvider.Cvh) addInterceptor(CvhMediaResponseInterceptor(origin.host))
        }
        .addInterceptor(::applyRequestHeaders)
        .build()
    private val resources = ConcurrentHashMap<String, Resource>()
    private val paths = mutableMapOf<Resource, String>()
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val bytes = AtomicLong()
    private val received = AtomicLong()
    val segments = VlcSegmentProgress(input.targetHeight)
    val loading: Boolean get() = calls.isNotEmpty()
    val receivedBytes: Long get() = received.get()
    val completedMediaBytes: Long get() = bytes.get()
    @Volatile var failure: PlaybackFailure? = null
        private set
    @Volatile private var closed = false
    private val executor = Executors.newFixedThreadPool(4) { task ->
        Thread(task, "YummyDroid-VLC-HTTP").apply { isDaemon = true }
    }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val address = "127.0.0.1:${server.address.port}"
    private val dash = VlcDashRoutes("http://$address") { register(it, null) }
    val location = register(origin, manifest(input.mimeType))

    init {
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                try {
                    serve(exchange)
                } catch (_: Exception) {
                    // Never relay an upstream error body, redirect URL or exception text.
                    if (exchange.responseCode < 0) runCatching { exchange.sendResponseHeaders(502, -1) }
                }
            }
        }
        server.start()
    }

    private fun applyRequestHeaders(chain: Interceptor.Chain): Response {
        val initial = chain.request()
        val target = initial.url
        require(desktopWebUri(target.toString()) != null)
        val sameOrigin = target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port
        val sessionHeaders = session?.takeIf { sameOrigin || it.permitsMediaOrigin(target) }?.requestHeaders(target.toString())
        val scoped = mergePlaybackRequestHeaders(
            if (sameOrigin) headers else headers.publicPlaybackHeaders(), sessionHeaders = sessionHeaders,
        )
        val request = initial.newBuilder()
        for ((name, value) in scoped) {
            if (name.lowercase() !in managedHeaders) request.header(name, value)
        }
        return chain.proceed(request.build())
    }

    @Synchronized
    private fun register(url: HttpUrl, hint: Manifest?): String {
        require(desktopWebUri(url.toString()) != null)
        val resource = Resource(url, hint ?: manifest(url.toString().mimeTypeFromUrl()))
        return paths.getOrPut(resource) {
            check(paths.size < 50_000)
            val path = "/${UUID.randomUUID()}" + resource.manifest?.extension.orEmpty()
            resources[path] = resource
            "http://$address$path"
        }
    }

    private fun serve(exchange: HttpExchange) {
        val path = exchange.requestURI.toASCIIString()
        val resource = resources[path] ?: dash.resolve(path)?.let { Resource(it, null) }
        if (closed || exchange.requestHeaders.getFirst("Host") != address || resource == null) {
            return exchange.sendResponseHeaders(404, -1)
        }
        val head = exchange.requestMethod == "HEAD"
        if (!head && exchange.requestMethod != "GET") return exchange.sendResponseHeaders(405, -1)
        val range = exchange.requestHeaders.getFirst("Range")?.takeIf { resource.manifest == null }
        if (range != null && !byteRange.matches(range)) return exchange.sendResponseHeaders(416, -1)
        exchange.responseHeaders.set("Cache-Control", "no-store")
        fetch(exchange, resource, head, range)
    }

    private fun fetch(exchange: HttpExchange, resource: Resource, head: Boolean, range: String?) {
        val previousFailure = failure
        val generation = segments.generation
        var target = resource.url
        repeat(6) {
            val request = Request.Builder().url(target)
            if (head && resource.manifest == null) request.head()
            request.header("Accept-Encoding", "identity")
            if (range != null) request.header("Range", range)
            val call = transport.newCall(request.build())
            calls.add(call)
            try {
                if (closed) return
                upstream { call.execute() }.use { response ->
                    if (!response.isRedirect) {
                        if (!head && response.isSuccessful) clearRecoveredFailure(previousFailure)
                        return deliver(exchange, response, resource, head, generation)
                    }
                    target = requireNotNull(response.request.url.resolve(requireNotNull(response.header("Location"))))
                    require(desktopWebUri(target.toString()) != null)
                }
            } finally {
                calls.remove(call)
            }
        }
        exchange.sendResponseHeaders(502, -1)
    }

    // Only classify upstream failures. LibVLC routinely closes its own socket on a seek.
    private inline fun <T> upstream(read: () -> T): T = try {
        read()
    } catch (error: IOException) {
        if (!closed) recordFailure(error.playbackSourceFailure() ?: PlaybackFailure(PlaybackFailureKind.SourceUnavailable))
        throw error
    }

    @Synchronized
    private fun recordFailure(error: PlaybackFailure) {
        val previous = failure
        failure = if (previous != null && !previous.isTransientSourceFailure) previous.withSourceFailure(error) else error
    }

    @Synchronized
    private fun clearRecoveredFailure(previous: PlaybackFailure?) {
        // Never clear a newer parallel failure or forget a server restriction.
        if (previous?.isTransientSourceFailure == true && failure === previous) failure = null
    }

    private fun deliver(exchange: HttpExchange, response: Response, resource: Resource, head: Boolean, generation: Long) {
        if (!response.isSuccessful) {
            recordFailure(playbackHttpFailure(response.code, response.headers.toMultimap()))
            return exchange.sendResponseHeaders(response.code, -1)
        }
        val kind = manifestKind(response, resource)
        if (kind != null && response.request.method != "HEAD") {
            sendManifest(exchange, response, resource, head, kind)
        } else {
            sendMedia(exchange, response, resource, head, generation)
        }
    }

    private fun manifestKind(response: Response, resource: Resource): Manifest? {
        val kind = resource.manifest ?: manifest(response.header("Content-Type"))
            ?: manifest(response.request.url.toString().mimeTypeFromUrl())
        if (kind != null || !inspectManifest || resource.url != origin) return kind
        val request = response.request
        if (request.method != "GET" || request.header("Range")?.startsWith("bytes=0-") == false) return null
        // Some captured master URLs have neither a file extension nor a useful MIME type.
        val prefix = upstream { response.peekBody(512).string() }
        return when {
            prefix.isHlsManifestBody() -> Manifest.Hls
            prefix.isDashManifestBody() -> Manifest.Dash
            else -> null
        }
    }

    private fun sendManifest(exchange: HttpExchange, response: Response, resource: Resource, head: Boolean, kind: Manifest) {
        val limit = if (kind == Manifest.Dash) MAX_DASH_MANIFEST_BYTES.toInt() else MAX_PLAYLIST_BYTES
        val data = upstream { response.body.byteStream().readNBytes(limit + 1) }
        require(data.size <= limit)
        val text = data.decodeToString()
        val base = response.request.url
        val output = when (kind) {
            Manifest.Hls -> rewrite(text, base).encodeToByteArray().also {
                if (!head) segments.hls(text, resource.url, base)
            }
            Manifest.Dash -> {
                val document = parseDashDocument(text, audioRole)
                if (!head) segments.dash(document, base)
                dash.rewriteVlcDash(document, base)
            }
        }
        exchange.responseHeaders.set("Content-Type", kind.type)
        exchange.responseHeaders.set("Content-Length", output.size.toString())
        exchange.sendResponseHeaders(200, if (head) -1 else output.size.toLong())
        if (!head) exchange.responseBody.write(output)
    }

    private fun sendMedia(exchange: HttpExchange, response: Response, resource: Resource, head: Boolean, generation: Long) {
        for (name in listOf("Content-Type", "Content-Range", "Accept-Ranges", "Content-Length")) {
            response.header(name)?.let { exchange.responseHeaders.set(name, it) }
        }
        val body = response.body
        val length = body.contentLength()
        if (head || length == 0L) return exchange.sendResponseHeaders(response.code, -1)
        exchange.sendResponseHeaders(response.code, length.coerceAtLeast(0))
        val stream = body.byteStream()
        val buffer = ByteArray(32 * 1024)
        var completed = 0L
        exchange.responseBody.use { output ->
            while (true) {
                val count = upstream { stream.read(buffer) }
                if (count < 0) break
                received.addAndGet(count.toLong())
                output.write(buffer, 0, count)
                completed += count
            }
        }
        bytes.addAndGet(completed)
        if (length < 0 || completed == length) {
            val delivery = VlcSegmentDelivery(response.code, response.header("Content-Range"), completed)
            segments.delivered(resource.url, generation, delivery)
        }
    }

    private fun rewrite(text: String, base: HttpUrl): String {
        require(text.lineSequence().first().trim() == "#EXTM3U")
        var variant: Manifest? = null
        return text.videoPlaylistLines().joinToString("\n") { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> ""
                !line.startsWith('#') -> register(requireNotNull(base.resolve(line)), variant).also { variant = null }
                line.startsWith("#EXT-X-STREAM-INF:") -> { variant = Manifest.Hls; line }
                line.startsWith("#EXT-X-") -> {
                    val playlist = Manifest.Hls.takeIf { line.substringBefore(':') in playlistTags }
                    uriAttribute.replace(line) { match ->
                        val link = match.groupValues[2].ifEmpty { match.groupValues[3] }
                        val local = register(requireNotNull(base.resolve(link)), playlist)
                        "${match.groupValues[1]}\"$local\""
                    }
                }
                line.startsWith("#EXTINF:") || line == "#EXTM3U" -> line
                else -> "" // Drop comments and non-HLS player directives.
            }
        }
    }

    override fun close() {
        closed = true
        calls.forEach { it.cancel() }
        server.stop(0)
        executor.shutdownNow()
    }

    private companion object {
        fun manifest(mime: String?): Manifest? = when (mime.playbackMimeType()) {
            "application/x-mpegURL" -> Manifest.Hls
            "application/dash+xml" -> Manifest.Dash
            else -> null
        }
        val managedHeaders = setOf("host", "range", "accept-encoding", "content-length", "transfer-encoding",
            "connection", "proxy-authorization", "upgrade", "te", "trailer")
        const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024
        val byteRange = Regex("""bytes=(?:\d+-\d*|-\d+)""")
        val uriAttribute = Regex("""(?i)(\bURI\s*=\s*)(?:"([^"]+)"|([^,\s]+))""")
        val playlistTags = setOf("#EXT-X-MEDIA", "#EXT-X-I-FRAME-STREAM-INF", "#EXT-X-RENDITION-REPORT")
    }
}
