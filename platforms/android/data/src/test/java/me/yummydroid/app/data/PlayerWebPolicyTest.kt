package me.yummydroid.app.data

import android.net.Uri
import android.webkit.WebResourceRequest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerWebPolicyTest {
    @Test
    fun mainFrameNavigationIsRejectedBeforeInspectingTheDestination() {
        val request = object : WebResourceRequest {
            override fun isForMainFrame() = true
            override fun hasGesture() = true
            override fun isRedirect() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
            override fun getUrl(): Uri = error("Main-frame navigation must be blocked unconditionally")
        }

        assertTrue(PlayerWebPolicy.blockNavigation(request))
    }

    @Test
    fun advertisingHostsAndMediaPathsAreMatchedAfterUrlParsing() {
        val blocked = listOf(
            "https://Delivery.DoubleClick.NET./request",
            "https://imasdk.googleapis.com/js/sdkloader/ima3_debug.js?version=1",
            "https://cdn.test/season/%61ds/spot.M4V",
            "https://cdn.test/season/MidRoll.M3U8?token=episode",
            "https://cdn.test/season/vpaid.xml",
        )
        for (url in blocked) assertTrue(PlayerWebPolicy.isAdvertising(url), url)
    }

    @Test
    fun legitimateRequestsPassThroughEvenWhenNamesOrSignaturesMentionAdvertising() {
        val allowed = listOf(
            "https://cdn.test/episode.mpd?next=https%3A%2F%2Fcdn.test%2Fads%2Fclip.mp4",
            "https://cdn.test/episode.mp4#/preroll/spot.mp4",
            "https://cdn.test/downloads/postroll-interview.webm",
            "https://cdn.test/ads/controls.css",
            "https://doubleclick.net.media.test/episode.mp4",
            "https://media.test/js/sdkloader/ima3_debug.js",
        )
        for (url in allowed) assertNull(PlayerWebPolicy.blockedResponse(url), url)
    }
}
