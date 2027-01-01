package me.yummydroid.app.data

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.w3c.dom.Element
import org.xml.sax.InputSource

data class SubtitleDetection(
    val tracks: List<ResolvedSubtitleTrack>,
    val embeddedSubtitles: List<ResolvedEmbeddedSubtitleTrack>,
    val hasEmbeddedSubtitles: Boolean,
)

// SubtitleDashMetadataParser
internal class SubtitleDashMetadataParser {
    fun extractTracks(body: String): List<ResolvedEmbeddedSubtitleTrack> {
        val document = runCatching {
            secureDocumentBuilderFactory()
                .newDocumentBuilder()
                .parse(InputSource(StringReader(body)))
        }.getOrNull() ?: return emptyList()
        val adaptationSets = document.getElementsByTagNameNS("*", "AdaptationSet")
        return (0 until adaptationSets.length)
            .asSequence()
            .mapNotNull { index -> adaptationSets.item(index) as? Element }
            .filter { element -> element.isDashSubtitleAdaptationSet() }
            .map { element -> element.dashEmbeddedSubtitleTrack() }
            .toList()
            .normalizedEmbeddedSubtitleTracks()
    }

    private fun secureDocumentBuilderFactory(): DocumentBuilderFactory {
        return DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setXIncludeAware(false) }
            runCatching { setExpandEntityReferences(false) }
        }
    }

    private fun Element.isDashSubtitleAdaptationSet(): Boolean {
        val contentType = attributeOrBlank("contentType").lowercase()
        val mimeType = attributeOrBlank("mimeType").lowercase()
        val codecs = (
            listOf(attributeOrBlank("codecs")) +
                childElements("Representation").map { it.attributeOrBlank("codecs") }
            )
            .joinToString(",")
            .lowercase()
        val roles = childElements("Role")
            .map { role -> role.attributeOrBlank("value").lowercase() }
        return contentType == "text" ||
            mimeType.startsWith("text/") ||
            "ttml" in mimeType ||
            "vtt" in mimeType ||
            "wvtt" in codecs ||
            "stpp" in codecs ||
            roles.any { role -> role == "subtitle" || role == "caption" }
    }

    private fun Element.dashEmbeddedSubtitleTrack(): ResolvedEmbeddedSubtitleTrack {
        val representations = childElements("Representation")
        val language = attributeOrBlank("lang")
            .ifBlank { getAttributeNS("http://www.w3.org/XML/1998/namespace", "lang") }
            .ifBlank { null }
        val label = childText("Label")
            .ifBlank { attributeOrBlank("label") }
            .ifBlank { attributeOrBlank("name") }
            .ifBlank {
                representations.firstNotNullOfOrNull {
                    it.childText("Label").takeIf(String::isNotBlank)
                }.orEmpty()
            }
            .ifBlank {
                representations.firstNotNullOfOrNull {
                    it.attributeOrBlank("label").takeIf(String::isNotBlank)
                }.orEmpty()
            }
        val id = attributeOrBlank("id")
            .ifBlank {
                representations.firstNotNullOfOrNull {
                    it.attributeOrBlank("id").takeIf(String::isNotBlank)
                }.orEmpty()
            }
            .ifBlank { label }
        return ResolvedEmbeddedSubtitleTrack(id = id, label = label, language = language)
    }

    private fun Element.childElements(name: String): List<Element> {
        val nodes = getElementsByTagNameNS("*", name)
        return (0 until nodes.length).mapNotNull { index -> nodes.item(index) as? Element }
    }

    private fun Element.childText(name: String): String {
        return childElements(name).firstOrNull()?.textContent?.trim().orEmpty()
    }

    private fun Element.attributeOrBlank(name: String): String = getAttribute(name).trim()
}

// SubtitleHlsMetadataParser
internal class SubtitleHlsMetadataParser {
    fun extractTracks(body: String, baseUrl: String): SubtitleDetection {
        val tracks = mutableListOf<ResolvedSubtitleTrack>()
        val embeddedTracks = mutableListOf<ResolvedEmbeddedSubtitleTrack>()
        var hasEmbeddedSubtitles = false
        body.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA", ignoreCase = true)) return@forEach
            when (line.hlsAttribute("TYPE").orEmpty().uppercase()) {
                "SUBTITLES" -> {
                    val uri = line.hlsAttribute("URI") ?: return@forEach
                    if (uri.isBlank()) return@forEach
                    val resolvedUri = uri.resolveUrlAgainst(baseUrl)
                    tracks += ResolvedSubtitleTrack(
                        uri = resolvedUri,
                        label = line.hlsAttribute("NAME").orEmpty()
                            .ifBlank { line.hlsAttribute("GROUP-ID").orEmpty() }
                            .ifBlank { resolvedUri.subtitleLabelFromUrl() },
                        language = line.hlsAttribute("LANGUAGE"),
                        mimeType = resolvedUri.subtitleMimeTypeFromUrl() ?: "application/x-mpegURL",
                    )
                }
                "CLOSED-CAPTIONS" -> {
                    hasEmbeddedSubtitles = true
                    val name = line.hlsAttribute("NAME").orEmpty()
                    val groupId = line.hlsAttribute("GROUP-ID").orEmpty()
                    val instreamId = line.hlsAttribute("INSTREAM-ID").orEmpty()
                    embeddedTracks += ResolvedEmbeddedSubtitleTrack(
                        id = instreamId.ifBlank { groupId }.ifBlank { name },
                        label = name.ifBlank { groupId },
                        language = line.hlsAttribute("LANGUAGE"),
                    )
                }
            }
        }
        return SubtitleDetection(
            tracks = tracks.normalizedSubtitleTracks(),
            embeddedSubtitles = embeddedTracks.normalizedEmbeddedSubtitleTracks(),
            hasEmbeddedSubtitles = hasEmbeddedSubtitles,
        )
    }
}

// SubtitleMetadataParserCoordinator
class SubtitleMetadataParser(
    fallbackSiteBaseUrl: () -> String,
    json: Json,
) {
    private val dashParser = SubtitleDashMetadataParser()
    private val hlsParser = SubtitleHlsMetadataParser()
    private val trackClassifier = SubtitleTrackClassifier(fallbackSiteBaseUrl)
    private val structuredParser = SubtitleStructuredMetadataParser(json, trackClassifier)

    fun extractTracks(body: String, baseUrl: String): List<ResolvedSubtitleTrack> {
        val normalizedBody = body.normalizeSubtitleMetadataBody()
        return (
            trackClassifier.extractDirectTracks(normalizedBody, baseUrl) +
                structuredParser.extractTracks(normalizedBody, baseUrl)
            ).normalizedSubtitleTracks()
    }

    fun extractEmbeddedTracks(body: String): List<ResolvedEmbeddedSubtitleTrack> {
        return structuredParser.extractEmbeddedTracks(body.normalizeSubtitleMetadataBody())
    }

    fun extractDashEmbeddedTracks(body: String): List<ResolvedEmbeddedSubtitleTrack> {
        return dashParser.extractTracks(body)
    }

    fun extractHlsTracks(body: String, baseUrl: String): SubtitleDetection {
        return hlsParser.extractTracks(body, baseUrl)
    }

    fun directTrack(url: String): ResolvedSubtitleTrack? = trackClassifier.directTrack(url)

    fun potentialTrack(url: String): ResolvedSubtitleTrack? = trackClassifier.potentialTrack(url)

    fun isResolvableCandidate(url: String): Boolean = trackClassifier.isResolvableCandidate(url)
}

// SubtitleStructuredMetadataParser
internal class SubtitleStructuredMetadataParser(
    private val json: Json,
    private val trackClassifier: SubtitleTrackClassifier,
) {
    fun extractTracks(body: String, baseUrl: String): List<ResolvedSubtitleTrack> {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        return element.collectTracks(baseUrl).normalizedSubtitleTracks()
    }

    fun extractEmbeddedTracks(body: String): List<ResolvedEmbeddedSubtitleTrack> {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        return element.collectEmbeddedTracks().normalizedEmbeddedSubtitleTracks()
    }

    private fun JsonElement.collectTracks(
        baseUrl: String,
        subtitleContext: Boolean = false,
        inheritedLabel: String = "",
        inheritedLanguage: String? = null,
    ): List<ResolvedSubtitleTrack> {
        return when (this) {
            is JsonArray -> flatMap { item ->
                item.collectTracks(
                    baseUrl = baseUrl,
                    subtitleContext = subtitleContext,
                    inheritedLabel = inheritedLabel,
                    inheritedLanguage = inheritedLanguage,
                )
            }
            is JsonObject -> collectObjectTracks(
                baseUrl = baseUrl,
                subtitleContext = subtitleContext,
                inheritedLabel = inheritedLabel,
                inheritedLanguage = inheritedLanguage,
            )
            is JsonPrimitive -> collectPrimitiveTrack(
                baseUrl = baseUrl,
                subtitleContext = subtitleContext,
                inheritedLabel = inheritedLabel,
                inheritedLanguage = inheritedLanguage,
            )
        }
    }

    private fun JsonPrimitive.collectPrimitiveTrack(
        baseUrl: String,
        subtitleContext: Boolean,
        inheritedLabel: String,
        inheritedLanguage: String?,
    ): List<ResolvedSubtitleTrack> {
        val value = contentOrNull?.trim().orEmpty()
        if (subtitleContext && trackClassifier.looksLikeJsonPayload(value)) {
            val nestedTracks = runCatching { json.parseToJsonElement(value) }
                .getOrNull()
                ?.collectTracks(
                    baseUrl = baseUrl,
                    subtitleContext = true,
                    inheritedLabel = inheritedLabel,
                    inheritedLanguage = inheritedLanguage,
                )
                .orEmpty()
            if (nestedTracks.isNotEmpty()) return nestedTracks
        }
        if (!subtitleContext || !trackClassifier.isResolvableCandidate(value)) return emptyList()
        val uri = trackClassifier.normalizeAgainst(value, baseUrl)
        return listOfNotNull(trackClassifier.potentialTrack(uri, inheritedLabel, inheritedLanguage))
    }

    private data class SubtitleFields(val relevant: Boolean, val label: String, val language: String?)

    private fun JsonObject.subtitleFields(
        subtitleContext: Boolean,
        inheritedLabel: String,
        inheritedLanguage: String?,
    ): SubtitleFields {
        val objectContext = subtitleContext ||
            keys.any(trackClassifier::isMetadataKey) ||
            trackClassifier.isDescriptor(firstJsonString("kind", "type", "role").orEmpty())
        val label = firstJsonString("label", "title", "name", "displayName") ?: inheritedLabel
        val language = firstJsonString("language", "lang", "srclang") ?: inheritedLanguage
        return SubtitleFields(objectContext, label, language)
    }

    private fun JsonObject.collectObjectTracks(
        baseUrl: String,
        subtitleContext: Boolean,
        inheritedLabel: String,
        inheritedLanguage: String?,
    ): List<ResolvedSubtitleTrack> {
        val fields = subtitleFields(subtitleContext, inheritedLabel, inheritedLanguage)
        val directTracks = entries.mapNotNull { (key, element) ->
            directObjectTrack(key, element, baseUrl, fields)
        }
        val nestedTracks = entries.flatMap { (key, element) ->
            element.collectTracks(
                baseUrl = baseUrl,
                subtitleContext = fields.relevant || trackClassifier.isMetadataKey(key),
                inheritedLabel = fields.label,
                inheritedLanguage = fields.language,
            )
        }
        return directTracks + nestedTracks
    }

    private fun JsonElement.collectEmbeddedTracks(
        subtitleContext: Boolean = false,
        inheritedLabel: String = "",
        inheritedLanguage: String? = null,
    ): List<ResolvedEmbeddedSubtitleTrack> {
        return when (this) {
            is JsonArray -> flatMap { element ->
                element.collectEmbeddedTracks(subtitleContext, inheritedLabel, inheritedLanguage)
            }
            is JsonObject -> collectObjectEmbeddedTracks(subtitleContext, inheritedLabel, inheritedLanguage)
            is JsonPrimitive -> emptyList()
        }
    }

    private fun JsonObject.collectObjectEmbeddedTracks(
        subtitleContext: Boolean,
        inheritedLabel: String,
        inheritedLanguage: String?,
    ): List<ResolvedEmbeddedSubtitleTrack> {
        val fields = subtitleFields(subtitleContext, inheritedLabel, inheritedLanguage)
        val directTrack = embeddedObjectTrack(fields)
        val nestedTracks = entries.flatMap { (key, element) ->
            element.collectEmbeddedTracks(
                subtitleContext = fields.relevant || trackClassifier.isMetadataKey(key),
                inheritedLabel = fields.label,
                inheritedLanguage = fields.language,
            )
        }
        return listOfNotNull(directTrack) + nestedTracks
    }

    private fun JsonObject.embeddedObjectTrack(fields: SubtitleFields): ResolvedEmbeddedSubtitleTrack? {
        val descriptor = firstJsonString("kind", "type", "role").orEmpty()
        if (descriptor.isNotBlank() && !trackClassifier.isDescriptor(descriptor)) return null
        if (!fields.relevant) return null
        if (hasResolvableSubtitleUrl()) return null
        val id = firstJsonString("id", "trackId", "track", "instreamId").orEmpty()
        return ResolvedEmbeddedSubtitleTrack(
            id = id,
            label = fields.label,
            language = fields.language,
        ).takeIf { track ->
            track.id.isNotBlank() || track.label.isNotBlank() || track.language.orEmpty().isNotBlank()
        }
    }

    private fun JsonObject.hasResolvableSubtitleUrl(): Boolean {
        return entries.any { (key, element) ->
            val value = (element as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            value.isNotBlank() &&
                trackClassifier.isUrlKey(key) &&
                trackClassifier.isResolvableCandidate(value)
        }
    }

    private fun directObjectTrack(
        key: String,
        element: JsonElement,
        baseUrl: String,
        fields: SubtitleFields,
    ): ResolvedSubtitleTrack? {
        val value = (element as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (value.isBlank()) return null
        val keySuggestsSubtitle = trackClassifier.isMetadataKey(key) || trackClassifier.isUrlKey(key)
        if (!keySuggestsSubtitle && !fields.relevant && !trackClassifier.isPotentialRequestUrl(value)) return null
        if (!trackClassifier.isResolvableCandidate(value)) return null
        val uri = trackClassifier.normalizeAgainst(value, baseUrl)
        return trackClassifier.potentialTrack(uri, fields.label, fields.language)
    }

    private fun JsonObject.firstJsonString(vararg names: String): String? {
        val normalizedNames = names.map(String::lowercase).toSet()
        return entries.firstNotNullOfOrNull { (key, value) ->
            key.lowercase()
                .takeIf(normalizedNames::contains)
                ?.let { (value as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.takeIf(String::isNotBlank)
        }
    }
}
