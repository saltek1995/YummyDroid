package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SiteOriginTest {
    @Test
    fun rootRelativeCaptionsKeepTheIpv6AddressAndPortWithoutCredentials() {
        val source = "https://user:password@[2001:db8::1]:8443/player/show?session=test#tab"
        assertEquals("https://[2001:db8::1]:8443", source.urlOrigin())
        assertEquals("https://[2001:db8::1]:8443/ru.vtt", "/ru.vtt".resolveUrlAgainst(source))
    }

    @Test
    fun originUsesCanonicalHostAndRetainsOnlyNonStandardPorts() {
        assertEquals("http://[::1]", "http://[::1]:80/v".urlOrigin())
        assertEquals("https://example.test", "https://EXAMPLE.test:443/v".urlOrigin())
        assertEquals("http://example.test:443", "http://example.test:443/v".urlOrigin())
        assertNull("file:///download.mp4".urlOrigin())
    }
}
