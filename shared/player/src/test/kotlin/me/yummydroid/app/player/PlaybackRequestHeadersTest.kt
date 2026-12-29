package me.yummydroid.app.player

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackRequestHeadersTest {
    private val captured = mapOf(
        "Origin" to "https://player.test",
        "authorizations" to "old",
        "ACCEPTS-controls" to "old",
        "Cookie" to "initial",
    )

    @Test
    fun liveLeaseReplacesTokensAndOverridesExtraHeadersCaseInsensitively() {
        val result = mergePlaybackRequestHeaders(captured, mapOf("cookie" to "extra", "Range" to "bytes=1-"),
            mapOf("COOKIE" to "live", "Accepts-Controls" to "new"))
        assertEquals(mapOf("Origin" to "https://player.test", "Range" to "bytes=1-",
            "COOKIE" to "live", "Accepts-Controls" to "new"), result)
    }

    @Test
    fun emptyLiveLeaseDropsCapturedTokensWhileNoLeasePreservesThem() {
        assertEquals(captured, mergePlaybackRequestHeaders(captured))
        assertEquals(mapOf("Origin" to "https://player.test", "Cookie" to "initial"),
            mergePlaybackRequestHeaders(captured, sessionHeaders = emptyMap()))
        assertEquals(mapOf("Origin" to "https://player.test"), captured.publicPlaybackHeaders())
    }
}
