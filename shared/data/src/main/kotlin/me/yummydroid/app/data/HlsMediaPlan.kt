package me.yummydroid.app.data

import java.io.IOException

// DownloadFileTypes
fun String.fileExtensionForDownload(): String {
    val path = substringBefore('?').substringBefore('#').lowercase()
    return when {
        path.endsWith(".m3u8") -> "m3u8"
        path.endsWith(".mpd") -> "mpd"
        path.endsWith(".m4s") -> "m4s"
        path.endsWith(".ts") -> "ts"
        path.endsWith(".mp4") -> "mp4"
        path.endsWith(".mkv") -> "mkv"
        path.endsWith(".webm") -> "webm"
        else -> "mp4"
    }
}

// HlsOfflineMedia
data class HlsSingleFilePlan(
    val mediaSequence: Long,
    val initUrl: String?,
    val outputExtension: String,
    val variantBandwidth: Int,
    val segments: List<HlsMediaSegment>,
    val initRange: LongRange? = null,
) {
    /** A matching timeline permits byte verification, never reuse on its own. */
    internal fun renewalTimeline(): String? {
        if (initUrl == null || mediaSequence < 0 || outputExtension != "mp4" ||
            segments.any { it.encryption != null || !it.durationSeconds.isFinite() || it.durationSeconds <= 0 }
        ) return null
        return buildString {
            append(mediaSequence).append('|').append(variantBandwidth).append('|').append(initRange)
            for (segment in segments) append('|').append(segment.durationSeconds).append('@').append(segment.byteRange)
        }.checkpointSignature()
    }

    fun signature(): String {
        return buildString {
            append(mediaSequence)
            append('|').append(initUrl.orEmpty())
            initRange?.let { append('@').append(it) }
            append('|').append(outputExtension)
            append('|').append(variantBandwidth)
            segments.forEach { segment ->
                append('|').append(segment.url)
                append('@').append(segment.durationSeconds)
                append('@').append(segment.encryption?.method.orEmpty())
                append('@').append(segment.encryption?.keyUrl.orEmpty())
                append('@').append(segment.encryption?.iv?.joinToString(",").orEmpty())
                segment.byteRange?.let { append('@').append(it) }
            }
        }.checkpointSignature()
    }
}

// Hash once per plan, keeping signed URLs out of subsequent per-segment checkpoints.
fun String.checkpointSignature(): String = "sha256:" + sha256Hex()

data class HlsMediaSegment(
    val url: String,
    val encryption: HlsEncryption?,
    val durationSeconds: Double,
    val byteRange: LongRange? = null,
)

data class HlsEncryption(
    val method: String,
    val keyUrl: String?,
    val iv: ByteArray?,
)

fun Long.toAesIv(): ByteArray {
    val result = ByteArray(16)
    var value = this
    for (index in 15 downTo 8) {
        result[index] = (value and 0xff).toByte()
        value = value ushr 8
    }
    return result
}

fun String.completeHlsDownloadPlan(baseUrl: String, variantBandwidth: Int): HlsSingleFilePlan {
    val lines = removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty)
    if (lines.firstOrNull() != "#EXTM3U" || lines.lastOrNull { !it.startsWith('#') || it.startsWith("#EXT") } != "#EXT-X-ENDLIST" ||
        lines.any { it == "#EXT-X-DISCONTINUITY" || it.startsWith("#EXT-X-STREAM-INF:") || it.startsWith("#EXT-X-GAP") }
    ) throw IOException("Incomplete or discontinuous HLS media playlist")
    return removePrefix("\uFEFF").toHlsSingleFilePlan(baseUrl, variantBandwidth)
}

fun String.toHlsSingleFilePlan(baseUrl: String, variantBandwidth: Int): HlsSingleFilePlan {
    val builder = HlsSingleFilePlanBuilder(baseUrl, variantBandwidth)
    lineSequence().forEach(builder::consume)
    return builder.build()
}

private class HlsSingleFilePlanBuilder(
    private val baseUrl: String,
    private val variantBandwidth: Int,
) {
    private val segments = mutableListOf<HlsMediaSegment>()
    private var encryption: HlsEncryption? = null
    private var initUrl: String? = null
    private var initRange: LongRange? = null
    private var pendingRange: String? = null
    private var mediaSequence = 0L
    private var nextSegmentDuration = 0.0

    fun consume(rawLine: String) {
        val line = rawLine.trim()
        when {
            line.startsWith("#EXT-X-MEDIA-SEQUENCE", ignoreCase = true) -> updateMediaSequence(line)
            line.startsWith("#EXT-X-KEY", ignoreCase = true) -> encryption = line.toHlsEncryption(baseUrl)
            line.startsWith("#EXT-X-MAP", ignoreCase = true) -> updateInitUrl(line)
            line.startsWith("#EXT-X-BYTERANGE", ignoreCase = true) -> updatePendingRange(line)
            line.startsWith("#EXTINF", ignoreCase = true) -> updateSegmentDuration(line)
            line.isBlank() || line.startsWith("#") -> Unit
            else -> appendSegment(line)
        }
    }

    fun build(): HlsSingleFilePlan {
        if (pendingRange != null) throw IOException("HLS byte range without a segment")
        return HlsSingleFilePlan(
            mediaSequence = mediaSequence,
            initUrl = initUrl,
            initRange = initRange,
            outputExtension = outputExtension(),
            variantBandwidth = variantBandwidth,
            segments = segments,
        )
    }

    private fun updateMediaSequence(line: String) {
        mediaSequence = line.substringAfter(':', "").trim().toLongOrNull() ?: 0L
    }

    private fun updatePendingRange(line: String) {
        if (pendingRange != null) throw IOException("Duplicate HLS byte range")
        pendingRange = line.substringAfter(':', "").trim()
    }

    private fun updateInitUrl(line: String) {
        val url = line.hlsAttribute("URI")?.resolveUrlAgainst(baseUrl)
            ?: throw IOException("Missing HLS initialization URL")
        val range = line.hlsAttribute("BYTERANGE")?.let { parseRange(it, url) }
        if (segments.isNotEmpty() && (url != initUrl || range != initRange)) {
            throw IOException("Changing HLS initialization sections cannot be joined into one file")
        }
        initUrl = url
        initRange = range
    }

    private fun parseRange(value: String, url: String): LongRange {
        val length = value.substringBefore('@').toLongOrNull()
        val start = if ('@' in value) {
            value.substringAfter('@').toLongOrNull()
        } else {
            segments.lastOrNull()?.takeIf { it.url == url }?.byteRange?.last?.plus(1L)
        }
        if (length == null || length !in 1L..Int.MAX_VALUE.toLong() ||
            start == null || start < 0 || start > Long.MAX_VALUE - (length - 1)
        ) throw IOException("Invalid HLS byte range")
        return start..(start + (length - 1))
    }

    private fun updateSegmentDuration(line: String) {
        nextSegmentDuration = line.substringAfter(':', "")
            .substringBefore(',')
            .trim()
            .toDoubleOrNull()
            ?: 0.0
    }

    private fun appendSegment(line: String) {
        val url = line.resolveUrlAgainst(baseUrl)
        segments += HlsMediaSegment(
            url = url,
            encryption = encryption,
            durationSeconds = nextSegmentDuration,
            byteRange = pendingRange?.let { parseRange(it, url) },
        )
        pendingRange = null
        nextSegmentDuration = 0.0
    }

    private fun outputExtension(): String = when {
        initUrl != null -> "mp4"
        segments.any { it.url.fileExtensionForDownload() in setOf("m4s", "mp4") } -> "mp4"
        else -> "ts"
    }
}

internal fun String.toHlsEncryption(baseUrl: String): HlsEncryption? {
    val method = hlsAttribute("METHOD").orEmpty()
    if (method.equals("NONE", ignoreCase = true)) return null
    val keyUrl = hlsAttribute("URI")?.let { it.resolveUrlAgainst(baseUrl) }
    return HlsEncryption(
        method = method,
        keyUrl = keyUrl,
        iv = hlsAttribute("IV")?.hexToBytes(),
    )
}

internal fun String.hexToBytes(): ByteArray? {
    val clean = removePrefix("0x").removePrefix("0X").trim()
    if (clean.length % 2 != 0) return null
    return runCatching {
        ByteArray(clean.length / 2) { index ->
            clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }.getOrNull()
}

fun String.hlsAttribute(name: String): String? {
    val pattern = Regex("""(?i)(?:^|[:,])\s*$name=(?:"([^"]*)"|([^,]*))""")
    val match = pattern.find(this) ?: return null
    return match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
        ?: match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
}
