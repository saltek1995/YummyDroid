package me.yummydroid.app.data

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import java.io.ByteArrayInputStream

/** Only player frames use these rules. Native CDN traffic and the site API are not proxied. */
object PlayerWebPolicy {
    internal fun isAdvertising(url: String): Boolean = PlaybackUrlPolicy.isAdvertising(url)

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
