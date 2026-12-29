package me.yummydroid.app.data

import java.io.IOException
import kotlin.io.encoding.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// CvhVideoSelection
internal fun buildCvhVoiceCandidates(
    iframeUrl: HttpUrl,
    video: VideoVariant,
): List<String> {
    val iframeVoices = listOf(
        "dubbing_code",
        "priority-voice",
        "translation",
        "voice",
        "voiceStudio",
        "voice_studio",
        "dubbing",
    ).mapNotNull(iframeUrl::queryParameter)

    return (iframeVoices + video.dubbing + video.groupTitle)
        .map { it.trim() }
        .filter { it.isNotBlank() && it.cvhVoiceAliases().isNotEmpty() }
        .distinctBy { it.cvhVoiceIdentity() }
}

internal fun List<CvhItemDto>.selectCvhItem(
    season: Int?,
    episode: Int,
    priorityVoices: List<String>,
): CvhItemDto? {
    val seasonItems = filter { item ->
        season == null || (item.season ?: 1) == season
    }
    val episodeItems = seasonItems.filter { item ->
        cvhPlaylistItemMatchesEpisode(
            requestedSeason = season,
            requestedEpisode = episode,
            itemSeason = item.season,
            itemEpisode = item.episode,
        )
    }
    if (episodeItems.isEmpty()) {
        val fallbackEpisode = cvhFallbackEpisodeForMissingRequestedEpisode(
            requestedEpisode = episode,
            availableEpisodes = seasonItems.map { it.episode },
        ) ?: return null
        return seasonItems
            .filter { item -> (item.episode ?: 1) == fallbackEpisode }
            .selectCvhItemForVoice(priorityVoices)
    }

    return episodeItems.selectCvhItemForVoice(priorityVoices)
}

private fun List<CvhItemDto>.selectCvhItemForVoice(
    priorityVoices: List<String>,
): CvhItemDto? {
    val requestedAliases = priorityVoices
        .flatMap { it.cvhVoiceAliases() }
        .toSet()
    if (requestedAliases.isNotEmpty()) {
        firstOrNull { item ->
            item.cvhVoiceAliases().any { it in requestedAliases }
        }?.let { return it }

        firstOrNull { item ->
            item.cvhVoiceAliases().any { itemAlias ->
                requestedAliases.any { requestedAlias ->
                    itemAlias.isMeaningfulCvhAliasMatch(requestedAlias)
                }
            }
        }?.let { return it }

        if (priorityVoices.any { it.isSubtitleCvhVoice() }) {
            firstOrNull { item ->
                item.voiceType.orEmpty().isSubtitleCvhVoice() ||
                    item.voiceStudio.orEmpty().isSubtitleCvhVoice()
            }?.let { return it }
        }

        return null
    }

    return firstOrNull { !it.voiceStudio.isNullOrBlank() }
        ?: firstOrNull()
}

private fun CvhItemDto.cvhVoiceAliases(): Set<String> {
    return buildSet {
        voiceStudio?.cvhVoiceAliases()?.let(::addAll)
        voiceType?.cvhVoiceAliases()?.let(::addAll)
        if (!voiceStudio.isNullOrBlank() && !voiceType.isNullOrBlank()) {
            addAll("${voiceStudio.orEmpty()} ${voiceType.orEmpty()}".cvhVoiceAliases())
        }
    }
}

private fun String.cvhVoiceAliases(): Set<String> {
    val identity = cvhVoiceIdentity()
    if (identity.isBlank()) return emptySet()
    return buildSet {
        add(identity)
        if (identity.endsWith("tv") && identity.length > 4) {
            add(identity.removeSuffix("tv"))
        }
    }
}

private fun String.cvhVoiceIdentity(): String {
    return trim()
        .lowercase()
        .replace('\u0451', '\u0435')
        .replace(CVH_RU_VOICE_PREFIX_KEY, "")
        .replace(CVH_RU_PLAYER_PREFIX_KEY, "")
        .replace(CVH_RU_SUBTITLES_PREFIX_KEY, "")
        .replace("subtitle", "")
        .replace("subtitles", "")
        .replace("subs", "")
        .replace("voice", "")
        .replace("dubbing", "")
        .replace("dub", "")
        .replace(CvhVoiceIdentitySeparatorPattern, "")
        .trim()
}

private val CvhVoiceIdentitySeparatorPattern = Regex("[\\s./|\\u2022\\u0432\\u0402\\u045E:_+&\\-]+")

private fun String.isSubtitleCvhVoice(): Boolean {
    val value = lowercase().replace('\u0451', '\u0435')
    return CVH_RU_SUBTITLE_STEM_KEY in value || "subtitle" in value
}

private fun String.isMeaningfulCvhAliasMatch(other: String): Boolean {
    if (length < 4 || other.length < 4) return false
    return startsWith(other) || other.startsWith(this)
}

private const val CVH_RU_VOICE_PREFIX_KEY = "\u043e\u0437\u0432\u0443\u0447\u043a\u0430"
private const val CVH_RU_PLAYER_PREFIX_KEY = "\u043f\u043b\u0435\u0435\u0440"
private const val CVH_RU_SUBTITLES_PREFIX_KEY = "\u0441\u0443\u0431\u0442\u0438\u0442\u0440\u044b"
private const val CVH_RU_SUBTITLE_STEM_KEY = "\u0441\u0443\u0431\u0442\u0438\u0442\u0440"

// VideoProviderModels
internal data class KodikParams(
    val type: String,
    val id: String,
    val hash: String,
    val domain: String,
    val domainSign: String,
    val playerDomain: String,
    val playerDomainSign: String,
    val referer: String,
    val refererSign: String,
)

internal fun String.kodikParams(): KodikParams {
    // A provider error document is not a malformed player configuration.
    // The valid player also embeds error HTML in conditional JavaScript templates.
    // Exclude those only here; configuration extraction below needs the scripts.
    val errorMarkup = replace(
        Regex("""(?is)<script\b[^>]*>.*?</script\s*>|<style\b[^>]*>.*?</style\s*>|<!--.*?-->"""),
        "",
    )
    if (errorMarkup.contains("promo-error-box")) {
        val providerMessage = Regex("""<div\b[^>]*class=["']message["'][^>]*>(.*?)</div>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(errorMarkup)?.groupValues?.get(1)
            ?.replace(Regex("<[^>]+>"), " ")
            ?.replace("&nbsp;", " ")?.replace("&amp;", "&")
            ?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
        if (providerMessage != null) throw IOException("Kodik: ${providerMessage.take(300)}")
    }
    val type = extractKodikValue("type")
        ?: extractKodikVInfoValue("type")
        ?: throw PlayerLayoutChanged("Kodik: type was not found")
    val id = extractKodikVInfoValue("id")
        ?: extractKodikValue("videoId")
        ?: throw PlayerLayoutChanged("Kodik: id was not found")
    val hash = extractKodikVInfoValue("hash")
        ?: throw PlayerLayoutChanged("Kodik: hash was not found")

    return KodikParams(
        type = type,
        id = id,
        hash = hash,
        domain = extractKodikValue("domain") ?: throw PlayerLayoutChanged("Kodik: domain was not found"),
        domainSign = extractKodikValue("d_sign") ?: throw PlayerLayoutChanged("Kodik: d_sign was not found"),
        playerDomain = extractKodikValue("pd") ?: "kodikplayer.com",
        playerDomainSign = extractKodikValue("pd_sign") ?: throw PlayerLayoutChanged("Kodik: pd_sign was not found"),
        referer = extractKodikValue("ref") ?: DEFAULT_SITE_BASE_URL,
        refererSign = extractKodikValue("ref_sign") ?: throw PlayerLayoutChanged("Kodik: ref_sign was not found"),
    )
}

private fun String.extractKodikValue(name: String): String? {
    val doubleQuoted = Regex("""var\s+$name\s*=\s*"([^"]*)"""").find(this)?.groupValues?.getOrNull(1)
    if (!doubleQuoted.isNullOrBlank()) return doubleQuoted
    val singleQuoted = Regex("""var\s+$name\s*=\s*'([^']*)'""").find(this)?.groupValues?.getOrNull(1)
    return singleQuoted?.takeIf { it.isNotBlank() }
}

private fun String.extractKodikVInfoValue(name: String): String? {
    return Regex("""vInfo\.$name\s*=\s*['"]([^'"]+)['"]""")
        .find(this)
        ?.groupValues
        ?.getOrNull(1)
        ?.takeIf { it.isNotBlank() }
}

@Serializable
internal data class KodikFtorDto(
    val link: String = "",
    val links: Map<String, List<KodikLinkDto>> = emptyMap(),
) {
    fun alternativesFor(selected: KodikStream): List<KodikStream> =
        (linkStreams() + listOfNotNull(directLinkStream()))
            .filter { it.url != selected.url && it.height == selected.height }
            .distinctBy { it.url }

    fun availableQualities(): List<SourceQuality> {
        val qualities = links.keys.mapNotNull { key ->
            key.toIntOrNull().validVideoQualityHeight()?.let { SourceQuality(height = it) }
        }
        return (qualities + link.detectSourceQualities()).normalizedSourceQualities()
    }

    fun bestStream(preferredQuality: PreferredQuality, screenHeightPx: Int? = null): KodikStream? {
        linkStreams()
            .selectForPreferredQuality(
                preferredQuality = preferredQuality,
                height = { it.height },
                screenHeightPx = screenHeightPx,
            )
            ?.let { return it }

        return directLinkStream()
    }

    private fun linkStreams(): List<KodikStream> {
        return links.entries.flatMap { (quality, links) ->
            val height = quality.toIntOrNull()
            links.mapNotNull { link ->
                link.src
                    .takeIf { it.isNotBlank() }
                    ?.let { src ->
                        KodikStream(
                            url = src.decodeKodikUrl().normalizeKodikUrl(),
                            mimeType = link.type.takeIf { it.isNotBlank() },
                            height = height,
                        )
                    }
            }
        }
    }

    private fun directLinkStream(): KodikStream? {
        return link.takeIf { it.isNotBlank() }?.let {
            KodikStream(
                url = it.normalizeKodikUrl(),
                mimeType = it.mimeTypeFromUrl(),
                height = it.detectKodikHeight(),
            )
        }
    }
}

@Serializable
internal data class KodikLinkDto(
    val src: String = "",
    val type: String = "",
)

internal data class KodikStream(
    val url: String,
    val mimeType: String?,
    val height: Int?,
)

@Serializable
internal data class AksorVideoDto(
    val qualities: AksorQualitiesDto = AksorQualitiesDto(),
) {
    fun bestStream(preferredQuality: PreferredQuality): AksorStream? = qualities.bestStream(preferredQuality)
}

@Serializable
internal data class AksorQualitiesDto(
    val q4k: String? = null,
    val q2k: String? = null,
    val q1080: String? = null,
    val q720: String? = null,
    val q480: String? = null,
    val q360: String? = null,
) {
    fun availableQualities(): List<SourceQuality> {
        return streams().availableSourceQualities(
            url = { it.url },
            height = { it.height },
        )
    }

    fun bestStream(preferredQuality: PreferredQuality): AksorStream? {
        return streams()
            .filter { it.url.isNotBlank() }
            .selectForPreferredQuality(
                preferredQuality = preferredQuality,
                height = { it.height },
            )
    }

    private fun streams(): List<AksorStream> {
        return listOf(
            AksorStream(q4k.orEmpty(), 2160),
            AksorStream(q2k.orEmpty(), 1440),
            AksorStream(q1080.orEmpty(), 1080),
            AksorStream(q720.orEmpty(), 720),
            AksorStream(q480.orEmpty(), 480),
            AksorStream(q360.orEmpty(), 360),
        )
    }
}

internal data class AksorStream(
    val url: String,
    val height: Int,
)

private fun String.decodeKodikUrl(): String {
    val rotated = map { char ->
        when (char) {
            in 'A'..'Z' -> {
                val shifted = char.code + 18
                if (shifted <= 'Z'.code) shifted.toChar() else (shifted - 26).toChar()
            }
            in 'a'..'z' -> {
                val shifted = char.code + 18
                if (shifted <= 'z'.code) shifted.toChar() else (shifted - 26).toChar()
            }
            else -> char
        }
    }.joinToString("")
    val padded = rotated.padEnd(rotated.length + ((4 - rotated.length % 4) % 4), '=')
    return runCatching {
        String(Base64.decode(padded), Charsets.UTF_8)
    }.getOrDefault(this)
}

private fun String.normalizeKodikUrl(): String {
    return when {
        startsWith("//") -> "https:$this"
        startsWith("/") -> "https://kodikplayer.com$this"
        else -> this
    }
}



private fun String.detectKodikHeight(): Int? {
    return KodikQualityHeightPattern.find(this)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
}

private val KodikQualityHeightPattern = Regex("""(?i)(2160|1440|1080|720|576|540|480|360|240|144)p""")

internal fun cvhPlaylistItemMatchesEpisode(
    requestedSeason: Int?,
    requestedEpisode: Int,
    itemSeason: Int?,
    itemEpisode: Int?,
): Boolean {
    val episode = itemEpisode ?: 1
    if (episode != requestedEpisode) return false
    return requestedSeason == null || (itemSeason ?: 1) == requestedSeason
}

internal fun cvhFallbackEpisodeForMissingRequestedEpisode(
    requestedEpisode: Int,
    availableEpisodes: List<Int?>,
): Int? {
    val fallbackEpisode = availableEpisodes
        .map { it ?: 1 }
        .filter { it in 1 until requestedEpisode }
        .maxOrNull()
        ?: return null
    return fallbackEpisode.takeIf { requestedEpisode - it == 1 }
}

@Serializable
internal data class CvhPlaylistDto(
    val items: List<CvhItemDto> = emptyList(),
)

@Serializable
internal data class CvhItemDto(
    @SerialName("vkId") val vkId: String = "",
    @SerialName("voiceStudio") val voiceStudio: String? = null,
    @SerialName("voiceType") val voiceType: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
)

@Serializable
internal data class CvhVideoDto(
    val sources: CvhSourcesDto? = null,
    val failoverHost: String? = null,
)

@Serializable
internal data class CvhSourcesDto(
    @SerialName("hlsUrl") val hlsUrl: String = "",
    @SerialName("dashUrl") val dashUrl: String = "",
    @SerialName("mpeg4kUrl") val mpeg4kUrl: String = "",
    @SerialName("mpeg2kUrl") val mpeg2kUrl: String = "",
    @SerialName("mpegQhdUrl") val mpegQhdUrl: String = "",
    @SerialName("mpegFullHdUrl") val mpegFullHdUrl: String = "",
    @SerialName("mpegHighUrl") val mpegHighUrl: String = "",
    @SerialName("mpegMediumUrl") val mpegMediumUrl: String = "",
    @SerialName("mpegLowUrl") val mpegLowUrl: String = "",
    @SerialName("mpegLowestUrl") val mpegLowestUrl: String = "",
    @SerialName("mpegTinyUrl") val mpegTinyUrl: String = "",
) {
    fun alternativesFor(selected: CvhStream, preferredQuality: PreferredQuality): List<CvhStream> {
        val progressive = mpegStreams().filter { it.url.isNotBlank() }
        val height = progressive.mapNotNull { it.height }.maxOrNull()
        return (adaptiveStreams(height) + listOfNotNull(progressive.selectForPreferredQuality(preferredQuality, height = { it.height })))
            .filter { it.url != selected.url }.distinctBy { it.url }
    }

    fun availableQualities(): List<SourceQuality> {
        return (
            mpegStreams().availableSourceQualities(
                url = { it.url },
                height = { it.height },
            ) +
                hlsUrl.takeIf { it.isNotBlank() }?.detectSourceQualities().orEmpty() +
                dashUrl.takeIf { it.isNotBlank() }?.detectSourceQualities().orEmpty()
            ).normalizedSourceQualities()
    }

    fun bestStream(preferredQuality: PreferredQuality): CvhStream? {
        val mpegStreams = mpegStreams()
            .filter { it.url.isNotBlank() }
        if (preferredQuality.height != null) {
            mpegStreams
                .selectForPreferredQuality(
                    preferredQuality = preferredQuality,
                    height = { it.height },
                )
                ?.let { return it }
        }

        val highestKnownHeight = mpegStreams
            .asSequence()
            .mapNotNull { it.height }
            .maxOrNull()
        adaptiveStreams(highestKnownHeight).firstOrNull()?.let { return it }

        return mpegStreams
            .selectForPreferredQuality(
                preferredQuality = preferredQuality,
                height = { it.height },
            )
    }

    private fun adaptiveStreams(highestKnownHeight: Int?): List<CvhStream> {
        return listOf(
            // Preserve the native player's established Auto format preference.
            CvhStream(hlsUrl, "application/x-mpegURL", highestKnownHeight),
            CvhStream(dashUrl, "application/dash+xml", highestKnownHeight),
        ).filter { it.url.isNotBlank() }
    }

    private fun mpegStreams(): List<CvhStream> {
        return listOf(
            CvhStream(mpeg4kUrl, "video/mp4", 2160),
            CvhStream(mpeg2kUrl, "video/mp4", 1440),
            CvhStream(mpegQhdUrl, "video/mp4", 1440),
            CvhStream(mpegFullHdUrl, "video/mp4", 1080),
            CvhStream(mpegHighUrl, "video/mp4", 720),
            CvhStream(mpegMediumUrl, "video/mp4", 480),
            CvhStream(mpegLowUrl, "video/mp4", 360),
            CvhStream(mpegLowestUrl, "video/mp4", 240),
            CvhStream(mpegTinyUrl, "video/mp4", 144),
        )
    }
}

internal data class CvhStream(
    val url: String,
    val mimeType: String,
    val height: Int?,
)

internal fun cvhFailoverUrl(sourceUrl: String, failoverHost: String?): String? {
    val host = failoverHost?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val source = sourceUrl.toHttpUrlOrNull() ?: return null
    return runCatching { source.newBuilder().host(host).build().toString() }
        .getOrNull()?.takeIf { it != source.toString() }
}

private fun <T> Iterable<T>.availableSourceQualities(
    url: (T) -> String,
    height: (T) -> Int?,
): List<SourceQuality> {
    return mapNotNull { stream ->
        height(stream)
            ?.takeIf { url(stream).isNotBlank() }
            ?.let { SourceQuality(height = it) }
    }.normalizedSourceQualities()
}
