package me.yummydroid.app.player

import java.net.URI
import me.yummydroid.app.data.publicWebUri
import me.yummydroid.app.data.urlOrigin

/** A captured Referer can itself contain a signed path or query. Only share its origin. */
fun Map<String, String>.publicPlaybackHeaders(): Map<String, String> = buildMap {
    for ((name, value) in this@publicPlaybackHeaders) {
        when (name.lowercase()) {
            "referer" -> value.urlOrigin()?.let { put(name, "$it/") }
            "origin" -> value.urlOrigin()?.let { put(name, it) }
            "accept", "accept-language", "user-agent" -> put(name, value)
        }
    }
}

fun playbackWebUri(url: String, allowHttp: Boolean = false): URI? = publicWebUri(url, allowHttp)
