package me.yummydroid.app.data

import java.io.IOException

// HlsPlaylist
data class HlsVariant(
    val height: Int?,
    val bandwidth: Int,
    val url: String,
    val width: Int? = null,
)

internal fun String.selectBestHlsVariant(
    baseUrl: String,
    preferredQuality: PreferredQuality,
): HlsVariant? {
    return hlsVariants(baseUrl).selectForQuality(preferredQuality)
}

fun String.hlsVariants(baseUrl: String): List<HlsVariant> {
    val variants = mutableListOf<HlsVariant>()
    var pendingVariant: HlsVariantMetadata? = null
    lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        when {
            line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) -> {
                pendingVariant = line.toHlsVariantMetadata()
            }
            line.isNotBlank() && !line.startsWith("#") -> {
                pendingVariant?.let { metadata ->
                    variants += HlsVariant(
                        height = metadata.height,
                        width = metadata.width,
                        bandwidth = metadata.bandwidth,
                        url = line.resolveUrlAgainst(baseUrl),
                    )
                }
                pendingVariant = null
            }
        }
    }
    return variants
}

fun String.hlsSourceQualities(): List<SourceQuality> {
    return lineSequence()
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
)

private fun String.toHlsVariantMetadata(): HlsVariantMetadata {
    val resolution = hlsResolutionRegex.find(this)?.groupValues
    return HlsVariantMetadata(
        width = resolution?.get(1)?.toIntOrNull(),
        height = resolution?.get(2)?.toIntOrNull(),
        bandwidth = hlsBandwidthRegex
            .find(this)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0,
    )
}

private val hlsResolutionRegex = Regex("""(?i)RESOLUTION\s*=\s*(\d+)\s*x\s*(\d+)""")
private val hlsBandwidthRegex = Regex("""(?i)BANDWIDTH\s*=\s*(\d+)""")

fun String.isHlsPlaylistUrl(): Boolean {
    val lower = substringBefore('?').substringBefore('#').lowercase()
    return lower.endsWith(".m3u8") || "mpegurl" in lower
}
