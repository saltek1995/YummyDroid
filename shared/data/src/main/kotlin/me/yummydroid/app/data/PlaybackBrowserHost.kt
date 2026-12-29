package me.yummydroid.app.data

import kotlinx.coroutines.*

/** System browser primitives only. Pages, discovery, provider state and media selection live in shared. */
interface PlaybackBrowserHost {
    val dispatcher: CoroutineDispatcher
    fun newPage(): PlaybackPage
    fun logTiming(message: String) = Unit
}

data class PageRequest(val url: String, val method: String, val requestHeaders: Map<String, String>)
data class PageResponse(
    val mimeType: String, val encoding: String, val statusCode: Int, val reason: String,
    val headers: Map<String, String>, val body: ByteArray,
) {
    constructor(mimeType: String, body: ByteArray) : this(mimeType, "UTF-8", 200, "OK", emptyMap(), body)
}

data class PageConfig(
    val baseUrl: String,
    val html: String,
    val userAgent: String? = null,
    val loadImages: Boolean = true,
    val requireGesture: Boolean = true,
    val allowMixedContent: Boolean = false,
    val scriptOrigin: String? = null,
    val documentScript: String? = null,
    val bridgeName: String? = null,
    val bridgeMethods: Set<String> = emptySet(),
    val message: (String, List<String?>) -> Unit = { _, _ -> },
    val intercept: (PageRequest) -> PageResponse?,
    val httpError: (String, Int) -> Unit = { _, _ -> },
    val networkError: (String, Int, String) -> Unit = { _, _, _ -> },
    val tlsError: (String, Int) -> Unit = { _, _ -> },
    val failed: (Throwable) -> Unit,
    val initialBridgeMethod: String? = null,
)

/** Callbacks are serialized on the browser dispatcher except interception and bridge messages.
 * Interception must be off that dispatcher so a request can suspend while setting a cookie.
 */
interface PlaybackPage : AutoCloseable {
    val supportsDocumentStartScript: Boolean get() = true
    val userAgent: String
    val version: String?
    val applicationId: String? get() = null
    fun cookie(url: String): String?
    suspend fun setCookie(url: String, value: String)
    fun load(config: PageConfig)
    fun evaluate(script: String)
    override fun close()
}

internal fun browserClockMs() = System.nanoTime() / 1_000_000L

internal class BrowserTaskQueue(dispatcher: CoroutineDispatcher) {
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    fun post(action: () -> Unit) { scope.launch { action() } }
    fun postDelayed(action: () -> Unit, delayMs: Long) { scope.launch { delay(delayMs); action() } }
    fun cancel() = scope.cancel()
}

interface CapturedSubtitleCache : PlaybackSubtitleMaterializer {
    val generation: Long get() = SubtitleCacheAccess.generation()
    fun materializeCapturedBody(
        url: String, contentType: String?, body: String, cacheGeneration: Long = generation,
    ): ResolvedSubtitleTrack?
    suspend fun validateTracks(
        tracks: List<ResolvedSubtitleTrack>, headers: Map<String, String>, cacheGeneration: Long = generation,
    ): List<ResolvedSubtitleTrack>
}

object SubtitleCacheAccess {
    private var generation = 0L

    @Synchronized fun generation(): Long = generation

    @Synchronized fun <T> publish(expectedGeneration: Long, action: () -> T): T? =
        if (generation == expectedGeneration) action() else null

    @Synchronized fun clear(action: () -> Unit) {
        generation += 1L
        action()
    }
}
