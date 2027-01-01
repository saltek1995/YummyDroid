package me.yummydroid.app.data

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Open the selected episode with the same audio, parent origin and controls for both clients. */
fun yummyEpisodeFrameUrl(url: String, siteOrigin: String, wanted: Boolean, position: Long): HttpUrl {
    val source = url.toHttpUrl()
    require(source.isHttps && source.host == "yummyplayer.me" && source.port == 443)
    require(source.username.isEmpty() && source.password.isEmpty())
    return source.newBuilder().query(null).fragment(null).apply {
        for (name in listOf("default_audio", "default_subs", "opening", "openings", "ending", "endings")) {
            source.queryParameter(name)?.let { addQueryParameter(name, it) }
        }
        addQueryParameter("parent_origin", siteOrigin)
        addQueryParameter("chrome", "hidden")
        // chrome only controls the bottom bar. Disable overlays before the first frame.
        addQueryParameter(
            "hide",
            "controlBar,centerPlayButton,loadingOverlay,mobileSeekOverlay,emptyState," +
                "audioSelector,episodeSelector,autoNextToggle",
        )
        val disabled = "autoNextEpisode,autoSkip,segmentSkip,hotkeys,pip,previewScreen"
        addQueryParameter("disable", if (wanted) disabled else "$disabled,autoplay")
        if (wanted) addQueryParameter("enable", "autoplay")
        addQueryParameter("start_from", (position / 1000.0).toString())
    }.build()
}

/** Only a different studio in the exact same web episode may share the existing frame. */
fun yummyAudioHost(url: String): String? {
    if (!url.isYummyEpisodeFrame()) return null
    val frame = url.toHttpUrlOrNull() ?: return null
    if (frame.fragment != null || "default_subs" in frame.queryParameterNames) return null
    val studio = frame.queryParameterValues("default_audio").singleOrNull() ?: return null
    if (studio.toIntOrNull()?.takeIf { it > 0 }?.toString() != studio) return null
    return frame.newBuilder().removeAllQueryParameters("default_audio").build().toString()
}

/** The public episode list also includes queued dubs and other studios' players. */
internal fun String.yummyEpisodeMedia(page: HttpUrl, episode: String, studio: String): String? {
    val rows = try {
        VIDEO_RESOLVER_JSON.parseToJsonElement(this) as? JsonArray
    } catch (_: SerializationException) {
        null
    } ?: return null
    val selected = rows.filterIsInstance<JsonObject>().singleOrNull {
        it.field("episode")?.replace(',', '.') == episode.replace(',', '.') && it.field("status") == "ready"
    } ?: return null
    val dubs = selected["dubs"] as? JsonArray ?: return null
    val entry = dubs.filterIsInstance<JsonObject>().singleOrNull {
        it.field("studio") == studio && it.field("status") == "ready"
    } ?: return null
    val link = entry.field("player")?.let(page::resolve) ?: return null
    val url = link.toString()
    if (publicWebUri(url) == null || PlaybackUrlPolicy.isAdvertising(url, declaredMedia = true)) return null
    if (link.queryParameterValues("default_audio").let { it.isNotEmpty() && it.singleOrNull() != studio }) return null
    return url.takeIf { link.encodedPath.substringAfterLast('.', "").lowercase() in setOf("mp4", "m4v", "m3u8", "mpd") }
}

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

private val metaTag = Regex("""(?i)<meta\s+[^>]{1,8192}>""")
private val metaField = Regex("""(?i)\s(name|content)\s*=\s*(["'])(.*?)\2""")

internal fun String.yummyGuestSession(): String? = metaTag.findAll(this).mapNotNull { tag ->
    val fields = metaField.findAll(tag.value).associate { it.groupValues[1].lowercase() to it.groupValues[3] }
    fields["content"]?.takeIf { value ->
        fields["name"] == "yp-token" && value.isNotEmpty() && value.all { it in '!'..'~' }
    }
}.singleOrNull()

internal class YummyEpisodeMetadata(
    val qualities: List<SourceQuality>,
    val audioRole: String,
    val manifest: String?,
)

internal fun String.yummyEpisodeMetadata(title: String, episode: String, studio: String): YummyEpisodeMetadata? {
    val item = try {
        VIDEO_RESOLVER_JSON.parseToJsonElement(this) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return null
    if (item.field("status") != "done" || item.field("yummy_id") != title ||
        item.field("episode")?.replace(',', '.') != episode.replace(',', '.')
    ) return null
    val tracks = (item["tracks"] as? JsonArray)?.filterIsInstance<JsonObject>()
        ?.filter { (it.field("bytes")?.toLongOrNull() ?: 0L) > 0L } ?: return null
    val audioRole = tracks.audioRoleForStudio(studio) ?: return null
    val qualities = tracks.mapNotNull { track ->
        track.field("type")?.toIntOrNull().validVideoQualityHeight()?.let { SourceQuality(height = it) }
    }.normalizedSourceQualities()
    return YummyEpisodeMetadata(qualities, audioRole, item.publicDashManifest())
}

private val studioAlias = Regex("[a-zA-Z0-9_-]{1,128}")

private fun List<JsonObject>.audioRoleForStudio(studio: String): String? {
    val audio = singleOrNull {
        if (studio == "original") it.field("type") == "original"
        else it.field("type") in setOf("dub", "voiceover") && it.field("studio") == studio
    } ?: return null
    val alias = if (studio == "original") studio else audio.field("id")?.takeIf(studioAlias::matches) ?: return null
    return "alias:$alias"
}

// Private player formats can describe the available qualities, but are never native inputs.
private fun JsonObject.publicDashManifest(): String? {
    if ("k" in this) return null
    return field("url")?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.encodedPath.endsWith(".mpd", ignoreCase = true) && it.fragment == null &&
            it.username.isEmpty() && it.password.isEmpty() && publicWebUri(it.toString()) != null &&
            !PlaybackUrlPolicy.isAdvertising(it.toString(), declaredMedia = true)
    }?.toString()
}

/** A public home-page studio number is not an MPD role or a representation ID. */
fun PlaybackProvider.yummyDashAudioRole(audioId: String?): String? =
    audioId?.takeIf { this == PlaybackProvider.Yummy && it.startsWith("alias:") }
