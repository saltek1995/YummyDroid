package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import me.yummydroid.app.data.PlaybackHttpException
import me.yummydroid.app.data.PlaybackSessionExpiredException
import me.yummydroid.app.data.PlaybackSessionRestrictedException
import me.yummydroid.app.data.ProviderVideoUnavailable
import me.yummydroid.app.data.VideoVariant

class PlaybackRecoveryTest {
    @Test
    fun explicitProviderRefusalDoesNotRetryOrSearchForAnAlternative() {
        val refusal = ProviderVideoUnavailable()
        val failure = assertNotNull(IllegalStateException(refusal).playbackResolutionFailure())
        val recovery = PlaybackRecovery { 0L }
        assertEquals(RecoveryStep.Stop(refusal.message), recovery.afterFailure(video(), failure, offline = false))
        assertEquals(2_000L, recovery.consumeAttempt(video(), unavailable))
    }

    private val unavailable = PlaybackFailure(PlaybackFailureKind.SourceUnavailable)

    @Test
    fun resolverOnlyRetriesRecognizedTransientFailuresAndSharesTheEngineBudget() {
        val recovery = PlaybackRecovery { 1_000L }
        for (error in listOf(
            IllegalStateException("Invalid media"), PlaybackHttpException(403), PlaybackHttpException(404),
            ProviderVideoUnavailable(),
        )) {
            assertTrue(recovery.afterFailure(video(), error.playbackResolutionFailure(), false) is RecoveryStep.Stop)
        }
        val busy = IllegalStateException(PlaybackHttpException(503, 7_000L)).playbackResolutionFailure()
        recovery.recordRestriction(video(), busy)
        assertEquals(RecoveryStep.Retry(6_000L), recovery.afterFailure(video(), busy, false))
        assertTrue(recovery.afterFailure(video(), unavailable, false) is RecoveryStep.Stop)
        recovery.resetAttempts()
        val timeout = java.net.SocketTimeoutException().playbackResolutionFailure()
        assertEquals(RecoveryStep.Retry(6_000L), recovery.afterFailure(video(), timeout, false))
    }

    @Test
    fun aSessionRejectionMayRefreshButCannotReuseCredentialsOnAMirror() {
        val expired = assertNotNull(PlaybackSessionExpiredException().playbackSourceFailure())
        assertTrue(!expired.isTransientSourceFailure)
        val recovery = PlaybackRecovery { 0L }
        assertEquals(RecoveryStep.Retry(2_000L), recovery.afterFailure(video(), expired, false))
        val restricted = assertNotNull(IllegalStateException(PlaybackSessionRestrictedException(429, 9_000L))
            .playbackSourceFailure())
        assertTrue(!restricted.isTransientSourceFailure)
        assertTrue(recovery.afterFailure(video(), restricted, false) is RecoveryStep.Stop)
        assertEquals(9_000L, recovery.remainingCooldownMs(video()))
    }

    @Test
    fun nestedRestrictionsKeepTheRateLimitAndTheLongestDeadline() {
        val failure = PlaybackHttpException(503, 8_000L).apply {
            initCause(PlaybackHttpException(429, 5_000L))
        }.playbackResolutionFailure()
        assertEquals(429, failure.httpStatusCode)
        assertEquals(8_000L, failure.retryAtEpochMs)
        assertTrue(!failure.isTransientSourceFailure)
        val rejected = playbackHttpFailure(403, mapOf("x-vd" to listOf("stream_token_invalid")), 1_000L)
        assertTrue(rejected.sessionRejected)
        assertTrue(!rejected.isTransientSourceFailure)
    }

    @Test
    fun errorsExposeStatusAndShortReasonsWithoutRequestDetails() {
        for (detail in listOf("https://media.test/a?token=secret", "Authorization Bearer private",
            "Cookie private", "password 123", "C:\\private\\movie.mp4", "error\ncredentials", "a".repeat(257))) {
            assertNull(detail.safePlaybackMessage())
            assertNull(IllegalArgumentException(detail).playbackResolutionFailure().safeMessage())
            assertEquals("HTTP 403", unavailable.copy(message = detail, httpStatusCode = 403).safeMessage())
        }
        assertEquals("Ошибка источника", " Ошибка источника ".safePlaybackMessage())
    }

    @Test
    fun healthyMinuteOfAdvancingPlaybackReplenishesAttempt() {
        var now = 1_000L
        val recovery = PlaybackRecovery { now }
        val video = video()
        assertEquals(2_000L, recovery.consumeAttempt(video, unavailable))
        recovery.observeProgress(video, 0L)
        repeat(4) { index ->
            now += 15_000L
            recovery.observeProgress(video, (index + 1) * 15_000L)
        }
        assertEquals(2_000L, recovery.consumeAttempt(video, unavailable))
        assertNull(recovery.consumeAttempt(video, unavailable))
    }

    @Test
    fun pausedPlaybackShortHealthyPeriodAndSeekCannotReplenishAttempt() {
        var now = 1_000L
        val recovery = PlaybackRecovery { now }
        val video = video()
        recovery.consumeAttempt(video, unavailable)
        recovery.observeProgress(video, 0L)
        repeat(4) {
            now += 15_000L
            recovery.observeProgress(video, 0L)
        }
        assertNull(recovery.consumeAttempt(video, unavailable))
        recovery.observeProgress(video, 0L)
        now += 15_000L
        recovery.observeProgress(video, 15_000L)
        now += 15_000L
        recovery.observeProgress(video, 615_000L)
        repeat(3) { index ->
            now += 15_000L
            recovery.observeProgress(video, 615_000L + (index + 1) * 15_000L)
        }
        assertNull(recovery.consumeAttempt(video, unavailable))
    }

    @Test
    fun rateLimitAppliesAcrossEpisodesButNotOtherProviders() {
        val recovery = PlaybackRecovery { 1_000L }
        val video = video()
        assertNull(recovery.consumeAttempt(video, PlaybackFailure(
            PlaybackFailureKind.SourceUnavailable, httpStatusCode = 429, retryAtEpochMs = 120_000L)))
        recovery.resetAttempts()
        assertEquals(119_000L, recovery.remainingCooldownMs(video.copy(episode = "2", animeId = 20)))
        assertEquals(0L, recovery.remainingCooldownMs(video(player = "Kodik")))
    }

    @Test
    fun providerAliasesAndMaximumDeadlineAreSupported() {
        val recovery = PlaybackRecovery { 0L }
        val alias = video(player = "CDNVideoHub")
        assertEquals(2_000L, recovery.consumeAttempt(alias, unavailable))
        recovery.consumeAttempt(alias, PlaybackFailure(
            PlaybackFailureKind.SourceUnavailable, httpStatusCode = 503, retryAtEpochMs = Long.MAX_VALUE))
        val message = assertNotNull(recovery.cooldownMessage(alias))
        assertTrue(message.contains("9223372036854776"))
    }

    @Test
    fun forbiddenResponseUsesCooldownOnlyWhenServerSuppliesDeadline() {
        val ordinary = PlaybackRecovery { 1_000L }
        assertEquals(2_000L, ordinary.consumeAttempt(video(), PlaybackFailure(
            PlaybackFailureKind.SourceUnavailable, httpStatusCode = 403)))
        val restricted = PlaybackRecovery { 1_000L }
        assertNull(restricted.consumeAttempt(video(), PlaybackFailure(
            PlaybackFailureKind.SourceUnavailable, httpStatusCode = 403, retryAtEpochMs = 120_000L)))
        assertEquals(119_000L, restricted.remainingCooldownMs(video()))
    }

    @Test
    fun leavingThePlayerCancelsThePendingRetryBeforeItCanReload() = kotlinx.coroutines.runBlocking {
        val recovery = PlaybackRecovery { 0L }
        var checks = 0
        var reload = false
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            reload = recovery.awaitRetry(video(), RecoveryStep.Retry(30_000), isCurrent = { checks++; true })
        }
        assertTrue(pending.isActive)
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        assertEquals(1, checks)
        assertEquals(false, reload)
    }

    @Test
    fun retriesRespectAnExtendedDeadlineAndDiscardAReplacedRequest() = kotlinx.coroutines.runBlocking {
        var now = 0L
        val recovery = PlaybackRecovery { now }
        val step = recovery.afterFailure(video(), unavailable, false) as RecoveryStep.Retry
        val waits = mutableListOf<Long>()
        assertTrue(recovery.awaitRetry(video(), step, { true }) {
            waits += it
            now += it
            if (waits.size == 1) {
                val restricted = unavailable.copy(httpStatusCode = 429, retryAtEpochMs = 7_000L)
                assertTrue(recovery.afterFailure(video(), restricted, false) is RecoveryStep.Stop)
            }
        })
        assertEquals(listOf(2_000L, 5_000L), waits)
        var current = true
        assertTrue(!recovery.awaitRetry(video(), step, { current }) { current = false })
        assertTrue(recovery.afterFailure(video(), unavailable, true) is RecoveryStep.Stop)
    }

    @Test
    fun exhaustedRetryStopsOnTheSelectedStreamUntilAnExplicitRetry() {
        val recovery = PlaybackRecovery { 0L }
        val selected = video()
        val failure = unavailable.copy(message = "Failed to load")
        assertEquals(RecoveryStep.Retry(2_000L), recovery.afterFailure(selected, failure, false))
        assertEquals(RecoveryStep.Stop(failure.message), recovery.afterFailure(selected, failure, false))
        recovery.resetAttempts()
        assertEquals(RecoveryStep.Retry(2_000L), recovery.afterFailure(selected, failure, false))
        assertEquals(RecoveryStep.Stop(null), recovery.afterFailure(selected, PlaybackFailure(PlaybackFailureKind.PlayerError), false))
    }

    @Test
    fun unnamedSourcesUseTheFrameAddressThenTheIndexWhenNoVideoIdIsAvailable() {
        val first = video("").copy(id = 0, playerId = 0, url = "/embed/one#start", index = 1)
        assertTrue(first.matchesSourceSelectionKey("/embed/one"))
        assertTrue(first.hasSamePlaybackSourceAs(first.copy(url = "/embed/one#later")))
        val unavailable = first.copy(url = "")
        assertTrue(unavailable.matchesSourceSelectionKey("index:1"))
        assertTrue(!unavailable.hasSamePlaybackSourceAs(unavailable.copy(index = 2)))
        assertTrue(!unavailable.copy(index = 0).matchesSourceSelectionKey("index:1"))
    }

    private fun video(player: String = "Alloha") = VideoVariant(
        id = 1, animeId = 10, player = player, dubbing = "Voice", episode = "1",
        url = "https://${player.lowercase()}.test/1", index = 1, durationSeconds = 1400, views = 0,
    )
}
