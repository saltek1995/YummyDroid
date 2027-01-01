package me.yummydroid.app.ui

import java.util.TreeMap
import kotlin.math.roundToLong
import me.yummydroid.app.data.HlsSingleFilePlan
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.completeHlsDownloadPlan
import me.yummydroid.app.data.hlsAttribute
import me.yummydroid.app.data.hlsSourceQualities
import me.yummydroid.app.data.dashSegmentPlan
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element

internal data class VlcSegmentDelivery(val status: Int, val contentRange: String?, val bytes: Long)

/** Transport progress only. VLC's cache-fill percentage cannot be converted to an episode time. */
internal class VlcSegmentProgress(private val height: Int?) {
    private data class Part(val url: HttpUrl, val range: LongRange?)
    private data class Span(val start: Long, val end: Long, val audio: Boolean)

    private val parts = mutableMapOf<Part, Span?>()
    private val audioPlaylists = mutableSetOf<HttpUrl>()
    private val ignoredPlaylists = mutableSetOf<HttpUrl>()
    private val video = TreeMap<Long, Long>()
    private val audio = TreeMap<Long, Long>()
    private var separateAudio = false
    @Volatile var videoQualities: List<SourceQuality> = emptyList()
        private set
    @Volatile var generation = 0L
        private set

    @Synchronized
    fun seek() {
        generation++
        video.clear()
        audio.clear()
    }

    fun hls(text: String, url: HttpUrl, base: HttpUrl) {
        if ("#EXT-X-STREAM-INF:" in text) {
            videoQualities = text.hlsSourceQualities()
            indexPlaylists(text, base)
            return
        }
        val isAudio = synchronized(this) {
            if (url in ignoredPlaylists) return
            url in audioPlaylists
        }
        // Live and discontinuous playlists have no fixed zero-based timeline.
        val plan = runCatching { text.completeHlsDownloadPlan(base.toString(), 0) }.getOrNull() ?: return
        index(plan, isAudio)
    }

    private fun indexPlaylists(text: String, base: HttpUrl) {
        val audioUrls = mutableSetOf<HttpUrl>()
        val ignoredUrls = mutableSetOf<HttpUrl>()
        for (line in text.lineSequence().map(String::trim)) {
            if (!line.startsWith("#EXT-X-MEDIA:") && !line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")) continue
            val uri = line.hlsAttribute("URI")?.let(base::resolve) ?: continue
            if (line.hlsAttribute("TYPE") == "AUDIO") audioUrls += uri else ignoredUrls += uri
        }
        synchronized(this) {
            audioPlaylists += audioUrls
            ignoredPlaylists += ignoredUrls
            if (audioUrls.isNotEmpty()) separateAudio = true
        }
    }

    fun dash(document: Element, base: HttpUrl) {
        val plan = runCatching {
            document.dashSegmentPlan(base, PreferredQuality.fromHeight(height) ?: PreferredQuality.Auto)
        }.getOrNull() ?: return
        plan.audio?.let { index(it, true) }
        index(plan.video, false)
    }

    @Synchronized
    private fun index(plan: HlsSingleFilePlan, isAudio: Boolean) {
        if (isAudio) separateAudio = true
        var seconds = 0.0
        var start = 0L
        for (segment in plan.segments) {
            if (parts.size >= 50_000 || !segment.durationSeconds.isFinite() || segment.durationSeconds <= 0) return
            seconds += segment.durationSeconds
            val end = (seconds * 1000).roundToLong()
            val key = Part(segment.url.toHttpUrlOrNull() ?: return, segment.byteRange)
            val span = Span(start, end, isAudio)
            // A repeated URL with no distinguishing byte range cannot identify a time.
            parts[key] = if (key in parts && parts[key] != span) null else span
            start = end
        }
    }

    @Synchronized
    fun delivered(url: HttpUrl, requestGeneration: Long, delivery: VlcSegmentDelivery) {
        if (requestGeneration != generation || delivery.bytes <= 0) return
        val part = when (delivery.status) {
            200 -> Part(url, null)
            206 -> rangedPart(url, delivery) ?: return
            else -> return
        }
        val span = parts[part] ?: return
        mergeSpan(span)
    }

    private fun rangedPart(url: HttpUrl, delivery: VlcSegmentDelivery): Part? {
        val match = byteRange.matchEntire(delivery.contentRange ?: return null) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val last = match.groupValues[2].toLongOrNull() ?: return null
        if (last < start || last - start != delivery.bytes - 1) return null
        val full = start == 0L && delivery.bytes == match.groupValues[3].toLongOrNull()
        val whole = Part(url, null)
        return if (full && whole in parts) whole else Part(url, start..last)
    }

    private fun mergeSpan(span: Span) {
        val ranges = if (span.audio) audio else video
        val previous = ranges.floorEntry(span.start)
        val start = previous?.takeIf { it.value >= span.start }?.key ?: span.start
        var end = span.end
        while (true) {
            val next = ranges.ceilingEntry(start)?.takeIf { it.key <= end } ?: break
            end = maxOf(end, next.value)
            ranges.remove(next.key)
        }
        ranges[start] = end
    }

    @Synchronized
    fun throughMs(positionMs: Long): Long? {
        val end = video.floorEntry(positionMs)?.value ?: return null
        val common = if (separateAudio) minOf(end, audio.floorEntry(positionMs)?.value ?: return null) else end
        return common.takeIf { it > positionMs }
    }

    private companion object {
        val byteRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
    }
}
