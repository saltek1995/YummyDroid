package me.yummydroid.app.data

import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

// QualitySelection
private const val MinVideoQualityHeight = 100
private const val MaxVideoQualityHeight = 4320

/** Auto uses the actual display, including nonstandard resolutions. Downloads have no display. */
fun PreferredQuality.playbackTargetHeight(screenHeightPx: Int?): Int? =
    height ?: screenHeightPx?.takeIf { it > 0 }

/** Some provider APIs accept only their fixed quality presets. Keep the route preference intact. */
internal fun PreferredQuality.providerQuality(screenHeightPx: Int?): PreferredQuality {
    if (this != PreferredQuality.Auto || playbackTargetHeight(screenHeightPx) == null) return this
    return PreferredQuality.entries.selectForPreferredQuality(
        this, height = PreferredQuality::height, screenHeightPx = screenHeightPx,
    ) ?: this
}

fun Int.qualityPreferenceScore(preferredQuality: PreferredQuality, screenHeightPx: Int? = null): Int {
    val height = coerceAtLeast(0)
    val preferredHeight = preferredQuality.playbackTargetHeight(screenHeightPx) ?: return height
    return when {
        height <= 0 -> 0
        height <= preferredHeight -> 1_000_000 + height
        else -> 500_000 - (height - preferredHeight).coerceAtLeast(0)
    }
}

fun <T> Iterable<T>.selectForPreferredQuality(
    preferredQuality: PreferredQuality,
    height: (T) -> Int?,
    bitrate: (T) -> Int = { 0 },
    priority: (T) -> Int = { 0 },
    screenHeightPx: Int? = null,
): T? {
    val preferredHeight = preferredQuality.playbackTargetHeight(screenHeightPx)
    return if (preferredHeight == null) {
        maxWithOrNull(
            compareBy<T> { height(it).validVideoQualityHeight() ?: 0 }
                .thenBy { bitrate(it).coerceAtLeast(0) }
                .thenBy { priority(it) },
        )
    } else {
        minWithOrNull(
            compareBy<T> { preferredQualityBucket(height(it), preferredHeight) }
                .thenBy { preferredQualityDistance(height(it), preferredHeight) }
                .thenByDescending { bitrate(it).coerceAtLeast(0) }
                .thenByDescending { priority(it) },
        )
    }
}

fun normalizedDownloadQualities(qualities: Collection<PreferredQuality>): List<PreferredQuality> {
    val concrete = qualities
        .filter { it.height != null }
        .distinctBy { it.height }
        .sortedByDescending { it.height ?: 0 }
    if (concrete.isNotEmpty()) return concrete
    return listOf(PreferredQuality.Auto)
}

fun Int?.validVideoQualityHeight(): Int? {
    return this?.takeIf { it in MinVideoQualityHeight..MaxVideoQualityHeight }
}

private fun preferredQualityBucket(height: Int?, preferredHeight: Int): Int {
    val safeHeight = height.validVideoQualityHeight() ?: return 2
    return if (safeHeight <= preferredHeight) 0 else 1
}

private fun preferredQualityDistance(height: Int?, preferredHeight: Int): Int {
    val safeHeight = height.validVideoQualityHeight() ?: return Int.MAX_VALUE
    return if (safeHeight <= preferredHeight) {
        preferredHeight - safeHeight
    } else {
        safeHeight - preferredHeight
    }
}

// VideoLabelNormalization
fun sourceProviderRank(player: String): Int {
    val normalized = player.cleanVideoSourceLabel().lowercase(Locale.ROOT)
    return when {
        "cvh" in normalized || "cdnvideohub" in normalized -> 0
        "aksor" in normalized || "askor" in normalized -> 1
        "kodik" in normalized -> 2
        normalized == "vk" || normalized == "\u0432\u043a" || "vkvideo" in normalized -> 3
        "alloha" in normalized -> 4
        "sibnet" in normalized -> 5
        normalized == "yummy" || normalized == "yummyplayer" || normalized == "yummy player" -> 6
        else -> 10
    }
}

fun String.cleanVideoSourceLabel(): String {
    var value = trim()
    knownVideoSourcePrefixes.forEach { prefix ->
        if (value.startsWith(prefix, ignoreCase = true)) value = value.substring(prefix.length).trim()
    }
    return value
}

fun String.isKnownPlayerLabel(): Boolean {
    val key = cleanVideoSourceLabel().normalizedVoiceKey()
    return key in knownVideoPlayerLabelKeys
}

fun String.normalizedVoiceKey(): String {
    return lowercase(Locale.ROOT)
        .replace('\u0451', '\u0435')
        .replace(RU_VOICE_PREFIX_KEY, "")
        .replace(RU_SUBTITLES_PREFIX_KEY, "")
        .replace(RU_PLAYER_PREFIX_KEY, "")
        .replace(voiceKeySeparatorRegex, "")
        .trim()
}

private const val RU_VOICE_PREFIX_LABEL = "\u041e\u0437\u0432\u0443\u0447\u043a\u0430"
private const val RU_SUBTITLES_PREFIX_LABEL = "\u0421\u0443\u0431\u0442\u0438\u0442\u0440\u044b"
private const val RU_PLAYER_PREFIX_LABEL = "\u041f\u043b\u0435\u0435\u0440"
private const val RU_VOICE_PREFIX_KEY = "\u043e\u0437\u0432\u0443\u0447\u043a\u0430"
private const val RU_SUBTITLES_PREFIX_KEY = "\u0441\u0443\u0431\u0442\u0438\u0442\u0440\u044b"
private const val RU_PLAYER_PREFIX_KEY = "\u043f\u043b\u0435\u0435\u0440"

private val knownVideoSourcePrefixes = listOf(
    RU_VOICE_PREFIX_LABEL,
    RU_SUBTITLES_PREFIX_LABEL,
    RU_PLAYER_PREFIX_LABEL,
    "Voice",
    "Dubbing",
    "Subtitles",
    "Player",
)

internal val whitespaceRegex = Regex("""\s+""")
private val voiceKeySeparatorRegex = Regex("""(?:[\s./|\u2022:_-]+|\u0432\u0452\u045e)""")

private val knownVideoPlayerLabelKeys = setOf(
    "yummy",
    "yummyplayer",
    "youtube",
    "rutube",
    "рутуб",
    "vk",
    "\u0432\u043a",
    "vkvideo",
    "alloha",
    "kodik",
    "cvh",
    "sibnet",
    "aksor",
    "hls",
    "mp4",
    "videocdn",
    "cdnvideohub",
    "videoframe",
    "aniboom",
)

// VideoModels
@Serializable
data class OfflineVideoFile(
    val playbackUrl: String,
    val mimeType: String? = null,
    val bytes: Long = 0L,
    val qualityTitle: String = "",
    val voiceTitle: String = "",
    val player: String = "",
    val createdAtMs: Long = 0L,
)

@Serializable
data class SourceQuality(
    val height: Int? = null,
    val bitrate: Int = 0,
) {
    val title: String
        get() = height.validVideoQualityHeight()?.let { "${it}p" }.orEmpty()
}

private val OfflineQualityHeightPattern = Regex("""(\d{3,4})p""", RegexOption.IGNORE_CASE)

fun OfflineVideoFile.qualityHeight(): Int {
    return OfflineQualityHeightPattern.find(qualityTitle)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
        ?: 0
}

fun Iterable<OfflineVideoFile>.sortedOfflineFiles(): List<OfflineVideoFile> {
    return sortedWith(
        compareByDescending<OfflineVideoFile> { it.qualityHeight() }
            .thenBy { it.qualityTitle },
    )
}

fun Iterable<OfflineVideoFile>.playableOfflineFilesByQuality(): List<OfflineVideoFile> {
    return playableOfflineFiles()
        .sortedOfflineFiles()
}

fun Iterable<OfflineVideoFile>.playableOfflineFiles(): List<OfflineVideoFile> {
    return filter { it.playbackUrl.isNotBlank() }
}

fun Iterable<OfflineVideoFile>.uniquePlayableOfflineFiles(): List<OfflineVideoFile> {
    return playableOfflineFiles()
        .distinctBy { it.playbackUrl }
}

fun Iterable<OfflineVideoFile>.uniquePlayableOfflineFilesByQuality(): List<OfflineVideoFile> {
    return uniquePlayableOfflineFiles()
        .sortedOfflineFiles()
}

// A long title repeats a handful of source labels thousands of times. Share
// only derived labels, never video URLs, episode objects or account state.
private class SourceLabels(player: String, dubbing: String) {
    val group = "$player|$dubbing"
    val title = listOf(player.cleanVideoLabel("Player"), dubbing.cleanVideoLabel("Voice"))
        .filter { it.isNotBlank() }.joinToString(" \u2022 ")
    val subscriptionVoice = dubbing.subscriptionVoiceKey()
    val subscriptionTitle = dubbing.subscriptionVoiceTitle()
    // A studio can supply both a dub and subtitles for the same player and episode.
    private val subtitles = dubbing.isSubtitleLabel()
    val voice = if (subtitles) subscriptionTitle else dubbing.cleanVideoSourceLabel().takeUnless { it.isKnownPlayerLabel() }.orEmpty()
    val key = if (subtitles) subscriptionVoice else voice.normalizedVoiceKey()
    val rank = sourceProviderRank(player)
    val youtube = player.cleanVideoSourceLabel().equals("YouTube", ignoreCase = true)
    val rutube = player.cleanVideoSourceLabel().lowercase(Locale.ROOT) in setOf("rutube", "рутуб")
    val source = listOf(player.cleanVideoSourceLabel(), key).joinToString("|").normalizedVoiceKey()
}

private object SourceLabelCache {
    private val entries = object : LinkedHashMap<Pair<String, String>, SourceLabels>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, SourceLabels>?) =
            size > 64
    }

    @Synchronized
    fun labels(player: String, dubbing: String): SourceLabels =
        entries.getOrPut(player to dubbing) { SourceLabels(player, dubbing) }
}

@Serializable
data class VideoVariant(
    val id: Long,
    val animeId: Long,
    val player: String,
    val playerId: Long = 0L,
    val dubbing: String,
    val episode: String,
    val url: String,
    val index: Int,
    val durationSeconds: Int?,
    val views: Long,
    val skipSegments: List<VideoSkipSegment> = emptyList(),
    val previewUrl: String = "",
    val localPlaybackUrl: String = "",
    val localMimeType: String? = null,
    val localBytes: Long = 0L,
    val localFiles: List<OfflineVideoFile> = emptyList(),
    val sourceQualities: List<SourceQuality> = emptyList(),
    val subscribed: Boolean = false,
) {
    @Transient private val labels = SourceLabelCache.labels(player, dubbing)
    val groupKey: String = labels.group
    val groupTitle: String = labels.title
    @Transient val externalVideoService: String? = when {
        isOfflineAvailable -> null
        labels.youtube -> "YouTube"
        labels.rutube -> "RUTUBE"
        url.isYouTubeUrl() -> "YouTube"
        url.isRutubeUrl() -> "RUTUBE"
        else -> null
    }
    val isExternalVideo: Boolean get() = externalVideoService != null
    val isExternalYouTube: Boolean get() = externalVideoService == "YouTube"
    val providerRank: Int get() = labels.rank
    internal val voiceKey: String get() = labels.key
    internal val voiceTitle: String get() = labels.voice
    internal val sourceKey: String get() = labels.source
    val subscriptionVoiceKey: String get() = labels.subscriptionVoice
    val subscriptionVoiceTitle: String get() = labels.subscriptionTitle
    val subscriptionSourceKey: Pair<String, String>
        get() = (if (playerId > 0) "id:$playerId" else matchingPlayerKey) to subscriptionVoiceKey
    @Transient internal val episodeKey = episode.normalizedEpisodeKey()
        ?: index.takeIf { it > 0 }?.let { "index:$it" } ?: "video:$id"
    @Transient internal val episodeOrder = episode.trim().replace(',', '.').toDoubleOrNull()
        ?: index.takeIf { it > 0 }?.toDouble()

    val episodeTitle: String
        get() = episodeTitle("Episode")

    fun episodeTitle(episodeWord: String, fallback: String = episodeWord): String {
        return episode.takeIf { it.isNotBlank() }?.let { "$episodeWord $it" } ?: fallback
    }

    val isOfflineAvailable: Boolean
        get() = localPlaybackUrl.isNotBlank() || localFiles.any { it.playbackUrl.isNotBlank() }

    val offlineFiles: List<OfflineVideoFile>
        get() = localFiles.playableOfflineFiles().ifEmpty(::legacyOfflineFiles)

    private fun legacyOfflineFiles(): List<OfflineVideoFile> {
        if (localPlaybackUrl.isBlank()) return emptyList()
        return listOf(
            OfflineVideoFile(
                playbackUrl = localPlaybackUrl,
                mimeType = localMimeType,
                bytes = localBytes,
                qualityTitle = "",
                voiceTitle = dubbing.cleanVideoLabel("Voice")
                    .ifBlank { player.cleanVideoLabel("Player") },
                player = player,
            ),
        )
    }
}

private fun String.cleanVideoLabel(prefix: String): String {
    return trim().removePrefix(prefix).trim()
}

// VideoSkipModels
@Serializable
enum class VideoSkipKind(
    val title: String,
) {
    Opening("opening"),
    Ending("ending"),
}

@Serializable
data class VideoSkipSegment(
    val kind: VideoSkipKind,
    val startMs: Long,
    val endMs: Long,
) {
    val key: String = "${kind.name}:$startMs:$endMs"

    fun isActive(positionMs: Long): Boolean {
        return startMs >= 0L && endMs > startMs && positionMs in startMs until endMs
    }
}

fun List<VideoSkipSegment>.normalizedSkipSegments(): List<VideoSkipSegment> {
    return asSequence()
        .filter { it.startMs >= 0L && it.endMs > it.startMs }
        .distinctBy { segment -> segment.key }
        .sortedWith(
            compareBy<VideoSkipSegment> { it.startMs }
                .thenBy { it.endMs }
                .thenBy { it.kind.ordinal },
        )
        .toList()
}

// VideoVariantMatching
val VideoVariant.matchingVoiceTitle: String
    get() = matchingDubbingTitle.ifBlank { "Voice" }

val VideoVariant.matchingDisplayVoiceTitle: String
    get() = matchingDubbingTitle
        .ifBlank { player.cleanVideoSourceLabel() }
        .ifBlank { matchingVoiceTitle }

val VideoVariant.matchingDubbingTitle: String
    get() = voiceTitle

val VideoVariant.matchingVoiceKey: String
    get() = voiceKey

val VideoVariant.matchingSourceKey: String
    get() = sourceKey

val VideoVariant.matchingEpisodeKey: String
    get() = episodeKey

val VideoVariant.matchingPlayerKey: String
    get() = player.cleanVideoSourceLabel().normalizedVoiceKey()

fun VideoVariant.isSameEpisodeAs(other: VideoVariant): Boolean {
    return matchingEpisodeKey == other.matchingEpisodeKey
}

fun VideoVariant.hasSameVoiceAs(other: VideoVariant): Boolean {
    return matchingVoiceKey == other.matchingVoiceKey
}

fun VideoVariant.isSameSubscriptionTargetAs(other: VideoVariant): Boolean {
    if (animeId != other.animeId || subscriptionVoiceKey != other.subscriptionVoiceKey) return false
    return if (playerId > 0L && other.playerId > 0L) playerId == other.playerId else matchingPlayerKey == other.matchingPlayerKey
}

fun VideoVariant.episodeOrderValue(): Double? = episodeOrder

private fun String.normalizedEpisodeKey(): String? {
    val raw = trim()
    if (raw.isBlank()) return null
    if (raw.all { it in '0'..'9' }) return raw.trimStart('0').ifEmpty { "0" }
    val numericTokens = episodeNumberRegex.findAll(raw)
        .map { it.groupValues.getOrNull(1).orEmpty().normalizedEpisodeNumber() }
        .filter { it.isNotBlank() }
        .distinct()
        .toList()
    if (numericTokens.size == 1) {
        val number = numericTokens.single()
        return when (explicitEpisodeMetadata(raw)?.kind) {
            EpisodeKind.Special -> "special:$number"
            EpisodeKind.Ova -> "ova:$number"
            EpisodeKind.Oad -> "oad:$number"
            EpisodeKind.Ona -> "ona:$number"
            EpisodeKind.Filler, EpisodeKind.Recap, null -> number
        }
    }
    return raw
        .lowercase(Locale.ROOT)
        .replace('\u0451', '\u0435')
        .replace(whitespaceRegex, " ")
        .trim()
        .takeIf { it.isNotBlank() }
}

private fun String.normalizedEpisodeNumber(): String {
    val normalized = replace(',', '.')
    if (!normalized.contains('.')) return normalized.trimStart('0').ifBlank { "0" }
    val compact = normalized
        .trimEnd('0')
        .trimEnd('.')
    return compact.trimStart('0').ifBlank { "0" }
}

private val episodeNumberRegex = Regex("""(?<!\d)(\d+(?:[.,]\d+)?)(?!\d)""")
