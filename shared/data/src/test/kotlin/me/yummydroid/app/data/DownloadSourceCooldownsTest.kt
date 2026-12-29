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
        assertEquals(mapOf("source:alloha" to 301_000L), saved)
        now += 60_000
        val restarted = cooldowns()
        val next = source.copy(id = 3, episode = "2", player = " ALLOHA ", dubbing = "Another studio")
        assertFalse(restarted.isAvailable(next))
        assertTrue(restarted.isAvailable(alternate))
        assertEquals(first.retryAtMs, restarted.restrict(next, 429).retryAtMs)
        assertEquals(listOf("source:alloha"), writes)
        val later = restarted.restrict(alternate)
        assertEquals(first.retryAtMs, restarted.waitingFor(listOf(alternate, next, source))?.retryAtMs)
        now = first.retryAtMs
        assertTrue(restarted.isAvailable(next))
        assertEquals(later.retryAtMs, restarted.waitingFor(listOf(source, alternate))?.retryAtMs)
        now = later.retryAtMs
        assertNull(restarted.waitingFor(listOf(source, alternate)))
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
        val playbacks = resolveDownloadPlaybacks(
            source, listOf(source, alternate), PreferredQuality.Auto, waitingFor = guard::waitingFor,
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
