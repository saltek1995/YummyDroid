package me.yummydroid.app.data

import java.io.IOException
import kotlin.io.encoding.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl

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

    // The site sometimes supplies a provider-specific studio name as well as its display name.
    return (iframeVoices + video.dubbing).map { it.trim() }.filter { it.isNotBlank() }.distinct()
}

internal fun List<CvhItemDto>.selectCvhItem(
    season: Int?,
    episode: Int,
    priorityVoices: List<String>,
): CvhItemDto? {
    return filter { item ->
        cvhPlaylistItemMatchesEpisode(
            requestedSeason = season,
            requestedEpisode = episode,
            itemSeason = item.season,
            itemEpisode = item.episode,
        )
    }.selectCvhItemForVoice(priorityVoices)
}

private fun List<CvhItemDto>.matchingTranslationType(priorityVoices: List<String>): List<CvhItemDto> {
    if (priorityVoices.isEmpty()) return this
    val subtitles = priorityVoices.any { it.isSubtitleCvhVoice() }
    return filter { item ->
        val isSubtitle = item.voiceType.orEmpty().isSubtitleCvhVoice() ||
            item.voiceStudio.orEmpty().isSubtitleCvhVoice()
        subtitles == isSubtitle
    }
}

private fun List<CvhItemDto>.uniqueEpisode(): CvhItemDto? =
    filter { it.episode != null }.ifEmpty { this }.singleOrNull()

private fun List<CvhItemDto>.selectCvhItemForVoice(
    priorityVoices: List<String>,
): CvhItemDto? {
    val candidates = matchingTranslationType(priorityVoices)
    val requested = priorityVoices.map { it.cvhVoiceIdentity() }.filter { it.isNotEmpty() }.distinct()
    if (requested.isEmpty()) return candidates.uniqueEpisode()

    // Compare whole studio names. A shared type or a prefix cannot identify a translation.
    fun byStudio(name: String) = candidates.filter { item ->
        val studio = item.voiceStudio.orEmpty().cvhVoiceIdentity()
        (studio.ifEmpty { item.voiceType.orEmpty().cvhVoiceIdentity() }) == name
    }
    for (name in requested) {
        val matches = byStudio(name)
        if (matches.isNotEmpty()) return matches.uniqueEpisode()
    }
    return null
}

private val cvhVoiceLabel = Regex("""^(?:озвучка|дубляж|субтитры|subtitles?|subs|voice|dubbing|dub)(?:[\s:•-]+|$)""")
private val cvhVoiceSeparator = Regex("""[\s./|•:_+&-]+""")

private fun String.cvhVoiceIdentity(): String =
    trim().lowercase().replace('ё', 'е').replace(cvhVoiceLabel, "").replace(cvhVoiceSeparator, "")

private fun String.isSubtitleCvhVoice(): Boolean {
    val value = lowercase()
    return "субтитр" in value || "subtitle" in value || value == "subs" || value.startsWith("subs ")
}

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
