package me.yummydroid.app.ui

import androidx.media3.common.C
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.FallbackOptions
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlaybackHttpException
import me.yummydroid.app.data.PlaybackSessionExpiredException
import me.yummydroid.app.data.PlaybackSessionRestrictedException
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
class PlaybackLoadErrorHandlingPolicyTest {
    @Test
    fun explicitInvalidStreamTokenEndsOnlyTheRejectedSession() {
        fun rejection(reason: String) = IOException(androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
            403, "Forbidden", null, mapOf("x-vd" to listOf(reason)),
            DataSpec(Uri.parse("https://fixture.invalid/media")), byteArrayOf(),
        ))
        val policy = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Alloha)
        val invalid = rejection("stream_token_invalid")
        assertTrue(invalid.isTerminalPlaybackSessionFailure())
        assertEquals(403, invalid.playbackHttpDetails()?.statusCode)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(invalid, 1)))
        assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(invalid, 1)))
        assertEquals(2_000L, policy.getRetryDelayMsFor(errorInfo(rejection("other"), 1)))
    }

    @Test
    fun allohaCountsConsecutiveForbiddenResponsesAfterResumeIoFailureOnlyOnce() {
        val policy = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Alloha)
        policy.getRetryDelayMsFor(taskError(IOException("EOF before resume"), 1, 101))
        for (count in 2..5) {
            val info = taskError(httpError(403), count, 101)
            repeat(2) {
                assertTrue(policy.getRetryDelayMsFor(info) >= 2_000L)
                assertNull(policy.getFallbackSelectionFor(alternatives, info))
            }
        }
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(taskError(httpError(403), 6, 101)))
    }

    @Test
    fun allohaRetryHistoryIsTaskScopedAndConcludedTasksLoseTheirOffset() {
        val policy = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Alloha)
        policy.getRetryDelayMsFor(taskError(IOException("resume"), 1, 101))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(taskError(httpError(403), 5, 102)))
        assertTrue(policy.getRetryDelayMsFor(taskError(httpError(403), 5, 101)) >= 2_000L)
        policy.onLoadTaskConcluded(101)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(taskError(httpError(403), 5, 101)))
    }

    @Test
    fun allohaNonForbiddenFailureAndLoaderCountResetStartNewConsecutiveRun() {
        val policy = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Alloha)
        policy.getRetryDelayMsFor(taskError(httpError(403), 4, 101))
        policy.getRetryDelayMsFor(taskError(IOException("network"), 5, 101))
        assertTrue(policy.getRetryDelayMsFor(taskError(httpError(403), 9, 101)) >= 2_000L)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(taskError(httpError(403), 10, 101)))
        assertEquals(2_000L, policy.getRetryDelayMsFor(taskError(httpError(403), 1, 101)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(taskError(httpError(403), 5, 101)))
        policy.getRetryDelayMsFor(taskError(IOException("network"), 1, 102))
        assertEquals(2_000L, policy.getRetryDelayMsFor(taskError(httpError(403), 1, 102)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(taskError(httpError(403), 5, 102)))
    }

    private fun taskError(error: IOException, count: Int, taskId: Long): LoadErrorInfo = LoadErrorInfo(
        LoadEventInfo.Builder(taskId, DataSpec(Uri.parse("https://fixture.invalid/media")), 0).build(),
        MediaLoadData(C.DATA_TYPE_MEDIA), error, count,
    )

    @Test
    fun cvhAccessCodesStopReusingExpiredCredentialsAndTreatFloodAsRateLimit() {
        val cvh = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Cvh)
        val expired = me.yummydroid.app.data.CvhMediaAccessException(403, 1, null)
        assertTrue(expired.isTerminalPlaybackSessionFailure())
        assertEquals(C.TIME_UNSET, cvh.getRetryDelayMsFor(errorInfo(expired, 1)))
        assertNull(cvh.getFallbackSelectionFor(FallbackOptions(2, 0, 2, 0, false), errorInfo(expired, 1)))
        val flood = me.yummydroid.app.data.CvhMediaAccessException(403, 8, null)
        assertEquals(403, flood.responseCode)
        assertEquals(429, flood.playbackHttpDetails()?.statusCode)
        assertTrue(flood.isPlaybackHttpRestricted())
        assertEquals(C.TIME_UNSET, cvh.getRetryDelayMsFor(errorInfo(flood, 1)))
    }

    private val policy = PlaybackLoadErrorHandlingPolicy()
    private val alternatives = FallbackOptions(2, 0, 2, 0, false)

    @Test
    fun restrictionsNeverRetryOrSwitchTracksAndLocations() {
        for (code in listOf(429)) {
            for (error in listOf(httpError(code), IOException(httpError(code)))) {
                assertTrue(error.isPlaybackHttpRestricted())
                for (attempt in 1..4) {
                    val info = errorInfo(error, attempt)
                    assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info))
                    assertNull(policy.getFallbackSelectionFor(alternatives, info))
                }
            }
        }
    }

    @Test
    fun allohaForbiddenCdnRequestsAllowFourSpacedRetriesThenStop() {
        val policy = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Alloha)
        for (error in listOf(httpError(403), IOException(httpError(403)))) {
            assertFalse(error.isPlaybackHttpRestricted())
            assertEquals(2_000L, policy.getRetryDelayMsFor(errorInfo(error, 1)))
            assertEquals(2_000L, policy.getRetryDelayMsFor(errorInfo(error, 2)))
            for (attempt in 3..4) {
                assertEquals(maxOf(2_000L, minOf((attempt - 1) * 1_000L, 5_000L)),
                    policy.getRetryDelayMsFor(errorInfo(error, attempt)))
            }
        }
        for (error in listOf(httpError(403), IOException(httpError(403)))) {
            for (attempt in listOf(5, 8, Int.MAX_VALUE)) {
                assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(error, attempt)))
                assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(error, attempt)))
            }
        }
        assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(httpError(403), 1)))
    }

    @Test
    fun ordinaryForbiddenResponsesKeepExistingRecoveryForOtherKnownProviders() {
        for (provider in PlaybackProvider.entries.filter { it != PlaybackProvider.Unknown && it != PlaybackProvider.Alloha }) {
            val policy = PlaybackLoadErrorHandlingPolicy(provider)
            assertForbiddenRecovery(provider, policy, httpError(403))
            assertForbiddenRecovery(provider, policy, IOException(httpError(403)))
        }
        assertNull(PlaybackLoadErrorHandlingPolicy().getFallbackSelectionFor(alternatives, errorInfo(httpError(403), 1)))
    }

    private fun assertForbiddenRecovery(
        provider: PlaybackProvider,
        policy: PlaybackLoadErrorHandlingPolicy,
        error: IOException,
    ) {
        val expected = listOf(2_000L, 2_000L, 2_000L, 3_000L, 4_000L, 5_000L, 5_000L, 5_000L)
        val actual = (1..expected.size).map { attempt -> policy.getRetryDelayMsFor(errorInfo(error, attempt)) }
        assertEquals(expected, actual, "$provider, ${error.javaClass.simpleName}")
        assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(error, 1)))
    }

    @Test
    fun nonRetryableParsingFailureIsNotTurnedIntoHttpRetryAndDefaultStarvationThresholdIsKept() {
        val error = androidx.media3.common.ParserException.createForMalformedContainer("fixture", httpError(403))
        for (provider in PlaybackProvider.entries) {
            val policy = PlaybackLoadErrorHandlingPolicy(provider)
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(error, 1)))
            assertEquals(3, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
        }
    }

    @Test
    fun transientErrorsRetryWithoutChangingLocation() {
        val missing = errorInfo(httpError(404), 2)
        assertFalse(missing.exception.isPlaybackHttpRestricted())
        assertNull(policy.getFallbackSelectionFor(alternatives, missing))
        assertEquals(1_000L, policy.getRetryDelayMsFor(errorInfo(IOException("timeout"), 2)))
    }

    @Test
    fun serverDeadlinePrecedesEveryProviderRetryStrategyAndRetriesAreBounded() {
        for (provider in PlaybackProvider.entries) {
            val policy = PlaybackLoadErrorHandlingPolicy(provider, clockMs = { 1_000L })
            for (status in listOf(403, 503)) {
                val error = IOException(PlaybackHttpException(status, 12_000L))
                assertTrue(error.isPlaybackHttpRestricted(1_000L))
                for (attempt in 1..2) {
                    assertEquals(11_000L, policy.getRetryDelayMsFor(errorInfo(error, attempt)))
                    assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(error, attempt)))
                }
                for (attempt in listOf(0, 3, Int.MAX_VALUE)) {
                    assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(error, attempt)))
                    assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(error, attempt)))
                }
            }
        }
    }

    @Test
    fun veryLargeDeadlineCannotOverflowIntoImmediateRetry() {
        val policy = PlaybackLoadErrorHandlingPolicy(PlaybackProvider.Alloha, clockMs = { Long.MIN_VALUE })
        val error = PlaybackHttpException(403, Long.MAX_VALUE)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(error, 1)))
        assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(error, 1)))
    }

    @Test
    fun leaseFailuresRemainTerminalWithoutHttpStatus() {
        for (error in listOf(PlaybackSessionExpiredException(), PlaybackSessionRestrictedException(403, null))) {
            assertTrue(IOException(error).isTerminalPlaybackSessionFailure())
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(error, 1)))
            assertNull(policy.getFallbackSelectionFor(alternatives, errorInfo(error, 1)))
        }
        assertFalse(IOException("timeout").isTerminalPlaybackSessionFailure())
    }

    @Test
    fun wrapperDeadlineIsNotDiscardedForNestedOrdinaryHttpFailure() {
        val wrapper = PlaybackHttpException(503, 12_000L).apply { initCause(PlaybackHttpException(403)) }
        assertEquals(12_000L, wrapper.playbackHttpDetails(1_000L)?.retryAtEpochMs)
        assertTrue(wrapper.isPlaybackHttpRestricted(1_000L))
        val rateLimited = PlaybackHttpException(429).apply { initCause(PlaybackHttpException(503, 120_000L)) }
        assertEquals(429, rateLimited.playbackHttpDetails(1_000L)?.statusCode)
        assertEquals(120_000L, rateLimited.playbackHttpDetails(1_000L)?.retryAtEpochMs)
    }

    // These policies only inspect exception/errorCount, not Android-backed event metadata.
    private fun errorInfo(error: IOException, attempt: Int) = taskError(error, attempt, LoadEventInfo.getNewId())

    private fun httpError(code: Int) = PlaybackErrorFixtures.httpError(code)
}
