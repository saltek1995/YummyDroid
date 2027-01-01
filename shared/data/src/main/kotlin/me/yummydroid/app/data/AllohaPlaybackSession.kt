package me.yummydroid.app.data

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** Captured provider values only; constructing a descriptor opens no resources. */
data class AllohaSessionDescriptor(
    val observedWebSocketUrl: String,
    val webSocketHeaders: Map<String, String>,
    val playbackStartTemplate: String,
    val initialToken: String?,
    val guardToken: String?,
    val expiresAtEpochMs: Long?,
    val mediaHosts: Set<String>,
    val observedStartupEvents: Set<String> = emptySet(),
    val telemetry: AllohaHttpTelemetryDescriptor? = null,
    val providerAudioLabel: String? = null,
) : PlaybackSessionDescriptor {
    override fun open(client: OkHttpClient): PlaybackRuntimeSession =
        AllohaPlaybackSession(this, client)

    override fun openForDownload(client: OkHttpClient, videoHeight: Int?, audioId: String?): PlaybackRuntimeSession =
        AllohaPlaybackSession(
            this, client, downloadSelection = PlaybackRuntimeState(
                providerResolution = videoHeight?.takeIf { it > 0 }?.toString(),
                providerAudioId = audioId?.takeIf { it.isNotBlank() },
            ),
        )
}

internal class AllohaPlaybackSession(
    private val descriptor: AllohaSessionDescriptor,
    private val client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    heartbeatIntervalMs: Long = 30_000,
    private val initialTokenWaitMs: Long = 5_000,
    private val reconnectBaseMs: Long = 1_000,
    downloadSelection: PlaybackRuntimeState? = null,
) : PlaybackRuntimeSession {
    private val lock = ReentrantLock()
    private val tokenChanged = lock.newCondition()
    private val httpTelemetry = descriptor.telemetry?.let { captured ->
        // Optional reporting must never prevent media playback if capture was incomplete.
        runCatching { AllohaHttpTelemetry(captured, client, now) }.getOrNull()
    }
    private val template = Json.parseToJsonElement(descriptor.playbackStartTemplate).jsonObject
    private val capturedAudioId = (template["track_id"] as? JsonPrimitive)?.contentOrNull
        ?.takeIf { it.isNotBlank() }
    private val capturedResolution = (template["resolution"] as? JsonPrimitive)?.contentOrNull
    private val capturedAudioLabel = descriptor.providerAudioLabel ?: run {
        val captured = descriptor.telemetry
        val observations = captured?.observedEvents?.takeIf { it.isNotEmpty() }
            ?: (captured?.initialEnvelope?.get("events") as? JsonArray)
                ?.filterIsInstance<JsonObject>().orEmpty()
        observations.asReversed().firstNotNullOfOrNull { event ->
            (event["audioTrack"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        }
    }
    private val hosts = descriptor.mediaHosts.map { it.lowercase() }.toSet()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "alloha-playback").apply { isDaemon = true }
    }
    // Set the chosen rendition before the asynchronous socket handshake can start.
    private val isDownload = downloadSelection != null
    private var state = downloadSelection ?: PlaybackRuntimeState()
    // A handoff continues an already started session. Sending init again triggers a
    // second configuration update and invalidates media loads on the new connection.
    // Wait for this socket's own configuration before starting the first HLS request.
    private val handedOff = "playback_start" in descriptor.observedStartupEvents
    private var token = descriptor.initialToken?.takeIf { !handedOff && it.isNotBlank() }
    private var socket: WebSocket? = null
    private var connected = false
    private var initialized = handedOff || "init" in descriptor.observedStartupEvents
    private var pendingPlaybackIntent: Boolean? = null
    private var generation = 0L
    private var closed = false
    private var finished = false
    private var failure: IOException? = null
    private var attempts = 0
    private var reconnect: ScheduledFuture<*>? = null
    private var reconnectExhausted = false
    private var connectionCount = 0
    private var successfulConnections = 0
    private var tokenUpdates = 0
    private var tokenChanges = 0
    private var lastTokenUpdateAt: Long? = null
    private var receivedMessages = 0
    private var sentMessages = 0
    private val sentEvents = mutableMapOf<String, Int>()
    private var lastHandshakeStatus: Int? = null
    private var lastFailureClass: String? = null
    private var lastCloseCode: Int? = null

    override fun diagnostics(): String = lock.withLock {
        "Alloha connected=$connected connections=$successfulConnections/$connectionCount " +
            "received=$receivedMessages tokenUpdates=$tokenUpdates sent=$sentMessages retries=$attempts " +
            "exhausted=$reconnectExhausted http=$lastHandshakeStatus " +
            "failure=$lastFailureClass close=$lastCloseCode tokenChanges=$tokenChanges " +
            "tokenAgeMs=${lastTokenUpdateAt?.let { (now() - it).coerceAtLeast(0) }} " +
            "positionMs=${state.positionMs} playWhenReady=${state.playWhenReady} " +
            "queuedBytes=${socket?.queueSize() ?: 0L} events=$sentEvents " +
            (httpTelemetry?.diagnostics() ?: "httpTelemetry=unavailable")
    }

    init {
        scheduler.scheduleWithFixedDelay({ lock.withLock {
            if (active() && state.playWhenReady && !finished) send("playing")
        } }, heartbeatIntervalMs, heartbeatIntervalMs, TimeUnit.MILLISECONDS)
        lock.withLock { queueConnectionIfNeeded() }
    }

    override fun permitsMediaOrigin(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && url.host in hosts

    override fun requestHeaders(url: String): Map<String, String> {
        if (url.toHttpUrlOrNull()?.let(::permitsMediaOrigin) != true) return emptyMap()
        lock.withLock {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(initialTokenWaitMs)
            while (true) {
                checkUsable()
                token?.let { value ->
                    return buildMap {
                        put("Accepts-Controls", value)
                        descriptor.guardToken?.takeIf { it.isNotBlank() }?.let {
                            put("Authorizations", "Bearer $it")
                        }
                    }
                }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw IOException("Playback session token was not received")
                try {
                    tokenChanged.awaitNanos(remaining)
                } catch (exception: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Interrupted waiting for playback session").apply {
                        initCause(exception)
                    }
                }
            }
        }
    }

    override fun update(state: PlaybackRuntimeState): Unit = lock.withLock {
        if (!active()) return@withLock
        httpTelemetry?.update(state.withProviderAudioLabel())
        val previous = this.state
        this.state = state
        if (finished) {
            if (!state.playWhenReady) return@withLock
            finished = false
            queueConnectionIfNeeded()
            send("playback_start")
        } else if (providerSelectionChanged(previous, state)) {
            send("playback_start")
        }
        if (previous.playWhenReady != state.playWhenReady || !connected) {
            publishPlaybackIntent(state.playWhenReady)
        }
    }

    private fun publishPlaybackIntent(playWhenReady: Boolean) {
        val sent = send(if (playWhenReady) "resumed" else "paused")
        pendingPlaybackIntent = if (sent) null else playWhenReady
    }

    private fun PlaybackRuntimeState.withProviderAudioLabel(): PlaybackRuntimeState {
        // Media3 often exposes only a language such as "rus". The provider's HTTP
        // audio label names the selected translation, and remains authoritative only
        // while the provider track ID still identifies the captured translation.
        val effectiveAudioId = providerAudioId ?: capturedAudioId
        return if (capturedAudioId != null && effectiveAudioId == capturedAudioId && capturedAudioLabel != null) {
            copy(audioTrackLabel = capturedAudioLabel)
        } else this
    }

    private fun providerSelectionChanged(previous: PlaybackRuntimeState, next: PlaybackRuntimeState): Boolean =
        (next.providerResolution ?: capturedResolution) != (previous.providerResolution ?: capturedResolution) ||
            (next.providerAudioId ?: capturedAudioId) != (previous.providerAudioId ?: capturedAudioId)

    override fun seek(positionMs: Long): Unit = lock.withLock {
        if (!active()) return@withLock
        httpTelemetry?.seek(positionMs)
        finished = false
        state = state.copy(positionMs = positionMs)
        queueConnectionIfNeeded()
        send("seeked")
    }

    override fun ended() = lock.withLock {
        if (!active() || finished) return@withLock
        httpTelemetry?.ended()
        send("ended")
        finished = true
        pendingPlaybackIntent = null
        state = state.copy(playWhenReady = false)
        reconnect?.cancel(false)
        reconnect = null
        if (!connected) {
            // A pending upgrade must not start a session after the episode ended.
            generation++
            socket?.cancel()
            socket = null
        }
    }

    override fun playbackError(errorCode: String) {
        httpTelemetry?.playbackError(errorCode)
    }

    override fun close() = lock.withLock {
        if (closed) return@withLock
        closed = true
        httpTelemetry?.close()
        generation++
        connected = false
        reconnect?.cancel(false)
        socket?.cancel()
        socket = null
        scheduler.shutdownNow()
        tokenChanged.signalAll()
    }

    private fun active(): Boolean {
        if (closed || failure != null) return false
        // Provider metadata is a renewal hint, not an observed media/socket expiry.
        // A healthy connection and its current token remain usable past this hint.
        return true
    }

    private fun checkUsable() {
        if (closed) throw IOException("Playback session closed")
        active()
        failure?.let { throw it }
    }

    private fun queueConnectionIfNeeded() {
        if (socket == null && reconnect == null && !reconnectExhausted) {
            reconnect = scheduler.schedule({ connect() }, 0, TimeUnit.MILLISECONDS)
        }
    }

    private fun stop(error: IOException) {
        failure = error
        httpTelemetry?.close()
        generation++
        connected = false
        reconnect?.cancel(false)
        socket?.cancel()
        socket = null
        scheduler.shutdownNow()
        tokenChanged.signalAll()
    }

    private fun connect(): Unit = lock.withLock {
        reconnect = null
        if (!active() || finished) return@withLock
        val currentGeneration = ++generation
        connectionCount++
        try {
            val url = descriptor.observedWebSocketUrl.replaceFirst("wss://", "https://")
                    .replaceFirst("ws://", "http://").toHttpUrl().newBuilder()
                    .setQueryParameter("t", now().toString()).build().toString()
            val request = Request.Builder().url(url).apply {
                descriptor.webSocketHeaders.forEach { (name, value) -> header(name, value) }
            }.build()
            socket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = lock.withLock {
                    if (currentGeneration != generation || !active()) {
                        webSocket.cancel()
                        return@withLock
                    }
                    socket = webSocket
                    connected = true
                    successfulConnections++
                    lastHandshakeStatus = response.code
                    send("playback_start")
                    if (!initialized) initialized = send("init")
                    // Playback intent can arrive while the handshake is still pending.
                    // Synchronize it on the opened socket instead of losing that event.
                    val intent = pendingPlaybackIntent ?: true.takeIf { state.playWhenReady }
                    if (intent != null && !finished && send(if (intent) "resumed" else "paused")) {
                        pendingPlaybackIntent = null
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) = lock.withLock {
                    if (currentGeneration != generation || !active()) return@withLock
                    receivedMessages++
                    val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                        ?: return@withLock
                    if ((message["type"] as? JsonPrimitive)?.content != "config_update") return@withLock
                    val next = (message["edge_hash"] as? JsonPrimitive)?.content
                    if (!next.isNullOrBlank() && next != "null") {
                        if (token != next) tokenChanges++
                        token = next
                        tokenUpdates++
                        lastTokenUpdateAt = now()
                        attempts = 0
                        tokenChanged.signalAll()
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    disconnected(currentGeneration, null, closeCode = code)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    disconnected(currentGeneration, response, error = t)
                }
            })
        } catch (error: Exception) {
            disconnected(currentGeneration, null, error = error)
        }
    }

    private fun disconnected(callbackGeneration: Long, response: Response?, error: Throwable? = null,
        closeCode: Int? = null): Unit = lock.withLock {
        if (callbackGeneration != generation || !active()) return@withLock
        lastHandshakeStatus = response?.code ?: lastHandshakeStatus
        lastFailureClass = error?.javaClass?.simpleName
        lastCloseCode = closeCode
        generation++ // Any subsequent callbacks from this socket are stale.
        connected = false
        socket?.cancel()
        socket = null
        // Unlike the player, the queue cannot recover from a rejected fragment without a
        // provider cooldown. Wait for this socket's replacement configuration first.
        if (isDownload) token = null
        val disconnectedAt = now()
        val retryAt = response?.let { httpRetryAfterEpochMs(it.headers.toMultimap(), disconnectedAt) }
        if (response != null && isHandshakeRestriction(response.code, retryAt, disconnectedAt)) {
            stop(PlaybackSessionRestrictedException(response.code, retryAt))
            return@withLock
        }
        if (!finished) scheduleReconnect(response?.code, retryAt, disconnectedAt)
    }

    private fun scheduleReconnect(code: Int?, retryAt: Long?, disconnectedAt: Long) {
        if (attempts >= 30) {
            // Interactive playback may still have usable buffered media and a current token.
            reconnectExhausted = true
            if (token == null) stop(IOException("Playback session reconnection limit reached"))
            return
        }
        val delay = reconnectDelay(code, retryAt, disconnectedAt)
        attempts++
        reconnect = scheduler.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
    }

    // The download queue owns retries. Only interactive playback can keep an existing
    // media token while reconnecting after a bare handshake refusal.
    private fun isHandshakeRestriction(code: Int, retryAt: Long?, disconnectedAt: Long): Boolean =
        code == 429 || (code == 403 && (isDownload || retryAt != null && retryAt > disconnectedAt))

    private fun reconnectDelay(code: Int?, retryAt: Long?, disconnectedAt: Long): Long {
        val backoff = (reconnectBaseMs * (1L shl attempts.coerceAtMost(20))).coerceAtMost(15_000)
        val retryDelay = if (code == 503 && retryAt != null && retryAt > disconnectedAt) {
            // Saturate untrusted deadlines rather than overflowing into an immediate retry.
            if (disconnectedAt < 0 && retryAt > Long.MAX_VALUE + disconnectedAt) Long.MAX_VALUE
            else retryAt - disconnectedAt
        } else 0L
        return maxOf(backoff, retryDelay)
    }

    private fun send(type: String): Boolean {
        if (!connected) return false
        val fields = template.toMutableMap()
        fields["type"] = JsonPrimitive(type)
        fields["current_time"] = JsonPrimitive(state.positionMs.coerceAtLeast(0) / 1_000)
        fields["resolution"] = JsonPrimitive(state.providerResolution ?: template["resolution"]?.jsonPrimitive?.content.orEmpty())
        fields["track_id"] = JsonPrimitive(state.providerAudioId ?: template["track_id"]?.jsonPrimitive?.content.orEmpty())
        fields["speed"] = JsonPrimitive(state.speed)
        fields["subtitle"] = JsonPrimitive(state.subtitleIndex)
        fields["ts"] = JsonPrimitive(now())
        if (socket?.send(JsonObject(fields).toString()) == true) {
            sentMessages++
            sentEvents[type] = (sentEvents[type] ?: 0) + 1
            return true
        }
        return false
    }
}
