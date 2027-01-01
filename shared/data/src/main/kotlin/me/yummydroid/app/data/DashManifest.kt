package me.yummydroid.app.data

import java.io.IOException
import java.io.StringReader
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.HttpUrl
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource

const val MAX_DASH_MANIFEST_BYTES = 1_048_576L
const val MAX_DASH_FRAGMENT_BYTES = 64L * 1024 * 1024
private const val MAX_SEGMENTS = 20_000
private const val MAX_TRACK_URL_CHARS = 4_194_304
private const val MAX_TRACK_DURATION_SECONDS = 86_400L
private const val MAX_CANDIDATES_PER_TRACK = 8
private val videoCodecs = setOf("avc1", "avc3", "hvc1", "hev1")

/** A complete set of input tracks for the MP4 writer, from a DASH or HLS manifest. */
data class SegmentedMp4Plan(
    val video: HlsSingleFilePlan,
    val audio: HlsSingleFilePlan?,
    val height: Int,
    val durationUs: Long?,
    val hlsRenewals: HlsTrackRenewals? = null,
)

private fun supported(condition: Boolean) {
    if (!condition) throw IOException("Unsupported or invalid static DASH presentation")
}

private fun Element.children(name: String): List<Element> = buildList {
    var node = firstChild
    while (node != null) {
        if (node is Element && node.localName == name) add(node)
        node = node.nextSibling
    }
}

private fun Element.child(name: String): Element? = children(name).also { supported(it.size <= 1) }.singleOrNull()

private fun Element.attr(name: String): String? = getAttribute(name).trim().ifEmpty { null }

private fun String?.number(default: Long? = null): Long =
    (if (this == null) default else toLongOrNull()) ?: throw IOException("Invalid DASH number")

private fun HttpUrl.resolveResource(reference: String): HttpUrl {
    supported(reference.length <= 4096)
    val result = resolve(reference) ?: throw IOException("Invalid DASH resource")
    supported(result.scheme == scheme && result.host == host && result.port == port)
    supported(result.username.isEmpty() && result.password.isEmpty() && result.fragment == null)
    supported(result.toString().length <= 4096)
    return result
}

private fun readDashXml(xml: String): Document {
    // Parse characters (never a system ID). Some Android XML implementations lack factory security flags.
    supported(xml.length <= MAX_DASH_MANIFEST_BYTES && "<!DOCTYPE" !in xml && "<!ENTITY" !in xml)
    val builder = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IOException("External DASH entity") }
    return try {
        builder.parse(InputSource(StringReader(xml.removePrefix("\uFEFF"))))
    } catch (failure: org.xml.sax.SAXException) {
        throw IOException("Invalid DASH document", failure)
    }
}

/** Validated static presentation shared by offline planning and native playback adapters. */
fun parseDashDocument(xml: String, audioRole: String? = null): Element {
    val document = readDashXml(xml)
    val root = document.documentElement
    supported(root.localName == "MPD" && (root.attr("type") ?: "static") == "static")
    val all = document.getElementsByTagName("*")
    for (index in 0 until all.length) {
        val element = all.item(index) as Element
        if (element.localName in protectedElements || element.hasAttributeNS("urn:mpeg:cenc:2013", "default_KID")) {
            throw IOException("Protected DASH is not available offline")
        }
        supported(!element.hasAttributeNS("http://www.w3.org/1999/xlink", "href"))
    }
    if (audioRole != null) root.retainDashAudioRole(audioRole)
    return root
}

private fun Element.retainDashAudioRole(audioRole: String) {
    val period = child("Period") ?: throw IOException("Missing DASH period")
    val audio = period.children("AdaptationSet").filter { group ->
        val kind = group.children("Representation").map { DashRepresentation(group, it).kind }.distinct().singleOrNull()
        supported(kind in setOf("video", "audio", "text", "subtitle"))
        kind == "audio"
    }
    val selected = audio.singleOrNull { group ->
        group.children("Role").mapNotNull { it.attr("value") }.filter { it.startsWith("alias:") }
            .singleOrNull() == audioRole
    } ?: throw IOException("Missing or ambiguous DASH audio role")
    audio.filterNot { it === selected }.forEach { period.removeChild(it) }
}

private fun Element.dashRepresentations(): List<DashRepresentation> = buildList {
    for (group in children("AdaptationSet")) {
        for (representation in group.children("Representation")) {
            supported(size < 1024)
            add(DashRepresentation(group, representation))
        }
    }
}

internal fun Element.yummyVideoQualities(): List<SourceQuality> =
    child("Period")?.dashRepresentations().orEmpty().filter { it.kind == "video" }
        .map { SourceQuality(it.height) }.normalizedSourceQualities()

private val protectedElements = setOf("ContentProtection", "pssh", "pro", "Protection", "Laurl")

/** One finite period, one video and at most one selected audio track. No license or key requests. */
fun parseDashDownloadPlan(
    xml: String,
    url: HttpUrl,
    quality: PreferredQuality,
    audioId: String? = null,
): SegmentedMp4Plan = parseDashDocument(xml).dashSegmentPlan(url, quality, audioId)

/** Reuse the validated, audio-filtered document before the playback adapter rewrites its URLs. */
fun Element.dashSegmentPlan(
    url: HttpUrl,
    quality: PreferredQuality,
    audioId: String? = null,
): SegmentedMp4Plan = try {
    supported(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
    val root = this
    val period = root.child("Period") ?: throw IOException("Missing DASH period")
    period.attr("start")?.let { supported(Duration.parse(it).isZero) }
    val duration = (period.attr("duration") ?: root.attr("mediaPresentationDuration"))?.let {
        Duration.parse(it).also { value ->
            supported(value >= Duration.ofNanos(1000) && value <= Duration.ofSeconds(MAX_TRACK_DURATION_SECONDS))
        }
    }
    val representations = period.dashRepresentations()
    val durationUs = duration?.toNanos()?.div(1000L)
    fun select(candidates: List<DashRepresentation>): DashTrack {
        // A missing initialization or incomplete template in one rendition need not hide a usable one.
        // Bound retries since a single inherited template can expand to thousands of URLs.
        val ordered = candidates.filter { it.isMp4 }
            .sortedWith(compareByDescending<DashRepresentation> { it.height }.thenByDescending { it.bandwidth })
        var failure: IOException? = null
        for (candidate in ordered.take(MAX_CANDIDATES_PER_TRACK)) {
            try {
                return candidate.plan(root, period, url, durationUs)
            } catch (invalid: IOException) {
                failure = invalid
            }
        }
        throw failure ?: IOException("DASH source does not contain selected tracks")
    }
    val video = select(representations.filter { it.matchesVideoQuality(quality) })
    val audio = representations.audioCandidates(audioId)?.let(::select)
    // The local muxer subtracts one common timestamp from both tracks, never independent offsets.
    supported(audio == null || audio.offsetUs == video.offsetUs)
    SegmentedMp4Plan(
        video = video.files,
        audio = audio?.files,
        height = video.height,
        durationUs = durationUs,
    )
} catch (failure: IOException) {
    throw failure
} catch (failure: Exception) {
    throw IOException("Invalid DASH manifest", failure)
}

private data class DashTrack(val files: HlsSingleFilePlan, val height: Int, val offsetUs: Long)

private fun List<DashRepresentation>.audioCandidates(audioId: String?): List<DashRepresentation>? {
    val audio = filter { it.kind == "audio" }
    val requested = audioId?.takeIf { it.isNotBlank() }
    if (audio.isEmpty() && requested == null) return null
    val groups = audio.groupBy { it.set }
    val selected = if (requested != null) {
        groups.entries.singleOrNull { it.key.attr("id") == requested }?.value
            ?: audio.singleOrNull { it.id == requested }?.let(::listOf)
    } else groups.values.singleOrNull()
    return selected ?: throw IOException("Missing or ambiguous DASH audio selection")
}

private class DashRepresentation(val set: Element, private val representation: Element) {
    private fun attr(name: String) = (representation.attr(name) ?: set.attr(name))?.also { supported(it.length <= 1024) }

    val id = representation.attr("id")
    private val mime = attr("mimeType")?.substringBefore(';')?.trim()?.lowercase()
    private val codecs = attr("codecs")?.split(',')?.map { it.trim().lowercase().substringBefore('.') }.orEmpty()
    val height = attr("height")?.toIntOrNull() ?: 0
    val formatHeight = downloadFormatHeight(attr("width")?.toIntOrNull(), height)
    val kind = attr("contentType")?.lowercase() ?: mime?.substringBefore('/')?.takeIf { it != "application" }
        ?: when {
            height > 0 -> "video"
            codecs == listOf("mp4a") || attr("audioSamplingRate") != null -> "audio"
            else -> ""
        }
    val bandwidth = attr("bandwidth")?.toIntOrNull() ?: 0
    val isMp4 = (mime == null || mime == "$kind/mp4" || mime == "application/mp4") && when (kind) {
        "audio" -> codecs.all { it == "mp4a" }
        "video" -> codecs.isEmpty() || (codecs.any { it in videoCodecs } && codecs.all { it in videoCodecs || it == "mp4a" })
        else -> false
    }

    fun matchesVideoQuality(quality: PreferredQuality): Boolean =
        kind == "video" && height in 1..8192 &&
            (quality.height == null || quality.height == height || quality.height == formatHeight)

    // Limit expansion before materializing long repeated URLs and their checkpoint signature.
    private var remainingUrlChars = MAX_TRACK_URL_CHARS
    private fun resource(base: HttpUrl, reference: String): String {
        val resolved = base.resolveResource(reference)
        supported(resolved.pathSegments.last().isNotEmpty() || resolved.query != null)
        val url = resolved.toString()
        remainingUrlChars -= url.length
        supported(remainingUrlChars >= 0)
        return url
    }

    fun plan(root: Element, period: Element, origin: HttpUrl, durationUs: Long?): DashTrack {
        supported(bandwidth >= 0)
        val hierarchy = listOf(root, period, set, representation)
        val base = hierarchy.fold(origin) { url, parent ->
            // BaseURLs at one level are alternatives. Never forward credentials to a different origin.
            val reference = parent.children("BaseURL").firstOrNull()?.textContent?.trim()
            if (reference.isNullOrEmpty()) url else url.resolveResource(reference)
        }
        val definitions = hierarchy.flatMap { parent ->
            listOfNotNull(parent.child("SegmentTemplate"), parent.child("SegmentList"), parent.child("SegmentBase"))
        }.asReversed()
        supported(definitions.map { it.localName }.distinct().size <= 1)
        val addressing = DashAddressing(definitions, durationUs)
        val files = when (definitions.firstOrNull()?.localName) {
            "SegmentTemplate" -> templatePlan(base, addressing)
            "SegmentList" -> listPlan(base, addressing)
            else -> {
                // A SegmentBase index references byte offsets in a complete MP4. Fetch it once, including its init.
                val source = addressing.initialization?.attr("sourceURL")
                supported(source == null || base.resolveResource(source) == base)
                HlsSingleFilePlan(0, null, "mp4", bandwidth, listOf(HlsMediaSegment(base.toString(), null, 0.0)))
            }
        }
        // A missing file reference must never turn into a second manifest fetch or a directory request.
        val seen = mutableMapOf<String, Long>()
        fun validate(url: String, range: LongRange?) {
            supported(url != origin.toString() && (url != base.toString() || base.pathSegments.last().isNotEmpty()))
            val previousEnd = seen.put(url, range?.last ?: Long.MAX_VALUE)
            supported(previousEnd == null || (range != null && previousEnd < range.first))
        }
        files.initUrl?.let { validate(it, files.initRange) }
        files.segments.forEach { validate(it.url, it.byteRange) }
        return DashTrack(files, height, addressing.offsetUs)
    }

    private fun listPlan(base: HttpUrl, addressing: DashAddressing): HlsSingleFilePlan {
        val rows = addressing.definitions.firstNotNullOfOrNull { it.children("SegmentURL").ifEmpty { null } }
            ?: throw IOException("Missing DASH segments")
        supported(rows.size <= MAX_SEGMENTS)
        addressing.validateList(rows.size)
        val init = addressing.initialization
        val initRange = init?.attr("range")?.toByteRange()
        if (init == null) {
            // A standalone MP4 can carry its own initialization. Never concatenate uninitialized fragments.
            supported(rows.size == 1 && rows.single().attr("mediaRange") == null)
        } else {
            supported(init.attr("sourceURL") != null || initRange != null)
        }
        val segments = rows.map { row ->
            val range = row.attr("mediaRange")?.toByteRange()
            supported(row.attr("media") != null || range != null)
            HlsMediaSegment(resource(base, row.attr("media").orEmpty()), null, 0.0, range)
        }
        val initUrl = init?.let { resource(base, it.attr("sourceURL").orEmpty()) }
        return HlsSingleFilePlan(addressing.start, initUrl, "mp4", bandwidth, segments, initRange)
    }

    private fun templatePlan(base: HttpUrl, addressing: DashAddressing): HlsSingleFilePlan {
        val media = addressing.field("media") ?: throw IOException("Missing DASH media template")
        val times = addressing.templateTimes()
        fun expand(template: String, index: Int? = null): String {
            supported(template.length <= 4096)
            val path = templateToken.replace(template) { match ->
                val token = match.groupValues[1]
                val value = when (token) {
                    "" -> {
                        supported(match.value == "$$")
                        return@replace "$"
                    }
                    "RepresentationID" -> return@replace id?.takeIf { idPattern.matches(it) && '%' !in match.value }
                        ?: throw IOException("Invalid DASH representation ID")
                    "Bandwidth" -> bandwidth.toLong().also { supported(it > 0) }
                    "Number" -> addressing.start + (index ?: throw IOException("Invalid initialization template"))
                    "Time" -> times[index ?: throw IOException("Invalid initialization template")]
                    else -> throw IOException("Unsupported DASH template")
                }
                value.toString().padStart(match.groupValues[2].toIntOrNull() ?: 0, '0')
            }
            return resource(base, path)
        }
        val initialization = addressing.initialization
        val initRange = initialization?.attr("range")?.toByteRange()
        val initUrl = when {
            initialization != null -> {
                supported(initialization.attr("sourceURL") != null || initRange != null)
                resource(base, initialization.attr("sourceURL").orEmpty())
            }
            addressing.initTemplate != null -> expand(addressing.initTemplate)
            else -> throw IOException("Missing DASH initialization")
        }
        val segments = times.indices.map { index ->
            HlsMediaSegment(expand(media, index), null, addressing.segmentDuration(times, index))
        }
        return HlsSingleFilePlan(addressing.start, initUrl, "mp4", bandwidth, segments, initRange)
    }
}

private val idPattern = Regex("[A-Za-z0-9._-]{1,128}")
private val templateToken = Regex("""\$\$|\$(RepresentationID|Bandwidth|Number|Time)(?:%(?:0([1-9]|1[0-9]|20))?d)?\$|\$""")

private fun Long.ceilDivPositive(divisor: Long): Long {
    supported(this > 0 && divisor > 0)
    return 1 + (this - 1) / divisor
}

/** Definitions are ordered from the selected representation up to the MPD. */
private class DashAddressing(val definitions: List<Element>, durationUs: Long?) {
    fun field(name: String) = definitions.firstNotNullOfOrNull { it.attr(name) }
    private val initSource = definitions.firstOrNull { it.child("Initialization") != null || it.attr("initialization") != null }
    val initialization = initSource?.child("Initialization")
    val initTemplate = initSource?.attr("initialization")
    private val timeline = definitions.firstNotNullOfOrNull { it.child("SegmentTimeline") }
    private val scale = field("timescale").number(1).also { supported(it in 1..1_000_000_000L) }
    private val maxTicks = MAX_TRACK_DURATION_SECONDS * scale
    private val offset = field("presentationTimeOffset").number(0).also {
        supported(it in 0..Long.MAX_VALUE - maxTicks && (it == 0L || timeline != null))
        supported(it / scale < Long.MAX_VALUE / 1_000_000)
    }
    val offsetUs = offset / scale * 1_000_000 + (offset % scale) * 1_000_000 / scale
    private val periodTicks = durationUs?.let {
        it / 1_000_000 * scale + (it % 1_000_000 * scale + 999_999) / 1_000_000
    }
    val start = field("startNumber").number(1).also { supported(it in 0..Int.MAX_VALUE.toLong()) }
    private val declaredCount = field("endNumber")?.number()?.let {
        supported(it in start until start + MAX_SEGMENTS)
        (it - start + 1).toInt()
    }
    private val duration = field("duration")?.number()?.also { supported(it in 1..maxTicks) }

    fun validateList(size: Int) {
        supported(declaredCount == null || declaredCount == size)
        if (timeline != null) {
            segmentTimes(timeline, size)
        } else if (duration != null) {
            supported(size <= maxTicks.ceilDivPositive(duration))
            supported(periodTicks == null || size.toLong() == periodTicks.ceilDivPositive(duration))
        }
    }

    fun segmentDuration(times: List<Long>, index: Int): Double {
        val end = times.getOrNull(index + 1) ?: periodTicks?.plus(offset) ?: return 0.0
        return (end - times[index]).coerceAtLeast(0L).toDouble() / scale
    }

    fun templateTimes(): List<Long> {
        timeline?.let { return segmentTimes(it, declaredCount) }
        if (duration == null) {
            // Number-only VOD with an explicit last segment needs no inferred timestamps.
            supported(declaredCount != null && !field("media").orEmpty().contains("\$Time"))
            return List(checkNotNull(declaredCount)) { 0L }
        }
        val count = periodTicks?.ceilDivPositive(duration) ?: declaredCount?.toLong()
            ?: throw IOException("Unbounded DASH template")
        supported(count in 1..MAX_SEGMENTS.toLong() && (declaredCount == null || count.toInt() == declaredCount))
        supported(count <= maxTicks.ceilDivPositive(duration))
        return List(count.toInt()) { it.toLong() * duration }
    }

    private fun segmentTimes(timeline: Element, expectedCount: Int?): List<Long> = buildList {
        val entries = timeline.children("S")
        supported(entries.size in 1..MAX_SEGMENTS)
        var time = offset
        entries.forEachIndexed { index, entry ->
            val length = entry.attr("d").number()
            val repeats = entry.attr("r").number(0)
            supported(length in 1..maxTicks && repeats in -1L until MAX_SEGMENTS.toLong())
            val startTime = entry.attr("t").number(if (index == 0) 0 else time)
            if (index == 0 && offset == 0L) {
                // AAC priming can put the first video sample slightly after audio. Keep the
                // original timestamp for $Time$ URLs and never allow a whole missing segment.
                supported(startTime in 0..minOf(scale / 10, length - 1))
                time = startTime
            } else {
                // The local muxer cannot synthesize missing samples or trim overlapping fragments.
                supported(startTime == time)
            }
            val count = when {
                repeats >= 0L -> repeats + 1
                index < entries.lastIndex -> (entries[index + 1].attr("t").number() - time).ceilDivPositive(length)
                periodTicks != null -> (periodTicks - (time - offset)).ceilDivPositive(length)
                expectedCount != null -> (expectedCount - size).toLong()
                else -> throw IOException("Unbounded DASH timeline")
            }
            supported(count in 1L..(MAX_SEGMENTS - size).toLong())
            repeat(count.toInt()) {
                supported(time - offset < (periodTicks ?: maxTicks))
                add(time)
                time = Math.addExact(time, length)
            }
        }
        supported(expectedCount == null || size == expectedCount)
        // Allow up to 100 ms of rounding between MPD duration and track timescales.
        supported(periodTicks == null || periodTicks - (time - offset) <= scale / 10)
    }
}

private fun String.toByteRange(): LongRange {
    val first = substringBefore('-').number()
    val last = substringAfter('-', "").number()
    supported(first >= 0 && last >= first && last < Long.MAX_VALUE && last - first < MAX_DASH_FRAGMENT_BYTES)
    return first..last
}
