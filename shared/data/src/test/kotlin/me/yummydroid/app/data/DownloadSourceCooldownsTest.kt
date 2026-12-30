package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DownloadSourceCooldownsTest {
    private val source = VideoVariant(
        id = 1, animeId = 20, player = "Player Alloha", dubbing = "Studio", episode = "1",
        url = "https://player.test/watch?token=private", index = 1, durationSeconds = null, views = 0,
    )
    private val alternate = source.copy(id = 2, player = "Kodik", url = "https://other.test/watch")
    private val media = ResolvedVideoStream("https://cdn.test/video.mp4", "video/mp4", emptyMap())
    private var now = 1_000L
    private val saved = mutableMapOf<String, Long>()
    private val writes = mutableListOf<String>()

    private fun cooldowns() = DownloadSourceCooldowns(
        read = { saved[it] ?: 0L },
        write = { key, deadline ->
            writes += key
            saved[key] = deadline
        },
        nowMs = { now },
    )

    @Test
    fun storedProviderRestrictionSurvivesRestartWithoutExtendingOrBlockingOtherProviders() {
        val first = cooldowns().restrict(source, 403)
        assertEquals(403, first.statusCode)
        assertEquals(mapOf("source:alloha" to 1_801_000L), saved)
        now += 60_000
        val restarted = cooldowns()
        val next = source.copy(id = 3, episode = "2", player = " ALLOHA ", dubbing = "Another studio")
        assertFalse(restarted.isAvailable(next))
        assertTrue(restarted.isAvailable(alternate))
        assertEquals(first.retryAtMs, restarted.restrict(next, 429).retryAtMs)
        assertEquals(listOf("source:alloha"), writes)
        val later = restarted.restrict(alternate)
        assertEquals(361_000L, later.retryAtMs)
        assertEquals(later.retryAtMs, restarted.waitingFor(listOf(alternate, next, source))?.retryAtMs)
        now = later.retryAtMs
        assertTrue(restarted.isAvailable(alternate))
        assertEquals(first.retryAtMs, restarted.waitingFor(listOf(source, alternate))?.retryAtMs)
        now = first.retryAtMs
        assertTrue(restarted.isAvailable(next))
        assertNull(restarted.waitingFor(listOf(source, alternate)))
    }

    @Test
    fun onlyAllohaForbiddenWithoutAValidDeadlineUsesTheLongerWait() {
        val guard = cooldowns()
        assertEquals(now + 300_000L, guard.restrict(alternate, 403).retryAtMs)
        now = guard.restrict(source, 429).also { assertEquals(now + 300_000L, it.retryAtMs) }.retryAtMs
        val explicit = now + 600_000L
        assertEquals(explicit, guard.restrict(source, 403, explicit).retryAtMs)
        assertEquals(explicit, guard.restrict(source, 403).retryAtMs)
        now = explicit
        val expired = guard.restrict(source, 403, now - 1L)
        assertEquals(now + 1_800_000L, expired.retryAtMs)
        now = expired.retryAtMs
        val absent = guard.restrictResponse(source, 403, mapOf("Retry-After" to listOf("invalid")))
        assertEquals(now + 1_800_000L, absent.retryAtMs)
    }

    @Test
    fun concurrentRefusalsOnlyExtendTheDeadlineForALongerExplicitRetryAfter() {
        val first = cooldowns().restrict(source, 403)
        now += 60_000
        val other = cooldowns()
        val longer = other.restrictResponse(source, 429, mapOf("Retry-After" to listOf("2100")))
        assertEquals(2_161_000L, longer.retryAtMs)
        assertEquals(longer.retryAtMs, other.restrict(source, 403).retryAtMs)
        assertEquals(longer.retryAtMs, other.restrict(source, 429, first.retryAtMs).retryAtMs)
        now = first.retryAtMs
        assertFalse(cooldowns().isAvailable(source))
        assertEquals(2, writes.size)
    }

    @Test
    fun serviceUnavailableWaitsUntilTheProvidersExactDelayOrDate() = runBlocking {
        val guard = cooldowns()
        for (retryAfter in listOf("30", "Thu, 01 Jan 1970 00:01:01 GMT")) {
            val expected = now + 30_000L
            guard.withDownloadSource(source) {
                val policy = currentCoroutineContext()[HttpRequestPolicy]!!
                val failure = assertFailsWith<DownloadSourceCoolingDown> {
                    policy.onResponse(503, mapOf("retry-after" to listOf(retryAfter)))
                }
                assertEquals(503, failure.statusCode)
                assertEquals(expected, failure.retryAtMs)
                assertFailsWith<DownloadSourceCoolingDown> { policy.beforeRequest() }
            }
            now = expected - 1
            assertEquals(expected, cooldowns().waitingFor(listOf(source))?.retryAtMs)
            now = expected
            assertTrue(guard.isAvailable(source))
        }
    }

    @Test
    fun onlyFutureServiceDeadlinesPauseRequestsAndAccessDenialsKeepTheirMinimum() = runBlocking {
        val guard = cooldowns()
        guard.withDownloadSource(source) {
            val policy = currentCoroutineContext()[HttpRequestPolicy]!!
            policy.onResponse(503)
            for (value in listOf("invalid", "0", "Thu, 01 Jan 1970 00:00:00 GMT")) {
                policy.onResponse(503, mapOf("Retry-After" to listOf(value)))
            }
            policy.onResponse(200, mapOf("Retry-After" to listOf("60")))
            policy.beforeRequest()
        }
        assertTrue(saved.isEmpty())
        for (status in listOf(403, 429)) {
            val failure = assertFailsWith<DownloadSourceCoolingDown> {
                guard.withDownloadSource(source) {
                    currentCoroutineContext()[HttpRequestPolicy]!!.onResponse(status, mapOf("Retry-After" to listOf("30")))
                }
            }
            assertEquals(status, failure.statusCode)
            assertEquals(now + 300_000L, failure.retryAtMs)
            now = failure.retryAtMs
        }
    }

    @Test
    fun sessionHandshakeRestrictionHonorsTheProviderDeadlineWithoutRetryingTheMediaRequest() = runBlocking {
        val guard = cooldowns()
        val deadline = now + 600_000L
        val first = assertFailsWith<DownloadSourceCoolingDown> {
            guard.withDownloadSource(source) { throw PlaybackSessionRestrictedException(429, deadline) }
        }
        assertEquals(429, first.statusCode)
        assertEquals(deadline, first.retryAtMs)
        val second = assertFailsWith<DownloadSourceCoolingDown> {
            guard.withDownloadSource(source) { error("Opened another session during cooldown") }
        }
        assertEquals(deadline, second.retryAtMs)
    }

    @Test
    fun blankProviderUsesOnlyTheHostAndReadsLegacyDeadlines() = runBlocking {
        val anonymous = source.copy(player = "")
        saved["source:player.test"] = 1_200L
        val guard = cooldowns()
        val stopped = assertFailsWith<DownloadSourceCoolingDown> {
            guard.withDownloadSource(anonymous) { error("A waiting source was contacted") }
        }
        assertEquals(1_200L, stopped.retryAtMs)
        assertNull(stopped.statusCode)
        now = 1_200L
        guard.restrict(anonymous)
        assertEquals(listOf("source:player.test"), writes)
    }

    @Test
    fun mediaResponseRespectsRetryAfterBeyondTheMinimumAndKeepsOtherSourcesAvailable() = runBlocking {
        val guard = cooldowns()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(403).message("Forbidden").header("Retry-After", "720").body("".toResponseBody()).build()
        }.build()
        val denial = assertFailsWith<DownloadSourceCoolingDown> {
            guard.withDownloadSource(source) {
                client.withCancellableResponse(Request.Builder().url(media.url).build()) { error("Forbidden body") }
            }
        }
        assertEquals(403, denial.statusCode)
        assertEquals(721_000L, denial.retryAtMs)
        now = 301_000L
        assertFalse(guard.isAvailable(source))
        assertTrue(guard.isAvailable(source.copy(player = "Other")))
        now = denial.retryAtMs
        assertTrue(guard.isAvailable(source))
    }

    @Test
    fun policyIsRecheckedBeforeEveryRequestAndNeverLeaksIntoAnAlternative() = runBlocking {
        val guard = cooldowns()
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (calls == 1) 429 else 200).message("fixture").body("ok".toResponseBody()).build()
        }.build()
        suspend fun fetch() = client.withCancellableResponse(Request.Builder().url(media.url).build()) { it.code }
        guard.withDownloadSource(source) {
            val limited = assertFailsWith<DownloadSourceCoolingDown> { fetch() }
            assertEquals(429, limited.statusCode)
            assertFailsWith<DownloadSourceCoolingDown> { fetch() }
            assertEquals(1, calls)
        }
        assertEquals(200, guard.withDownloadSource(alternate) { fetch() })
        assertEquals(2, calls)
        guard.withDownloadSource(alternate) {
            cooldowns().restrict(alternate)
            assertFailsWith<DownloadSourceCoolingDown> { fetch() }
            assertEquals(2, calls)
        }
    }

    @Test
    fun resolutionAndTransferRetainCurrentHttpStatusAlongsideTheStoredDeadline() = runBlocking {
        val guard = cooldowns()
        val blocked = assertFailsWith<DownloadSourceCoolingDown> {
            resolveDownloadPlaybacks(source, listOf(source), PreferredQuality.Auto, waitingFor = guard::waitingFor) { video, _ ->
                guard.withDownloadSource(video) {
                    currentCoroutineContext()[HttpRequestPolicy]!!.onResponse(403)
                    media
                }
            }
        }
        assertEquals(403, blocked.statusCode)
        val stored = assertFailsWith<DownloadSourceCoolingDown> {
            resolveDownloadPlaybacks(source, listOf(source, alternate), PreferredQuality.Auto, waitingFor = guard::waitingFor) { _, _ ->
                error("A stored restriction must not trigger resolution of another provider")
            }
        }
        assertEquals(blocked.retryAtMs, stored.retryAtMs)
        assertNull(stored.statusCode)
        val playbacks = resolveDownloadPlaybacks(
            alternate, listOf(source, alternate), PreferredQuality.Auto, waitingFor = guard::waitingFor,
        ) { video, _ ->
            assertEquals(alternate, video)
            guard.withDownloadSource(video) { media }
        }
        assertEquals(listOf(alternate), playbacks.map { it.video })
        val limited = assertFailsWith<DownloadSourceCoolingDown> {
            transferDownloadPlaybacks(playbacks, waitingFor = { guard.waitingFor(listOf(alternate)) }) { playback ->
                guard.withDownloadSource(playback.video) {
                    currentCoroutineContext()[HttpRequestPolicy]!!.onResponse(429)
                }
            }
        }
        assertEquals(429, limited.statusCode)
        assertEquals(301_000L, limited.retryAtMs)
    }
}
