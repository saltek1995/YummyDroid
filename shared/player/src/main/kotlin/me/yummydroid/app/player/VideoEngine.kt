package me.yummydroid.app.player

import kotlinx.coroutines.flow.StateFlow
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.SubtitleAppearance

/** One engine instance owns one playback attempt. Never log resolved URLs or headers. */
class VideoInput(
    val location: String,
    val headers: Map<String, String> = emptyMap(),
    val startMs: Long = 0,
    val speed: Float = 1f,
    val subtitles: List<ResolvedSubtitleTrack> = emptyList(),
    val subtitleAppearance: SubtitleAppearance = SubtitleAppearance(),
    val targetHeight: Int? = null,
    val sessionDescriptor: me.yummydroid.app.data.PlaybackSessionDescriptor? = null,
    val providerAudioId: String? = null,
    val mimeType: String? = null,
    val provider: PlaybackProvider = PlaybackProvider.Unknown,
    val bufferPreset: PlayerBufferPreset = PlayerBufferPreset.Standard,
    val durationSeconds: Int? = null,
)

/** A live lease replaces captured tokens, even when it supplies no token for this particular URL. */
fun mergePlaybackRequestHeaders(
    headers: Map<String, String>,
    extra: Map<String, String> = emptyMap(),
    sessionHeaders: Map<String, String>? = null,
): Map<String, String> {
    val base = if (sessionHeaders == null) headers else headers.filterKeys {
        !it.equals("Accepts-Controls", true) && !it.equals("Authorizations", true)
    }
    val result = linkedMapOf<String, String>()
    for (source in listOf(base, extra, sessionHeaders.orEmpty())) {
        for ((name, value) in source) {
            result.keys.firstOrNull { it.equals(name, true) }?.let(result::remove)
            result[name] = value
        }
    }
    return result
}

enum class VideoPhase { Opening, Playing, Paused, Buffering, Ended, Failed }

data class VideoTrack(val id: Int, val label: String)

data class VideoSnapshot(
    val phase: VideoPhase = VideoPhase.Opening,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Int = 100,
    val speed: Float = 1f,
    val seekable: Boolean = false,
    val subtitleTracks: List<VideoTrack> = emptyList(),
    val subtitleId: Int = -1,
    val canSetVolume: Boolean = true,
    /** Media timestamp at the end of contiguous buffered playback, if the engine reports it. */
    val bufferedPositionMs: Long? = null,
    /** Startup/rebuffer cache fill, not a fraction of the episode. */
    val bufferingPercent: Int? = null,
    /** Cumulative media bytes from the transport when progress is observable. */
    val receivedBytes: Long = 0L,
    /** End of contiguous media delivered to the decoder, independent of its retained cache. */
    val receivedThroughMs: Long? = null,
)

/** Platform bindings implement transport and rendering only. The client owns the queue and UI. */
interface VideoEngine : AutoCloseable {
    val state: StateFlow<VideoSnapshot>
    /** Read at the time of a user command, even when a picker obscures the last UI frame. */
    fun currentPositionMs(): Long = state.value.positionMs
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setVolume(percent: Int)
    fun setSpeed(speed: Float)
    override fun close()
}
