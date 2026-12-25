package me.yummydroid.app.data

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import java.io.ByteArrayInputStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only player frames use these rules. Native CDN traffic and the site API are not proxied. */
object PlayerWebPolicy {
    private val adDomains = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "ads.adfox.ru",
    )
    private val adPaths = setOf("ads", "preroll", "midroll", "postroll", "vast", "vpaid")
    private val adFiles = setOf("preroll", "midroll", "postroll", "vast", "vpaid")

    // Match parsed components only. A signed content URL may contain an entire ad URL as a parameter.
    internal fun isAdvertising(url: String): Boolean {
        val request = url.toHttpUrlOrNull() ?: return false
        val host = request.host.trimEnd('.')
        if (adDomains.any { host == it || host.endsWith(".$it") }) return true
        if (host == "imasdk.googleapis.com" && request.encodedPath in imaScripts) return true
        val file = request.pathSegments.last().lowercase()
        if (file.substringAfterLast('.', "") !in mediaExtensions) return false
        return file.substringBeforeLast('.', "") in adFiles || request.pathSegments.any { it.lowercase() in adPaths }
    }

    private val imaScripts = setOf("/js/sdkloader/ima3.js", "/js/sdkloader/ima3_debug.js")
    private val mediaExtensions = setOf("mp4", "m3u8", "mpd", "webm", "xml")

    fun blockedResponse(url: String): WebResourceResponse? {
        if (!isAdvertising(url)) return null
        return WebResourceResponse("text/plain", "UTF-8", 410, "Gone", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    fun configure(view: WebView) {
        view.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            // Without support for multiple windows, Chromium can replace the player with a popup.
            // These views deliberately have no WebChromeClient that accepts onCreateWindow.
            setSupportMultipleWindows(true)
        }
    }

    fun blockNavigation(request: WebResourceRequest): Boolean =
        request.isForMainFrame || request.url.scheme !in setOf("http", "https") ||
            isAdvertising(request.url.toString())
}
