package me.yummydroid.app.data

import java.io.IOException

/** A missing selection excludes the variant. A selection without a URI is carried by the video. */
internal data class HlsAudioSelection(val url: String? = null)

internal class HlsRenditions(
    text: String,
    private val base: String,
    private val audioId: String?,
    private val allowSeparate: Boolean,
) {
    private val groups = text.lineSequence().map(String::trim)
        .filter { it.startsWith("#EXT-X-MEDIA:", ignoreCase = true) }
        .take(257).map { it.hlsAttributes() }.toList().also {
            if (it.size > 256) throw IOException("Too many HLS renditions")
        }.groupBy { it["TYPE"] to it["GROUP-ID"] }

    fun choose(stream: Map<String, String>): HlsAudioSelection? {
        if ("VIDEO" in stream || !hasTextGroups(stream)) return null
        val group = stream["AUDIO"] ?: return HlsAudioSelection()
        val rows = groups["AUDIO" to group] ?: return null
        if (rows.all { "URI" !in it }) return HlsAudioSelection()
        val selected = selectAudio(group, rows) ?: return null
        val uri = selected["URI"] ?: return HlsAudioSelection()
        return separateAudio(uri)
    }

    private fun hasTextGroups(stream: Map<String, String>): Boolean {
        val captions = stream["CLOSED-CAPTIONS"]
        if (captions != null && captions != "NONE" && ("CLOSED-CAPTIONS" to captions) !in groups) return false
        val subtitles = stream["SUBTITLES"]
        return subtitles == null || ("SUBTITLES" to subtitles) in groups
    }

    private fun selectAudio(group: String, rows: List<Map<String, String>>): Map<String, String>? {
        val id = audioId?.trim()?.takeIf(String::isNotEmpty)
        return when {
            id != null -> rows.singleOrNull { it["STABLE-RENDITION-ID"] == id }
                ?: rows.singleOrNull { it["NAME"].equals(id, true) }
                ?: rows.singleOrNull { it["LANGUAGE"].equals(id, true) }
                ?: rows.singleOrNull()?.takeIf { id == group }
            rows.size == 1 -> rows.single()
            else -> rows.singleOrNull { it["DEFAULT"] == "YES" }
        }
    }

    private fun separateAudio(uri: String): HlsAudioSelection? {
        if (!allowSeparate || uri.isBlank() || uri.length > 4096) return null
        val url = uri.resolveUrlAgainst(base)
        if (publicWebUri(url) == null || '#' in url || PlaybackUrlPolicy.isAdvertising(url, declaredMedia = true)) return null
        return HlsAudioSelection(url)
    }
}
