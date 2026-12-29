package me.yummydroid.app.data

fun List<SourceQuality>.normalizedSourceQualities(): List<SourceQuality> {
    return asSequence()
        .mapNotNull { quality ->
            val height = quality.height.validVideoQualityHeight()
            if (height == null && quality.bitrate <= 0) null else quality.copy(height = height, bitrate = 0)
        }
        .distinctBy { it.height }
        .sortedByDescending { it.height ?: 0 }
        .toList()
}

fun List<SourceQuality>.bestSourceQualityPerHeight(): List<SourceQuality> {
    return normalizedSourceQualities()
        .filter { (it.height ?: 0) > 0 }
}

private val dashHeight = Regex("""(?i)\b(?:height|maxHeight)\s*=\s*["'](\d+)["']""")
private val qualityHeight = Regex(
    """(?i)(?:^|[^\d])(2160|1440|1080|720|576|540|480|360|240|144)p(?:[^\d]|$)""",
)

fun String.detectSourceQualities(): List<SourceQuality> {
    val qualities = mutableListOf<SourceQuality>()
    qualities += hlsSourceQualities()
    dashHeight.findAll(this).forEach { match ->
        match.groupValues.getOrNull(1)?.toIntOrNull()?.let { height ->
            qualities += SourceQuality(height = height)
        }
    }
    qualityHeight.findAll(this).forEach { match ->
        match.groupValues.getOrNull(1)?.toIntOrNull()?.let { height ->
            qualities += SourceQuality(height = height)
        }
    }
    return qualities.normalizedSourceQualities()
}

fun String.detectVideoHeight(): Int? = detectSourceQualities().firstNotNullOfOrNull(SourceQuality::height)

fun String.detectDownloadQualityHeight(): Int? {
    return DirectDownloadQualityHeightPattern.find(substringBefore('?').substringBefore('#'))
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
        .validVideoQualityHeight()
}

private val DirectDownloadQualityHeightPattern = Regex("""(?i)(?:^|[^\d])(\d{3,4})p(?:[^\d]|$)""")
