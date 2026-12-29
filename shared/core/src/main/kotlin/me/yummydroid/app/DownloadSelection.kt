package me.yummydroid.app

import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.formatEpisodeRanges
import me.yummydroid.app.data.isWholeNumber
import me.yummydroid.app.data.mergeEpisodeRanges
import me.yummydroid.app.data.subtractEpisodeRanges

data class DownloadEpisodeSelection(
    val ranges: List<IntRange> = emptyList(),
) {
    val isRestricted: Boolean
        get() = ranges.isNotEmpty()

    fun allows(order: Double?): Boolean {
        if (!isRestricted) return true
        val episodeNumber = order
            ?.takeIf(::isWholeNumber)
            ?.toInt()
            ?: return false
        return ranges.any { range -> episodeNumber in range }
    }
}

data class DownloadEpisodeSelectionParseResult(
    val selection: DownloadEpisodeSelection,
    val error: DownloadEpisodeSelectionError? = null,
)

sealed interface DownloadEpisodeSelectionError {
    data class InvalidEpisodeNumber(val token: String) : DownloadEpisodeSelectionError
    data class InvalidEpisodeRange(val token: String) : DownloadEpisodeSelectionError
    data class MissingEpisodes(val ranges: String) : DownloadEpisodeSelectionError
}

// DownloadEpisodeSelectionParser
private val DownloadEpisodeRangeSeparator = Regex("""\s*-\s*""")

private sealed interface ParsedDownloadEpisodeRange {
    data class Valid(val range: IntRange) : ParsedDownloadEpisodeRange
    data class Invalid(val error: DownloadEpisodeSelectionError) : ParsedDownloadEpisodeRange
}

fun parseDownloadEpisodeSelection(input: String): DownloadEpisodeSelectionParseResult =
    parseDownloadEpisodeSelection(input, requireExplicitNumbers = false)

// An empty range means all episodes in a plan. With explicit checkboxes a blank
// entry cannot silently turn a partly typed list into a valid download.
fun parseDownloadEpisodeSelection(
    input: String,
    requireExplicitNumbers: Boolean,
): DownloadEpisodeSelectionParseResult {
    val normalizedInput = input
        .trim()
        .replace('\u2013', '-')
        .replace('\u2014', '-')
    if (!requireExplicitNumbers && normalizedInput.isBlank()) {
        return DownloadEpisodeSelectionParseResult(DownloadEpisodeSelection())
    }

    val ranges = mutableListOf<IntRange>()
    val tokens = normalizedInput
        .split(',', ';')
        .asSequence()
        .map { it.trim() }
        .filter { requireExplicitNumbers || it.isNotBlank() }
    tokens.forEach { token ->
        when (val parsed = parseDownloadEpisodeRange(token, requireExplicitNumbers)) {
            is ParsedDownloadEpisodeRange.Valid -> ranges += parsed.range
            is ParsedDownloadEpisodeRange.Invalid -> {
                return DownloadEpisodeSelectionParseResult(
                    selection = DownloadEpisodeSelection(ranges),
                    error = parsed.error,
                )
            }
        }
    }

    return DownloadEpisodeSelectionParseResult(DownloadEpisodeSelection(ranges.mergeEpisodeRanges()))
}

private fun parseDownloadEpisodeRange(token: String, requireExplicitNumbers: Boolean): ParsedDownloadEpisodeRange {
    val bounds = token.split(DownloadEpisodeRangeSeparator)
    if (bounds.size == 1) {
        val value = bounds.single().toDownloadEpisodeNumberOrNull(requireExplicitNumbers)
            ?: return ParsedDownloadEpisodeRange.Invalid(
                DownloadEpisodeSelectionError.InvalidEpisodeNumber(token),
            )
        return ParsedDownloadEpisodeRange.Valid(value..value)
    }
    if (bounds.size != 2) {
        return ParsedDownloadEpisodeRange.Invalid(DownloadEpisodeSelectionError.InvalidEpisodeRange(token))
    }
    val start = bounds[0].toDownloadEpisodeNumberOrNull(requireExplicitNumbers)
    val end = bounds[1].toDownloadEpisodeNumberOrNull(requireExplicitNumbers)
    return if (start != null && end != null && start <= end) {
        ParsedDownloadEpisodeRange.Valid(start..end)
    } else {
        ParsedDownloadEpisodeRange.Invalid(DownloadEpisodeSelectionError.InvalidEpisodeRange(token))
    }
}

fun validateDownloadEpisodeSelection(
    input: String,
    availableRanges: List<IntRange>,
): DownloadEpisodeSelectionParseResult {
    val parsed = parseDownloadEpisodeSelection(input)
    if (parsed.error != null || !parsed.selection.isRestricted || availableRanges.isEmpty()) {
        return parsed
    }
    val missingRanges = parsed.selection.ranges
        .flatMap { selectedRange -> selectedRange.subtractEpisodeRanges(availableRanges) }
        .mergeEpisodeRanges()
    if (missingRanges.isEmpty()) return parsed
    return parsed.copy(
        error = DownloadEpisodeSelectionError.MissingEpisodes(
            ranges = missingRanges.formatEpisodeRanges(limit = 6),
        ),
    )
}

private fun String.toDownloadEpisodeNumberOrNull(requireExplicitNumbers: Boolean): Int? {
    if (requireExplicitNumbers && any { it !in '0'..'9' }) return null
    return trim()
        .toIntOrNull()
        ?.takeIf { it >= 0 }
}

fun downloadPlanSelectedVideos(
    videos: List<VideoVariant>,
    selectedVoices: Set<String>,
    sourcesByVoice: Map<String, Set<String>>,
    episodesByVoice: Map<String, DownloadEpisodeSelection> = emptyMap(),
): List<VideoVariant> = videos.filter { video ->
    video.downloadPlanVoiceKey in selectedVoices &&
        video.downloadSourceKey in sourcesByVoice[video.downloadPlanVoiceKey].orEmpty() &&
        episodesByVoice[video.downloadPlanVoiceKey]?.allows(video.episodeOrderValue()) != false
}
