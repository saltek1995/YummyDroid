package me.yummydroid.app

import java.util.Locale
import me.yummydroid.app.data.*

val VideoVariant.sourceProviderKey: String
    get() = joinSourceKey(
        player.cleanVideoSourceLabel().lowercase(Locale.ROOT),
        url.sourceProviderFingerprint(),
    )

val VideoVariant.playbackSourceKey: String
    get() = joinSourceKey(
        animeId.toString(),
        matchingEpisodeKey,
        matchingVoiceKey,
        sourceSelectionKey,
        id.takeIf { it > 0L }?.let { "id:$it" }
            ?: url.sourcePlaybackFingerprint().takeIf { it.isNotBlank() }
            ?: index.takeIf { it > 0 }?.let { "index:$it" }
            ?: "unknown",
    )

val VideoVariant.sourceSelectionKey: String
    get() = if (isOfflineAvailable) "local" else sourceProviderKey.takeIf { it.isNotBlank() }
        ?: playerId.takeIf { it > 0L }?.let { "player-id:$it" }
        ?: player.cleanVideoSourceLabel()
            .lowercase(Locale.ROOT)
            .replace(SourceSelectionWhitespacePattern, " ")
            .trim()
            .takeIf { it.isNotBlank() }
        ?: id.takeIf { it > 0L }?.let { "id:$it" }
        ?: url.sourcePlaybackFingerprint().takeIf { it.isNotBlank() }
        ?: index.takeIf { it > 0 }?.let { "index:$it" }
        ?: ""

fun VideoVariant.matchesSourceSelectionKey(key: String?): Boolean {
    val selected = key?.takeIf { it.isNotBlank() } ?: return false
    if (isOfflineAvailable) return selected == sourceSelectionKey || selected == playbackSourceKey
    return sourceSelectionKey == selected || sourceProviderKey == selected || playbackSourceKey == selected
}

fun VideoVariant.hasSamePlaybackSourceAs(other: VideoVariant): Boolean {
    if (!hasSamePlaybackContextAs(other)) return false
    if (isOfflineAvailable || other.isOfflineAvailable) return isOfflineAvailable && other.isOfflineAvailable
    compareKnownProviderWith(other)?.let { return it }
    if (hasSamePositiveVideoIdAs(other)) return true
    return playbackSourceKey == other.playbackSourceKey
}

/** An authoritative player can serve some episodes directly and others through an embed. */
fun VideoVariant.hasSamePlaybackProviderAs(other: VideoVariant): Boolean {
    if (animeId != other.animeId || matchingPlayerKey != other.matchingPlayerKey) return false
    if (playerId > 0L && other.playerId > 0L) return playerId == other.playerId
    if (isOfflineAvailable || other.isOfflineAvailable) return true
    return url.episodeProviderPath() == other.url.episodeProviderPath()
}

fun VideoVariant.hasSameEpisodeProviderAs(other: VideoVariant): Boolean =
    hasSameVoiceAs(other) && hasSamePlaybackProviderAs(other)

private fun String.episodeProviderPath(): String {
    val value = trim().lowercase(Locale.ROOT)
    val host = SourceFingerprintHostPattern.find(value)?.groupValues?.get(1).orEmpty()
    val folder = SourceFingerprintPathPattern.find(value)?.groupValues?.get(1)?.substringBefore('/', "").orEmpty()
    return "$host/$folder"
}

fun VideoVariant.hasSamePlaybackContextAs(other: VideoVariant): Boolean {
    return animeId == other.animeId && isSameEpisodeAs(other) && hasSameVoiceAs(other)
}

private fun VideoVariant.compareKnownProviderWith(other: VideoVariant): Boolean? {
    val leftProviderKey = sourceProviderKey
    val rightProviderKey = other.sourceProviderKey
    if (leftProviderKey.isBlank() || rightProviderKey.isBlank()) return null
    return leftProviderKey == rightProviderKey
}

private fun VideoVariant.hasSamePositiveVideoIdAs(other: VideoVariant): Boolean {
    return id > 0L && other.id > 0L && id == other.id
}
fun String.sourceProviderFingerprint(): String {
    val value = trim().lowercase(Locale.ROOT)
    val host = SourceFingerprintHostPattern.find(value)?.groupValues?.getOrNull(1).orEmpty()
    val path = SourceFingerprintPathPattern.find(value)?.groupValues?.getOrNull(1)
        ?.substringBefore('/')
        .orEmpty()
    return joinSourceKey(host, path, delimiter = "/")
}

fun String.sourcePlaybackFingerprint(): String {
    return trim()
        .substringBefore('#')
        .lowercase(Locale.ROOT)
}
private fun joinSourceKey(
    vararg parts: String?,
    delimiter: String = "|",
): String {
    return parts.asSequence()
        .filterNotNull()
        .filter(String::isNotBlank)
        .joinToString(delimiter)
}

private val SourceFingerprintHostPattern = Regex("""^https?://([^/?#]+)""")
private val SourceFingerprintPathPattern = Regex("""^https?://[^/]+/([^?#]+)""")
private val SourceSelectionWhitespacePattern = Regex("""\s+""")
