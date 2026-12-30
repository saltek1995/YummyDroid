package me.yummydroid.app.player

import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.KNOWN_YUMMY_SITE_DOMAINS
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.normalizedSkipSegments
import me.yummydroid.app.data.urlOrigin

data class YummyFrameMetadata(
    val qualities: List<SourceQuality> = emptyList(),
    val segments: List<VideoSkipSegment> = emptyList(),
    val preferredQuality: PreferredQuality = PreferredQuality.Auto,
    val audioLabel: String? = null,
    val currentHeight: Int = 0,
) {
    // The frame knows the timings for this cut. Keep catalogue timings for missing kinds.
    fun controllerVideo(video: VideoVariant): VideoVariant {
        if (segments.isEmpty()) return video
        val fallback = video.skipSegments.filter { entry -> segments.none { it.kind == entry.kind } }
        val timings = if (fallback.isEmpty()) segments else (segments + fallback).normalizedSkipSegments()
        return video.copy(skipSegments = timings)
    }
}

/** One episode, driven serially by its browser host. All event times on the wire are in seconds. */
class YummyFrameSession(
    startMs: Long,
    durationSeconds: Int?,
    play: Boolean,
    quality: PreferredQuality,
    speed: Float,
    siteBase: String,
    private val screenHeightPx: () -> Int?,
    private val nowMs: () -> Long,
    private val send: (String) -> Unit,
    private val onAdChanged: (Boolean) -> Unit,
    private val applyVolume: ((Int) -> Unit)? = null,
) {
    val siteBaseUrl = siteBase.takeIf { it in KNOWN_YUMMY_SITE_DOMAINS } ?: DEFAULT_SITE_BASE_URL
    val siteOrigin = requireNotNull(siteBaseUrl.urlOrigin())
    private val snapshots = MutableStateFlow(
        VideoSnapshot(
            phase = if (play) VideoPhase.Buffering else VideoPhase.Paused,
            positionMs = startMs.coerceAtLeast(0),
            durationMs = durationSeconds?.takeIf { it > 0 }?.times(1000L) ?: 0L,
            speed = speed.validRate(),
            seekable = (durationSeconds ?: 0) > 0,
            canSetVolume = applyVolume != null,
        ),
    )
    val state = snapshots.asStateFlow()
    @Volatile var failure = PlaybackFailure(PlaybackFailureKind.PlayerError)
        private set
    private val metadata = MutableStateFlow(YummyFrameMetadata(preferredQuality = quality))
    val frameMetadata = metadata.asStateFlow()
    var playWhenReady = play
        private set
    val bufferedPositionMs: Long get() = state.value.let { it.bufferedPositionMs ?: it.positionMs }
    var ready = false
        private set
    private var adStartedAtMs: Long? = null
    private val inAd get() = adStartedAtMs != null
    private var seekPendingUntil: Long? = null
    private val pendingPhase get() = if (playWhenReady) VideoPhase.Buffering else VideoPhase.Paused

    fun frameUrl(url: String) = YummyFrameProtocol.frameUrl(url, siteOrigin, playWhenReady, state.value.positionMs)

    // A lost ad-end event must not disable failure recovery indefinitely.
    fun waitingForAd(nowMs: Long): Boolean = adStartedAtMs?.let { nowMs - it < AD_TIMEOUT_MS } == true

    /** A replacement browser starts from the same episode position and playback intent. */
    fun detachFrame() {
        ready = false
        adStartedAtMs = null
    }

    fun fail(kind: PlaybackFailureKind = PlaybackFailureKind.PlayerError) {
        if (state.value.phase == VideoPhase.Failed) return
        failure = PlaybackFailure(kind, playWhenReady = playWhenReady)
        snapshots.value = state.value.copy(phase = VideoPhase.Failed)
    }

    fun requestPlayback(play: Boolean) {
        if (state.value.phase == VideoPhase.Failed) return
        playWhenReady = play
        if (state.value.phase != VideoPhase.Ended) snapshots.value = state.value.copy(phase = pendingPhase)
        sendIntent()
    }

    private fun sendIntent() = send(YummyFrameProtocol.intent(playWhenReady))

    fun seekTo(positionMs: Long) {
        val current = state.value
        if (current.phase == VideoPhase.Failed) return
        snapshots.value = current.copy(
            positionMs = positionMs.coerceIn(0, current.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE),
            bufferedPositionMs = null,
            phase = if (current.phase == VideoPhase.Ended) pendingPhase else current.phase,
        )
        seekPendingUntil = Long.MAX_VALUE
        if (ready && !inAd) sendSeek()
    }

    private fun sendSeek() {
        seekPendingUntil = nowMs() + 3_000L
        send(YummyFrameProtocol.seek(state.value.positionMs))
    }

    fun setVolume(percent: Int) {
        val apply = applyVolume ?: return
        if (state.value.phase == VideoPhase.Failed) return
        snapshots.value = state.value.copy(volume = percent.coerceIn(0, 100))
        if (ready && !inAd) apply(state.value.volume)
    }

    fun setSpeed(speed: Float) {
        if (state.value.phase == VideoPhase.Failed) return
        snapshots.value = state.value.copy(speed = speed.validRate())
        if (ready && !inAd) send(YummyFrameProtocol.rate(state.value.speed))
    }

    fun selectQuality(quality: PreferredQuality) {
        if (state.value.phase == VideoPhase.Failed) return
        metadata.value = metadata.value.copy(preferredQuality = quality)
        if (ready && !inAd) sendQuality()
    }

    private fun sendQuality() {
        val current = metadata.value
        if (current.qualities.isNotEmpty()) {
            val heights = current.qualities.mapNotNull { it.height }
            send(YummyFrameProtocol.quality(current.preferredQuality, heights, screenHeightPx()))
        }
    }

    fun receive(message: String) {
        if (state.value.phase == VideoPhase.Failed) return
        val event = runCatching { Json.parseToJsonElement(message) }.getOrNull() as? JsonObject ?: return
        val type = event.field("type")?.content ?: return
        if (type == "host-error") return fail()
        if (type == "ad") {
            when (event.field("phase")?.content) {
                "started" -> {
                    if (inAd || state.value.phase == VideoPhase.Ended) return
                    adStartedAtMs = nowMs()
                    ready = false
                    snapshots.value = state.value.copy(phase = pendingPhase)
                }
                "ended" -> {
                    if (!inAd) return
                    adStartedAtMs = null
                    // The provider resumes automatically, even if the user paused during the break.
                    if (!playWhenReady) sendIntent()
                }
                else -> return
            }
            onAdChanged(inAd)
            return
        }
        // Never feed ad time, duration, errors, or completion into the episode lifecycle.
        if (inAd) return
        when (type) {
            "error" -> fail(PlaybackFailureKind.SourceUnavailable)
            "ready" -> sendIntent()
            "ended" -> {
                if (!ready || seekPendingUntil?.let { nowMs() < it } == true) return
                val current = state.value
                snapshots.value = current.copy(
                    phase = VideoPhase.Ended,
                    positionMs = current.durationMs.takeIf { it > 0 } ?: current.positionMs,
                )
            }
            "state" -> update(event)
        }
    }

    private fun update(event: JsonObject) {
        val current = state.value
        if (current.phase == VideoPhase.Ended || event.field("ready")?.booleanOrNull != true) return
        val previous = metadata.value
        val duration = event.milliseconds("duration")?.takeIf { it > 0 } ?: current.durationMs
        val qualities = (event["heights"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            ?.filter { it > 0 && PreferredQuality.fromHeight(it) != null }?.distinct()?.sortedDescending()
            ?.map { SourceQuality(height = it) } ?: previous.qualities
        metadata.value = previous.copy(
            audioLabel = event.field("audio")?.contentOrNull?.takeIf { it.isNotBlank() },
            currentHeight = event.field("height")?.intOrNull ?: 0,
            qualities = qualities,
            segments = (event["segments"] as? JsonArray)?.skipSegments(duration) ?: previous.segments,
        )
        if (!ready) {
            ready = true
            if (seekPendingUntil != null) sendSeek()
            applyVolume?.invoke(current.volume)
            send(YummyFrameProtocol.rate(current.speed))
            if (!playWhenReady) sendIntent()
            sendQuality()
        } else if (qualities != previous.qualities) sendQuality()
        // A snapshot requested before a seek can arrive after the local timeline moved.
        val time = event.milliseconds("time")
        val position = if (time != null &&
            (seekPendingUntil?.let { nowMs() < it } != true || abs(time - current.positionMs) < 2_000)
        ) {
            seekPendingUntil = null
            time
        } else current.positionMs
        val buffered = event.milliseconds("buffered")?.takeIf { seekPendingUntil == null && it > position }
        val phase = when {
            !playWhenReady -> VideoPhase.Paused
            event.field("buffering")?.booleanOrNull == true || event.field("paused")?.booleanOrNull == true ->
                VideoPhase.Buffering
            else -> VideoPhase.Playing
        }
        snapshots.value = current.copy(
            phase = phase, positionMs = position, durationMs = duration, seekable = duration > 0,
            bufferedPositionMs = buffered,
        )
    }

    companion object {
        const val AD_TIMEOUT_MS = 120_000L
    }
}

private fun Float.validRate() = takeIf { it.isFinite() && it > 0f } ?: 1f
private fun JsonObject.field(key: String) = this[key] as? JsonPrimitive
private fun JsonObject.milliseconds(key: String) = field(key)?.doubleOrNull
    ?.takeIf { it.isFinite() && it >= 0 && it <= Long.MAX_VALUE / 1_000_000.0 }
    ?.let { (it * 1000).toLong() }

private fun JsonArray.skipSegments(durationMs: Long): List<VideoSkipSegment> {
    val limit = durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
    return mapNotNull { entry ->
        val range = entry as? JsonObject ?: return@mapNotNull null
        val kind = VideoSkipKind.entries.find { it.title == range.field("kind")?.content } ?: return@mapNotNull null
        val start = range.milliseconds("start") ?: return@mapNotNull null
        val end = range.milliseconds("end") ?: return@mapNotNull null
        VideoSkipSegment(kind, start, end.coerceAtMost(limit))
    }.normalizedSkipSegments()
}
