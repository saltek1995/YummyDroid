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
import me.yummydroid.app.data.selectForPreferredQuality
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
    private var pendingStudio: String? = null
    val audioPending get() = pendingStudio != null
    val canSelectAudio get() = ready && !inAd && !audioPending && seekPendingUntil == null &&
        (state.value.phase == VideoPhase.Playing || state.value.phase == VideoPhase.Paused)
    private var seekId = 0
    private var verifyQualityUntil: Long? = null
    private var seekQuality: SeekQualityCheck? = null
    private var decodedHeight: Int? = null
    private val pendingPhase get() = if (playWhenReady) VideoPhase.Buffering else VideoPhase.Paused

    /** The embedded controller can report the requested quality before the picture switches. */
    fun observeVideoHeight(height: Int) {
        if (!inAd) decodedHeight = height
    }

    fun frameUrl(url: String) = YummyFrameProtocol.frameUrl(url, siteOrigin, playWhenReady, state.value.positionMs)

    // A lost ad-end event must not disable failure recovery indefinitely.
    fun waitingForAd(nowMs: Long): Boolean = adStartedAtMs?.let { nowMs - it < AD_TIMEOUT_MS } == true

    /** A replacement browser starts from the same episode position and playback intent. */
    fun detachFrame() {
        pendingStudio = null
        seekId = 0
        decodedHeight = null
        ready = false
        adStartedAtMs = null
        snapshots.value = state.value.copy(embeddedFrameReady = false)
    }

    fun fail(kind: PlaybackFailureKind = PlaybackFailureKind.PlayerError) {
        if (state.value.phase == VideoPhase.Failed) return
        pendingStudio = null
        failure = PlaybackFailure(kind, playWhenReady = playWhenReady)
        snapshots.value = state.value.copy(phase = VideoPhase.Failed, embeddedFrameReady = false)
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
        seekId++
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

    fun selectAudio(studio: String): Boolean {
        if (!canSelectAudio || studio.toIntOrNull()?.takeIf { it > 0 }?.toString() != studio) return false
        pendingStudio = studio
        send(YummyFrameProtocol.audio(studio))
        return true
    }

    fun selectQuality(quality: PreferredQuality) {
        if (state.value.phase == VideoPhase.Failed) return
        metadata.value = metadata.value.copy(preferredQuality = quality)
        if (ready && !inAd) sendQuality()
    }

    private fun sendQuality(recoverFrom: List<SourceQuality>? = null, playing: Boolean = false) {
        if (recoverFrom == null) seekQuality = null
        val current = metadata.value
        val target = current.qualities.selectForPreferredQuality(
            current.preferredQuality, height = { it.height }, screenHeightPx = screenHeightPx(),
        )?.height ?: return
        if (recoverFrom != null) {
            val check = seekQuality ?: return
            if (recoverFrom.none { it.height == target }) return
            if (!check.needsCorrection(target, current.currentHeight, nowMs(), playing)) return
        }
        send(YummyFrameProtocol.quality(target))
    }

    fun receive(message: String) {
        if (state.value.phase == VideoPhase.Failed) return
        val event = runCatching { Json.parseToJsonElement(message) }.getOrNull() as? JsonObject ?: return
        val type = event.field("type")?.content ?: return
        if (type == "host-error") return fail()
        if (type == "ad") return updateAd(event.field("phase")?.content)
        // Do not publish the previous voice's last state under the newly selected video.
        if (audioPending) {
            when {
                type == "error" -> fail(PlaybackFailureKind.SourceUnavailable)
                event.field("studio")?.content != pendingStudio -> return
                type == "audio-timeout" -> fail(PlaybackFailureKind.SourceUnavailable)
                type == "dub" -> pendingStudio = null
            }
            return
        }
        // Never feed ad time, duration, errors, or completion into the episode lifecycle.
        if (inAd) return
        when (type) {
            "error" -> fail(PlaybackFailureKind.SourceUnavailable)
            "ready" -> sendIntent()
            "ended" -> endEpisode()
            "state" -> update(event)
        }
    }

    private fun endEpisode() {
        if (!ready || seekPendingUntil?.let { nowMs() < it } == true) return
        val current = state.value
        snapshots.value = current.copy(
            phase = VideoPhase.Ended,
            positionMs = current.durationMs.takeIf { it > 0 } ?: current.positionMs,
        )
    }

    private fun updateAd(phase: String?) {
        when (phase) {
            "started" -> {
                if (inAd || state.value.phase == VideoPhase.Ended) return
                adStartedAtMs = nowMs()
                decodedHeight = null
                ready = false
                snapshots.value = state.value.copy(phase = pendingPhase, embeddedFrameReady = false)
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
    }

    private fun update(event: JsonObject) {
        val current = state.value
        if (current.phase == VideoPhase.Ended || event.field("ready")?.booleanOrNull != true) return
        // The native host can still have a response queued when a nearby second seek is sent.
        val responseSeek = event.field("seekId")?.intOrNull
        if (responseSeek != null && responseSeek != seekId) return
        val position = timelinePosition(event, current) ?: return
        val duration = event.milliseconds("duration")?.takeIf { it > 0 } ?: current.durationMs
        updateMetadata(event, duration, current)
        val buffered = event.milliseconds("buffered")?.takeIf { seekPendingUntil == null && it > position }
        val phase = framePhase(event)
        snapshots.value = current.copy(
            phase = phase, positionMs = position, durationMs = duration, seekable = duration > 0,
            bufferedPositionMs = buffered,
            embeddedFrameReady = current.embeddedFrameReady || event.field("buffering")?.booleanOrNull != true,
        )
    }

    private fun framePhase(event: JsonObject) = when {
        !playWhenReady -> VideoPhase.Paused
        event.field("buffering")?.booleanOrNull == true -> VideoPhase.Buffering
        event.field("paused")?.booleanOrNull == true -> VideoPhase.Buffering
        else -> VideoPhase.Playing
    }

    private fun updateMetadata(event: JsonObject, duration: Long, current: VideoSnapshot) {
        val previous = metadata.value
        val checking = ready && verifyQualityUntil?.let { nowMs() < it } == true
        val offered = (event["heights"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            ?.filter { it > 0 && PreferredQuality.fromHeight(it) != null }?.distinct()?.sortedDescending()
            ?.map { SourceQuality(height = it) } ?: previous.qualities
        // The first polls at the new position can still describe a preview or the old frame.
        val provisional = checking && !offered.containsAll(previous.qualities)
        val qualities = if (provisional) previous.qualities else offered
        metadata.value = previous.copy(
            audioLabel = event.field("audio")?.contentOrNull?.takeIf { it.isNotBlank() },
            currentHeight = decodedHeight?.takeIf { height -> qualities.any { it.height == height } }
                ?: event.field("height")?.intOrNull ?: 0,
            qualities = qualities,
            segments = (event["segments"] as? JsonArray)?.skipSegments(duration) ?: previous.segments,
        )
        when {
            !ready -> restoreFrame(current)
            qualities != previous.qualities -> sendQuality()
            checking -> sendQuality(recoverFrom = offered, playing = framePhase(event) == VideoPhase.Playing)
        }
    }

    private fun restoreFrame(current: VideoSnapshot) {
        verifyQualityUntil = null
        ready = true
        if (seekPendingUntil != null) sendSeek()
        applyVolume?.invoke(current.volume)
        send(YummyFrameProtocol.rate(current.speed))
        if (!playWhenReady) sendIntent()
        sendQuality()
    }

    // A reply from the old timeline must not replace the new position, available tracks or buffer.
    private fun timelinePosition(event: JsonObject, current: VideoSnapshot): Long? {
        val time = event.milliseconds("time")
        val deadline = seekPendingUntil ?: return time ?: current.positionMs
        if (!ready) return current.positionMs
        if (event.field("buffering")?.booleanOrNull == true) {
            snapshots.value = current.copy(phase = pendingPhase)
            return null
        }
        val now = nowMs()
        if (now < deadline && !nearSeekTarget(time, current.positionMs)) return null
        seekPendingUntil = null
        verifyQualityUntil = now + QUALITY_SETTLE_MS
        seekQuality = SeekQualityCheck()
        return time ?: current.positionMs
    }

    private fun nearSeekTarget(time: Long?, target: Long) = time != null && abs(time - target) < 2_000L

    companion object {
        private const val QUALITY_SETTLE_MS = 2_000L
        const val AD_TIMEOUT_MS = 120_000L
    }
}

// setQuality has no acknowledgement. A state poll at the requested height confirms
// the switch. Retry one ignored correction only within the current seek window.
private class SeekQualityCheck {
    private var requestedAt: Long? = null
    private var done = false

    fun needsCorrection(target: Int, actual: Int, now: Long, playing: Boolean): Boolean {
        if (done || actual <= 0) return false
        val first = requestedAt
        if (actual == target) {
            if (first != null) done = true
            return false
        }
        if (first == null) {
            requestedAt = now
            return true
        }
        if (!playing || now - first < 1_250L) return false
        done = true
        return true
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
