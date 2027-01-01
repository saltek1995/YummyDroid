package me.yummydroid.app.data

import java.util.Locale

enum class EpisodeKind { Filler, Recap, Special, Ova, Oad, Ona }

data class EpisodeMetadata(val kind: EpisodeKind, val number: String?)

private const val EpisodeOrdinal = """[№#]?\s*([0-9]+(?:[.,][0-9]+)?)"""
private const val EpisodeSeparator = """\s*[-:–—]?\s*"""
private val numberedFirst = Regex("""$EpisodeOrdinal$EpisodeSeparator([^0-9]+)""")
private val numberedLast = Regex("""([^0-9]+?)$EpisodeSeparator$EpisodeOrdinal""")

/** Only whole labels qualify. An episode title mentioning a special is not itself a special. */
fun explicitEpisodeMetadata(episode: String): EpisodeMetadata? {
    if (episode.length > 64 || episode.none(Char::isLetter)) return null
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
