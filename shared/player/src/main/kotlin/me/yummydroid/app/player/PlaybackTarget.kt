package me.yummydroid.app.player

import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.hasSameVoiceAs
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.data.yummyAudioHost
import me.yummydroid.app.sourceSelectionKey
import okhttp3.HttpUrl.Companion.toHttpUrl

/** A change belongs to the requested episode even while the renderer still shows the previous one. */
enum class PlaybackChangeKind { Episode, Voice, Source, Quality, Replay }

data class PlayerSelection(
    val video: VideoVariant,
    val positionMs: Long,
    val quality: PreferredQuality,
    val playWhenReady: Boolean,
    val kind: PlaybackChangeKind,
    val previousPlayWhenReady: Boolean,
)

fun VideoVariant.playerSelection(
    next: VideoVariant,
    positionMs: Long,
    quality: PreferredQuality,
    playWhenReady: Boolean,
    replay: Boolean = false,
): PlayerSelection {
    val kind = when {
        next.animeId != animeId || !next.isSameEpisodeAs(this) -> PlaybackChangeKind.Episode
        !hasSameVoiceAs(next) -> PlaybackChangeKind.Voice
        id != next.id || sourceSelectionKey != next.sourceSelectionKey -> PlaybackChangeKind.Source
        replay -> PlaybackChangeKind.Replay
        else -> PlaybackChangeKind.Quality
    }
    val restart = kind == PlaybackChangeKind.Replay || kind == PlaybackChangeKind.Episode
    return PlayerSelection(next, if (restart) 0 else positionMs.coerceAtLeast(0), quality, restart || playWhenReady, kind, playWhenReady)
}

/** The catalogue video ID and the provider's studio selector are different identifiers. */
fun yummyVoiceSwitch(current: VideoVariant, frameUrl: String, change: PlayerSelection): String? {
    val next = change.video
    if (change.kind != PlaybackChangeKind.Voice || current.url != frameUrl) return null
    if (current.isOfflineAvailable || next.isOfflineAvailable || current.animeId != next.animeId ||
        current.playerId != next.playerId || current.player != next.player || !current.isSameEpisodeAs(next)
    ) return null
    val host = yummyAudioHost(frameUrl) ?: return null
    if (yummyAudioHost(next.url) != host) return null
    val studio = next.url.toHttpUrl().queryParameter("default_audio")
    return studio?.takeUnless { it == frameUrl.toHttpUrl().queryParameter("default_audio") }
}

data class ReadyPlayback<T : Any>(
    val stream: T,
    val video: VideoVariant,
    val startPositionMs: Long,
    val preferredQuality: PreferredQuality,
)

data class PlaybackTarget<T : Any>(
    val stream: T?,
    val video: VideoVariant,
    val startPositionMs: Long,
    val preferredQuality: PreferredQuality,
    val retained: Boolean,
)

/** Only the last ready frame can survive a replacement. A pending request never becomes the retained stream. */
fun <T : Any> playbackTarget(
    requestedVideo: VideoVariant,
    requestedStartPositionMs: Long,
    requestedQuality: PreferredQuality,
    readyStream: T?,
    previous: ReadyPlayback<T>?,
    allowRetention: Boolean = true,
): PlaybackTarget<T> {
    if (readyStream == null && allowRetention && previous?.video?.animeId == requestedVideo.animeId) {
        return PlaybackTarget(previous.stream, previous.video, previous.startPositionMs, previous.preferredQuality, true)
    }
    return PlaybackTarget(readyStream, requestedVideo, requestedStartPositionMs, requestedQuality, false)
}
