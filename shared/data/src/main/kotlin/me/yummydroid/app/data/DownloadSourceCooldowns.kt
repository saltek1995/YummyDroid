package me.yummydroid.app.data

import kotlinx.coroutines.withContext

/** Only an explicit later provider deadline can extend an active wait. */
class DownloadSourceCooldowns(
    private val read: (String) -> Long,
    private val write: (String, Long) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    fun isAvailable(video: VideoVariant): Boolean = waitingFor(listOf(video)) == null

    internal fun restrictResponse(video: VideoVariant, statusCode: Int, headers: Map<String, List<String>>) =
        restrict(video, statusCode, httpRetryAfterEpochMs(headers, nowMs()))

    internal fun requestPolicy(video: VideoVariant) = DownloadSourceRequestPolicy(
        checkSource = { waitingFor(listOf(video))?.let { throw it } },
        restrict = { statusCode, headers -> restrictResponse(video, statusCode, headers) },
        clockMs = nowMs,
    )

    fun waitingFor(videos: List<VideoVariant>): DownloadSourceCoolingDown? = synchronized(lock) {
        val now = nowMs()
        videos.asSequence().map { it.cooldownKey() }.distinct()
            .map(read).filter { it > now }.minOrNull()?.let { DownloadSourceCoolingDown(it) }
    }

    fun restrict(video: VideoVariant, statusCode: Int? = null, retryAtMs: Long? = null): DownloadSourceCoolingDown = synchronized(lock) {
        val key = video.cooldownKey()
        val now = nowMs()
        val active = read(key).takeIf { it > now }
        // A temporary server error can request a shorter wait than an access restriction.
        val hasDeadline = retryAtMs != null && retryAtMs > now
        val minimum = when {
            statusCode == 503 && hasDeadline -> now
            // Five short retries can all expire while the same Alloha playlist is still unavailable.
            statusCode == 403 && !hasDeadline && video.playbackProvider() == PlaybackProvider.Alloha ->
                now + ALLOHA_FORBIDDEN_MS
            else -> now + COOLDOWN_MS
        }
        val until = maxOf(active ?: minimum, retryAtMs ?: 0L)
        if (active != until) write(key, until)
        DownloadSourceCoolingDown(until, statusCode)
    }

    private fun VideoVariant.cooldownKey(): String = "source:" + downloadSourceKey

    private companion object {
        // Android repositories and desktop queues can share the same persistent store.
        val lock = Any()
        const val COOLDOWN_MS = 5 * 60 * 1000L
        const val ALLOHA_FORBIDDEN_MS = 30 * 60 * 1000L
    }
}

/** Use one policy per candidate, from provider discovery through the requests for a single transfer. */
suspend fun <T> DownloadSourceCooldowns?.withDownloadSource(video: VideoVariant, action: suspend () -> T): T {
    val policy = this?.requestPolicy(video) ?: DownloadSourceRequestPolicy()
    policy.beforeRequest()
    return try {
        withContext(policy) { action() }
    } catch (failure: PlaybackSessionRestrictedException) {
        // A provider can decline the session handshake before a media response reaches the HTTP policy.
        throw this?.restrict(video, failure.statusCode, failure.retryAtEpochMs) ?: failure
    }
}
