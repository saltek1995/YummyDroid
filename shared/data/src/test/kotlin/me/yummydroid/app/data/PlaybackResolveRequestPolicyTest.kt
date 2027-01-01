package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class PlaybackResolveRequestPolicyTest {
    @Test
    fun forbiddenAndUnavailableNeedAFutureDeadlineWhenForbiddenIsOptional() {
        for (code in listOf(403, 503)) {
            val policy = PlaybackResolveRequestPolicy(stopOnForbidden = false) { 2_000L }
            policy.onResponse(code)
            policy.onResponse(code, mapOf("Retry-After" to listOf("0")))
            policy.beforeRequest()
            val failure = assertFailsWith<SourceHttpRestricted> {
                policy.onResponse(code, mapOf("Retry-After" to listOf("5")))
            }
            assertEquals(7_000L, failure.retryAtEpochMs)
            assertSame(failure, assertFailsWith<SourceHttpRestricted> { policy.beforeRequest() })
        }
    }

    @Test
    fun rateLimitAlwaysStopsDiscoveryAndDefaultForbiddenAlsoStopsSubtitles() {
        val optional = PlaybackResolveRequestPolicy(stopOnForbidden = false)
        assertFailsWith<SourceHttpRestricted> { optional.onResponse(429) }
        val media = PlaybackResolveRequestPolicy()
        media.onResponse(500, mapOf("Retry-After" to listOf("3")))
        media.beforeRequest()
        val denied = assertFailsWith<SourceHttpRestricted> { media.onResponse(403) }
        assertSame(denied, assertFailsWith<SourceHttpRestricted> { media.subtitlePolicy().beforeRequest() })
    }
}
