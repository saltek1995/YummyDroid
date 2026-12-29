package me.yummydroid.app.data

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import kotlin.math.roundToLong

data class OfflineHlsPart(val url: String, val range: LongRange?, val durationMs: Long)

data class OfflineHlsPlan(
    val parts: List<OfflineHlsPart>,
    val fragmentedMp4: Boolean,
    val durationMs: Long,
    val signature: String,
)

private const val MAX_PLAYLIST_BYTES = 1_048_576
private const val MAX_MEDIA_SEGMENTS = 20_000
private const val MAX_PART_BYTES = 64L * 1024 * 1024
private const val MAX_DURATION_MS = 86_400_000L
private const val MAX_RESOLVED_URL_CHARS = 4_194_304
private val decimalDuration = Regex("""[0-9]+(?:\.[0-9]+)?""")
private val rangeSyntax = Regex("""[0-9]+(?:@[0-9]+)?""")
private val resolutionSyntax = Regex("""[1-9][0-9]*x[1-9][0-9]*""")
private val attributeSyntax = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,"\s]+)(,|$)""")

private fun validHls(condition: Boolean) {
    if (!condition) throw IOException("Unsupported or invalid offline HLS playlist")
}

private fun String.checkResource(absolute: Boolean = true): URI {
    validHls(length in 1..4096 && !startsWith('\'') && !endsWith('\''))
    val uri = try {
        URI(this)
    } catch (_: URISyntaxException) {
        throw IOException("Invalid HLS resource")
    }
    validHls(uri.rawUserInfo == null && uri.rawFragment == null && uri.port != 0 && uri.port <= 65535)
    if (absolute || uri.isAbsolute) validHls(uri.scheme.equals("https", true) && uri.host != null)
    if (uri.rawAuthority != null) validHls(uri.host != null)
    return uri
}

private fun playlistLines(text: String, baseUrl: String): Sequence<String> {
    baseUrl.checkResource()
    validHls(text.length <= MAX_PLAYLIST_BYTES && text.toByteArray().size <= MAX_PLAYLIST_BYTES)
    val lines = text.removePrefix("\uFEFF").lineSequence().map { it.trim() }
    validHls(lines.firstOrNull() == "#EXTM3U")
    return lines.drop(1).filter { it.isNotEmpty() && (!it.startsWith('#') || it.startsWith("#EXT", true)) }
}

// Keep commas inside quoted CODECS and URI values and reject ambiguous duplicate attributes.
private fun String.attributes(): Map<String, String> {
    val value = substringAfter(':', "")
    validHls(value.isNotEmpty() && !value.endsWith(','))
    val result = mutableMapOf<String, String>()
    var position = 0
    while (position < value.length) {
        val match = attributeSyntax.matchAt(value, position) ?: throw IOException("Invalid HLS attributes")
        val (key, field) = match.destructured
        validHls(result.put(key, field.removeSurrounding("\"")) == null)
        position = match.range.last + 1
    }
    return result
}

private fun Map<String, String>.standalone(): Boolean {
    if ("AUDIO" in this || "VIDEO" in this || "SUBTITLES" in this) return false
    if ("CLOSED-CAPTIONS" in this && get("CLOSED-CAPTIONS") != "NONE") return false
    val codecs = get("CODECS")?.split(',')?.map { it.trim().lowercase() } ?: return true
    return codecs.count { it.substringBefore('.') == "avc1" } == 1 &&
        (codecs.size == 1 || (codecs.size == 2 && codecs.any { it == "mp4a.40.2" || it == "mp4a" }))
}

/** Returns the standalone variants in automatic quality order, or an empty list for a media playlist. */
fun offlineHlsVariants(text: String, baseUrl: String): List<HlsVariant> {
    val lines = playlistLines(text, baseUrl)
    if (lines.none {
            it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") ||
                it.startsWith("#EXT-X-SESSION-KEY") || it.startsWith("#EXT-X-I-FRAME-STREAM-INF")
        }
    ) return emptyList()

    val variants = mutableListOf<HlsVariant>()
    var pending: Map<String, String>? = null
    var count = 0
    for (line in lines) {
        val stream = pending
        when {
            stream != null -> {
                validHls(!line.startsWith('#'))
                line.checkResource(absolute = false)
                if (stream.standalone()) {
                    // The shared bandwidth matcher also matches AVERAGE-BANDWIDTH. Pass only the peak value.
                    val bandwidth = stream["BANDWIDTH"]?.toIntOrNull() ?: 0
                    val resolution = stream["RESOLUTION"]
                    validHls(bandwidth > 0 && (resolution == null || resolutionSyntax.matches(resolution)))
                    val metadata = "#EXT-X-STREAM-INF:BANDWIDTH=$bandwidth" +
                        resolution?.let { ",RESOLUTION=$it" }.orEmpty()
                    val variant = "$metadata\n$line".hlsVariants(baseUrl).single()
                    variant.url.checkResource()
                    validHls(resolution == null || variant.height.validVideoQualityHeight() != null)
                    variants += variant
                }
                pending = null
            }
            line.startsWith("#EXT-X-STREAM-INF:") -> {
                validHls(++count <= 256)
                pending = line.attributes()
            }
            line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:") -> Unit
            line.startsWith("#EXT-X-VERSION:") || line == "#EXT-X-INDEPENDENT-SEGMENTS" -> Unit
            else -> throw IOException("Unsupported HLS master playlist")
        }
    }
    validHls(pending == null && variants.isNotEmpty())
    return variants.sortedWith(
        compareByDescending<HlsVariant> { (it.height ?: 0).qualityPreferenceScore(PreferredQuality.Auto) }
            .thenByDescending { it.bandwidth },
    )
}

/** A single complete, unencrypted timeline suitable for indexing as one local movie. */
fun offlineHlsPlan(text: String, baseUrl: String): OfflineHlsPlan {
    var segments = 0
    var hasMap = false
    var pending = false
    var ended = false
    val headerTags = mutableSetOf<String>()
    var urlChars = 0
    for (line in playlistLines(text, baseUrl)) {
        validHls(!ended)
        val tag = line.substringBefore(':')
        val value = line.substringAfter(':', "")
        when {
            !line.startsWith('#') -> {
                validHls(pending && ++segments <= MAX_MEDIA_SEGMENTS)
                line.checkResource(absolute = false)
                urlChars += line.resolveUrlAgainst(baseUrl).length
                validHls(urlChars <= MAX_RESOLVED_URL_CHARS)
                pending = false
            }
            tag == "#EXTINF" -> {
                val duration = value.substringBefore(',')
                validHls(!pending && duration.length <= 32 && decimalDuration.matches(duration))
                pending = true
            }
            tag == "#EXT-X-BYTERANGE" -> validHls(pending && rangeSyntax.matches(value))
            tag == "#EXT-X-MAP" -> {
                validHls(!hasMap && !pending && segments == 0)
                val attrs = line.attributes()
                val uri = attrs["URI"] ?: throw IOException("Missing HLS initialization resource")
                uri.checkResource(absolute = false)
                validHls(attrs.keys.all { it == "URI" || it == "BYTERANGE" })
                validHls(attrs["BYTERANGE"] == line.hlsAttribute("BYTERANGE"))
                attrs["BYTERANGE"]?.let { validHls(rangeSyntax.matches(it)) }
                hasMap = true
            }
            line == "#EXT-X-KEY:METHOD=NONE" || tag == "#EXT-X-PROGRAM-DATE-TIME" -> Unit
            line == "#EXT-X-ENDLIST" -> {
                validHls(!pending && segments > 0)
                ended = true
            }
            else -> {
                validHls(segments == 0 && !pending && headerTags.add(tag))
                validHls(
                    when (tag) {
                        "#EXT-X-PLAYLIST-TYPE" -> value == "VOD"
                        "#EXT-X-ALLOW-CACHE" -> value == "YES" || value == "NO"
                        "#EXT-X-MEDIA-SEQUENCE" -> (value.toLongOrNull() ?: -1L) >= 0
                        "#EXT-X-VERSION", "#EXT-X-TARGETDURATION" -> (value.toIntOrNull() ?: 0) > 0
                        else -> line == "#EXT-X-INDEPENDENT-SEGMENTS"
                    },
                )
            }
        }
    }
    validHls(ended)
    val plan = text.removePrefix("\uFEFF").toHlsSingleFilePlan(baseUrl, variantBandwidth = 0)
    validHls(segments == plan.segments.size && hasMap == (plan.initUrl != null))
    val parts = buildList {
        plan.initUrl?.let { add(offlinePart(it, plan.initRange, 0, fragmented = true)) }
        // Round boundaries, not individual durations. Per-part rounding can shift
        // the end of a two-hour 30 fps movie by several video frames.
        var elapsedMs = 0.0
        for (segment in plan.segments) {
            val ms = segment.durationSeconds * 1000
            validHls(segment.encryption == null && ms in 1.0..MAX_DURATION_MS.toDouble())
            val start = elapsedMs.roundToLong()
            elapsedMs += ms
            add(offlinePart(segment.url, segment.byteRange, elapsedMs.roundToLong() - start, hasMap))
        }
    }
    val durationMs = parts.sumOf { it.durationMs }
    validHls(durationMs <= MAX_DURATION_MS)
    return OfflineHlsPlan(parts, hasMap, durationMs, plan.signature())
}

private fun offlinePart(url: String, range: LongRange?, ms: Long, fragmented: Boolean): OfflineHlsPart {
    val path = url.checkResource().path
    when (path.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4s", "cmfv" -> validHls(fragmented)
        "ts", "m2ts" -> validHls(!fragmented)
        "m3u8", "mpd", "mkv", "webm", "vtt", "aac", "mp3", "m4a", "cmfa" -> validHls(false)
    }
    if (range != null) validHls(range.last - range.first < MAX_PART_BYTES)
    return OfflineHlsPart(url, range, ms)
}
