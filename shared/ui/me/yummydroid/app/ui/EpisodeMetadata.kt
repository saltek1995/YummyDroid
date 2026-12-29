package me.yummydroid.app.ui

import java.util.Locale
import me.yummydroid.app.data.EpisodeLabels

internal enum class EpisodeKind { Filler, Recap, Special, Ova, Oad, Ona }

internal data class EpisodeMetadata(val kind: EpisodeKind, val number: String?)

private const val EpisodeOrdinal = """[№#]?\s*([0-9]+(?:[.,][0-9]+)?)"""
private const val EpisodeSeparator = """\s*[-:–—]?\s*"""
private val numberedFirst = Regex("""$EpisodeOrdinal$EpisodeSeparator([^0-9]+)""")
private val numberedLast = Regex("""([^0-9]+?)$EpisodeSeparator$EpisodeOrdinal""")

internal fun numericEpisode(episode: String): Int? = episode.trim()
    .takeIf { it.length in 1..10 && it.all { digit -> digit in '0'..'9' } }
    ?.toIntOrNull()?.takeIf { it > 0 }

// Only exact, positive whole numbers can use external labels. Never match by list position.
// The original episode remains the identity for playback, downloads and history.
internal fun episodeMetadata(episode: String, labels: EpisodeLabels? = null): EpisodeMetadata? {
    if (episode.length > 64) return null
    if (episode.none(Char::isLetter)) {
        if (labels == null) return null
        val number = numericEpisode(episode) ?: return null
        val kind = when (number) {
            in labels.recaps -> EpisodeKind.Recap
            in labels.fillers -> EpisodeKind.Filler
            else -> return null
        }
        return EpisodeMetadata(kind, episode.trim())
    }
    val value = episode.unwrapEpisodeLabel()
    val first = numberedFirst.matchEntire(value)
    val last = if (first == null) numberedLast.matchEntire(value) else null
    val label = first?.groupValues?.get(2) ?: last?.groupValues?.get(1) ?: value
    val kind = when (label.unwrapEpisodeLabel().lowercase(Locale.ROOT)) {
        "filler", "филлер", "філер", "філлер" -> EpisodeKind.Filler
        "recap", "рекап", "рікап" -> EpisodeKind.Recap
        "special", "special episode", "спешл", "спецвыпуск", "спецвипуск", "спецсерия", "спецсерія",
        "специальный выпуск", "спеціальний випуск" -> EpisodeKind.Special
        "ova" -> EpisodeKind.Ova
        "oad" -> EpisodeKind.Oad
        "ona" -> EpisodeKind.Ona
        else -> return null
    }
    return EpisodeMetadata(kind, first?.groupValues?.get(1) ?: last?.groupValues?.get(2))
}

private fun String.unwrapEpisodeLabel(): String =
    trim().removeSurrounding("(", ")").removeSurrounding("[", "]").trim()
