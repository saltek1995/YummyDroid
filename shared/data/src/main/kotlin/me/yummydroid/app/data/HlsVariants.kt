package me.yummydroid.app.data

import java.io.IOException

// HlsPlaylist
data class HlsVariant(
    val height: Int?,
    val bandwidth: Int,
    val url: String,
    val width: Int? = null,
    val audioPlaylistUrl: String? = null,
)

internal fun String.selectBestHlsVariant(
    baseUrl: String,
    preferredQuality: PreferredQuality,
): HlsVariant? {
    return hlsVariants(baseUrl).selectForQuality(preferredQuality)
}

fun String.hlsVariants(baseUrl: String): List<HlsVariant> = parseHlsVariants(baseUrl, null)

/** A single-file writer cannot join a separate audio/video playlist. In-band audio needs no extra file. */
fun String.singleFileHlsVariants(baseUrl: String): List<HlsVariant> =
    parseHlsVariants(baseUrl, HlsRenditions(this, baseUrl, null, allowSeparate = false))

fun String.downloadHlsVariants(baseUrl: String, audioId: String?): List<HlsVariant> =
    parseHlsVariants(baseUrl, HlsRenditions(this, baseUrl, audioId, allowSeparate = true))

private val audioCodecs = setOf("mp4a", "aac", "ac-3", "ec-3", "ac-4", "opus", "flac", "alac", "mp3", "vorbis")

/** Unknown codecs and missing metadata are not evidence of an audio-only variant. */
private fun String.isAudioOnlyVariant(): Boolean {
    if (!contains("CODECS", ignoreCase = true)) return false
    val attributes = try {
        hlsAttributes()
    } catch (_: IOException) {
        return false
    }
    if ("VIDEO" in attributes || "RESOLUTION" in attributes) return false
    val codecs = attributes["CODECS"] ?: return false
    return codecs.split(',').all { it.trim().substringBefore('.').lowercase() in audioCodecs }
}

/** Keep EXT-X-MEDIA audio groups and their URIs. Only skip competing audio-only STREAM-INF pairs. */
fun String.videoPlaylistLines(): Sequence<String> {
    if (!contains("#EXT-X-STREAM-INF", ignoreCase = true)) return lineSequence()
    return sequence {
        var skipUri = false
        for (raw in lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                skipUri = line.isAudioOnlyVariant()
                if (skipUri) continue
            } else if (skipUri && line.isNotEmpty() && !line.startsWith('#')) {
                skipUri = false
                continue
            }
            yield(raw)
        }
    }
}

private fun String.parseHlsVariants(baseUrl: String, renditions: HlsRenditions?): List<HlsVariant> {
    val variants = mutableListOf<HlsVariant>()
    var pendingVariant: HlsVariantMetadata? = null
    val master = contains("#EXT-X-STREAM-INF:", ignoreCase = true)
    videoPlaylistLines().forEach { rawLine ->
        val line = rawLine.trim()
        when {
            line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) -> {
                pendingVariant = line.variantWithAudio(renditions)
            }
            line.isNotBlank() && !line.startsWith("#") -> {
                pendingVariant?.let { metadata ->
                    variants += HlsVariant(
                        height = metadata.height,
                        width = metadata.width,
                        bandwidth = metadata.bandwidth,
                        url = line.resolveUrlAgainst(baseUrl),
                        audioPlaylistUrl = metadata.audioPlaylistUrl,
                    )
                }
                pendingVariant = null
            }
        }
    }
    if (renditions != null && master && variants.isEmpty()) throw IOException("No HLS variant with matching audio")
    return variants
}

fun String.hlsSourceQualities(): List<SourceQuality> {
    return videoPlaylistLines()
        .map { it.trim() }
        .filter { line -> line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) }
        .map { line ->
            val metadata = line.toHlsVariantMetadata()
            SourceQuality(
                height = metadata.height,
                bitrate = metadata.bandwidth,
            )
        }
        .toList()
        .normalizedSourceQualities()
}

fun List<HlsVariant>.selectForQuality(preferredQuality: PreferredQuality, screenHeightPx: Int? = null): HlsVariant? {
    return selectForPreferredQuality(
        preferredQuality = preferredQuality,
        height = { it.height },
        bitrate = { it.bandwidth },
        screenHeightPx = screenHeightPx,
    )
}

fun List<HlsVariant>.selectExactQuality(preferredQuality: PreferredQuality): HlsVariant? {
    val preferredHeight = preferredQuality.height ?: return selectForQuality(preferredQuality)
    return filter { it.height == preferredHeight }
        .maxWithOrNull(compareBy<HlsVariant> { it.bandwidth })
}

/** Download quality is a promise about the saved file. Playback may adapt independently. */
data class DownloadQualityInfo(
    val url: String,
    val selected: Int? = null,
    val maximum: Int? = null,
    val available: List<SourceQuality> = emptyList(),
) {
    fun contains(height: Int): Boolean {
        selected?.let { return it == height }
        url.detectDownloadQualityHeight()?.let { return it == height }
        return maximum == height || available.any { it.height == height }
    }

    fun requireExact(quality: PreferredQuality) {
        val height = quality.height ?: return
        if (!contains(height)) throw IOException("Source does not contain selected quality ${quality.title}")
    }
}

fun List<HlsVariant>.selectDownloadVariant(
    quality: PreferredQuality,
    source: DownloadQualityInfo,
): HlsVariant? {
    if (isEmpty()) {
        source.requireExact(quality)
        return null
    }
    selectExactQuality(quality)?.let { return it }
    return filter { it.height != null && downloadFormatHeight(it.width, it.height) == quality.height }
        .maxByOrNull { it.bandwidth }
        ?: throw IOException("HLS source does not contain ${quality.title} quality")
}

// Films may be encoded without the black bars of the advertised 16:9 format.
internal fun downloadFormatHeight(width: Int?, height: Int): Int = when (width) {
    3840 -> 2160
    2560 -> 1440
    1920 -> 1080
    1280 -> 720
    854 -> 480
    640 -> 360
    else -> height
}.takeIf { height in (it * 2 / 3 + 1)..it } ?: height

private data class HlsVariantMetadata(
    val height: Int?,
    val width: Int?,
    val bandwidth: Int,
    val audioPlaylistUrl: String?,
)

private fun String.variantWithAudio(renditions: HlsRenditions?): HlsVariantMetadata? {
    if (renditions == null) return toHlsVariantMetadata()
    val audio = renditions.choose(hlsAttributes()) ?: return null
    return toHlsVariantMetadata(audio.url)
}

private fun String.toHlsVariantMetadata(audioPlaylistUrl: String? = null): HlsVariantMetadata {
    val resolution = hlsResolutionRegex.find(this)?.groupValues
    return HlsVariantMetadata(
        width = resolution?.get(1)?.toIntOrNull(),
        height = resolution?.get(2)?.toIntOrNull(),
        audioPlaylistUrl = audioPlaylistUrl,
        bandwidth = hlsBandwidthRegex
            .find(this)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0,
    )
}

private val hlsResolutionRegex = Regex("""(?i)RESOLUTION\s*=\s*(\d+)\s*x\s*(\d+)""")
private val hlsBandwidthRegex = Regex("""(?i)(?:^|[:,])\s*BANDWIDTH\s*=\s*(\d+)""")

fun String.isHlsPlaylistUrl(): Boolean {
    val lower = substringBefore('?').substringBefore('#').lowercase()
    return lower.endsWith(".m3u8") || "mpegurl" in lower
}
