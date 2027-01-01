package me.yummydroid.app.data

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Response

/** Durable offsets in the same commit as the media cursor. No URLs or session credentials. */
@Serializable
data class HlsContinuity(
    val identity: String,
    val initEnd: Long,
    val firstEnd: Long,
    val lastStart: Long,
) {
    internal fun after(index: Int, prefix: Long, size: Long): HlsContinuity = when (index) {
        0 -> copy(initEnd = size)
        1 -> copy(firstEnd = size, lastStart = prefix)
        else -> copy(lastStart = prefix)
    }

    internal fun validFor(saved: HlsCheckpoint): Boolean = when {
        initEnd <= 0L || initEnd > saved.bytes -> false
        saved.completed == 1 -> initEnd == saved.bytes && firstEnd == 0L && lastStart == 0L
        firstEnd <= initEnd || firstEnd > saved.bytes || lastStart >= saved.bytes -> false
        saved.completed == 2 -> lastStart == initEnd && firstEnd == saved.bytes
        saved.completed == 3 -> lastStart == firstEnd
        else -> lastStart > firstEnd
    }
}

class HlsRenewal internal constructor(internal val identity: String, internal val parts: List<OfflineHlsPart>)

/** Only complete, unencrypted, single-timeline fMP4 with a known provider file and track qualifies. */
fun DownloadMediaPlaylist.renewalFor(stream: ResolvedVideoStream, validated: OfflineHlsPlan? = null): HlsRenewal? {
    if (stream.provider != PlaybackProvider.Alloha) return null
    val file = (stream.sessionDescriptor as? AllohaSessionDescriptor)?.telemetry ?: return null
    if (file.fileId.isBlank()) return null
    val audio = stream.providerAudioId?.takeIf { it.isNotBlank() } ?: return null
    val height = (variant?.height ?: stream.selectedVideoHeight).validVideoQualityHeight() ?: return null
    val plan = validated ?: try {
        offlineHlsPlan(text, url)
    } catch (_: IOException) {
        // Android also accepts playlists that cannot be verified after URL rotation.
        return null
    }
    val timeline = plan.renewalTimeline ?: return null
    val identity = listOf(
        "alloha", file.fileId, file.isTrailer, audio, height, stream.selectedVideoHeight,
        variant?.width, variant?.bandwidth, timeline,
    ).joinToString("|") { value -> value.toString().let { "${it.length}:$it" } }.checkpointSignature()
    return HlsRenewal(identity, plan.parts)
}

/** Both elementary tracks must still belong to the same presentation. */
class HlsTrackRenewals internal constructor(private val video: HlsRenewal, private val audio: HlsRenewal) {
    operator fun get(index: Int): HlsRenewal = when (index) {
        0 -> video
        1 -> audio
        else -> error("Unexpected HLS track")
    }
}

internal fun DownloadMediaPlaylist.trackRenewals(
    stream: ResolvedVideoStream, video: OfflineHlsPlan, audio: OfflineHlsPlan,
): HlsTrackRenewals? {
    // Use the selected master variant for both tracks. The audio playlist has no height of its own.
    val picture = renewalFor(stream, video) ?: return null
    val sound = renewalFor(stream, audio) ?: return null
    val pair = "${picture.identity}|${sound.identity}"
    return HlsTrackRenewals(
        HlsRenewal("video|$pair".checkpointSignature(), picture.parts),
        HlsRenewal("audio|$pair".checkpointSignature(), sound.parts),
    )
}

internal suspend fun HlsRenewal.matchesPrefix(
    saved: HlsCheckpoint,
    client: OkHttpClient,
    stream: ResolvedVideoStream,
    limiter: DownloadBandwidthLimiter,
    openPartial: () -> FileChannel,
): Boolean {
    val offsets = saved.continuity ?: return false
    if (offsets.identity != identity || saved.completed !in 2..parts.size || !offsets.validFor(saved)) return false
    return openPartial().use { file ->
        if (file.size() < saved.bytes) return false
        suspend fun matches(index: Int, start: Long, end: Long): Boolean {
            val part = parts[index]
            val size = end - start
            if (size !in 1L..64L * 1024 * 1024 || part.range?.let { it.last - it.first + 1 != size } == true) return false
            currentCoroutineContext().ensureActive()
            return client.withCancellableResponse(stream.downloadRequest(part.url, part.range)) { response ->
                response.validateVerification(part, size)
                file.matchesFragment(start, size, response.body.byteStream(), limiter)
            }
        }
        matches(0, 0, offsets.initEnd) && matches(1, offsets.initEnd, offsets.firstEnd) &&
            (saved.completed == 2 || matches(saved.completed - 1, offsets.lastStart, saved.bytes))
    }
}

private fun Response.hasExpectedRange(range: LongRange?): Boolean {
    val ranges = headers("Content-Range")
    return if (range == null) code == 200 && ranges.isEmpty()
    else code == 206 && parseDownloadContentRange(ranges.singleOrNull()) == range
}

private fun Response.validateVerification(part: OfflineHlsPart, size: Long) {
    if (!isSuccessful) throw downloadHttpFailure(code)
    val type = body.contentType()
    val unsupportedType = type?.type == "text" || type?.subtype in listOf("json", "xml", "vnd.apple.mpegurl", "x-mpegurl")
    if (!hasExpectedRange(part.range) || unsupportedType || headers("Content-Encoding").any { !it.equals("identity", true) }) {
        throw IOException("Invalid HLS verification response")
    }
    val length = body.contentLength()
    if (length != -1L && length != size) throw IOException("Unexpected HLS verification length")
}

private suspend fun FileChannel.matchesFragment(
    start: Long,
    size: Long,
    input: InputStream,
    limiter: DownloadBandwidthLimiter,
): Boolean {
    val remote = ByteArray(32 * 1024)
    val local = ByteBuffer.allocate(remote.size)
    position(start)
    var remaining = size
    var equal = true
    while (remaining > 0) {
        currentCoroutineContext().ensureActive()
        val count = input.read(remote, 0, minOf(remaining, remote.size.toLong()).toInt())
        if (count <= 0) throw EOFException("Incomplete HLS verification response")
        limiter.throttle(count.toLong())
        local.clear()
        local.limit(count)
        while (local.hasRemaining()) if (read(local) <= 0) throw EOFException("Incomplete local fragment")
        for (i in 0 until count) if (remote[i] != local.array()[i]) equal = false
        remaining -= count
    }
    if (input.read() != -1) throw IOException("Oversized HLS verification response")
    return equal
}
