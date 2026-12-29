package me.yummydroid.app.data

import kotlinx.coroutines.withContext

/** Storage holds a provider key and an absolute deadline. An additional refusal cannot extend an active wait. */
class DownloadSourceCooldowns(
    private val read: (String) -> Long,
    private val write: (String, Long) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    fun isAvailable(video: VideoVariant): Boolean = waitingFor(listOf(video)) == null

    fun waitingFor(videos: List<VideoVariant>): DownloadSourceCoolingDown? = synchronized(lock) {
        val now = nowMs()
        videos.asSequence().map { it.cooldownKey() }.distinct()
            .map(read).filter { it > now }.minOrNull()?.let { DownloadSourceCoolingDown(it) }
    }

    fun restrict(video: VideoVariant, statusCode: Int? = null, retryAtMs: Long? = null): DownloadSourceCoolingDown = synchronized(lock) {
        val key = video.cooldownKey()
        val now = nowMs()
        val until = read(key).takeIf { it > now }
            ?: maxOf(now + COOLDOWN_MS, retryAtMs ?: 0L).also { write(key, it) }
        DownloadSourceCoolingDown(until, statusCode)
    }

    private fun VideoVariant.cooldownKey(): String = "source:" + downloadSourceKey

    private companion object {
        // Android repositories and desktop queues can share the same persistent store.
        val lock = Any()
        const val COOLDOWN_MS = 5 * 60 * 1000L
    }
}

/** Use one policy per candidate, from provider discovery through the requests for a single transfer. */
suspend fun <T> DownloadSourceCooldowns?.withDownloadSource(video: VideoVariant, action: suspend () -> T): T {
    val policy = if (this == null) DownloadSourceRequestPolicy() else DownloadSourceRequestPolicy(
        checkSource = { waitingFor(listOf(video))?.let { throw it } },
        restrict = { statusCode -> restrict(video, statusCode) },
    )
    policy.beforeRequest()
    return try {
        withContext(policy) { action() }
    } catch (failure: PlaybackSessionRestrictedException) {
        // A provider can decline the session handshake before a media response reaches the HTTP policy.
        throw this?.restrict(video, failure.statusCode, failure.retryAtEpochMs) ?: failure
    }
}
