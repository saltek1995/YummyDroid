package me.yummydroid.app

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.CaptchaRequiredException

class ClientVerificationTest {
    @Test
    fun onlyTheOriginalActionResumesOnceAndOnlyAfterAnAnswer() = runBlocking {
        val original = CaptchaRequiredException("verify")
        val owner = Any()
        val events = mutableListOf<String>()
        val verification = ClientVerification<Any>(
            this, { challenge, answer ->
                assertTrue(challenge === original)
                events += answer
            }, { events += "clear" }, { _, _ -> events += "present" },
        )
        assertFalse(verification.request(IOException("offline")) { error("Network failure is not a challenge") })
        assertTrue(verification.request(original, owner) { events += "resume" })
        assertFalse(verification.request(CaptchaRequiredException("other")) { error("Wrong action") })
        verification.answer(" ")
        assertTrue(verification.owner === owner)
        verification.answer("checked")
        verification.answer("duplicate")
        assertNull(verification.owner)
        assertEquals(listOf("clear", "present", "checked", "resume"), events)
    }

    @Test
    fun passwordLoginRequiresAnAnswerAndTheOriginalAttempt() = runBlocking {
        val challenge = CaptchaRequiredException("verify")
        var current = true
        var retries = 0
        val verification = ClientVerification<Any>(
            this, { failure, answer -> assertTrue(failure === challenge && answer == "confirmed") },
            { assertTrue(retries <= 1) }, { _, nonce -> assertTrue(nonce > 0) },
        )
        fun result(failure: Throwable, request: CaptchaRetry?) =
            failure.loginVerification(request, { current }) { retries++ }
        assertEquals(LoginVerification.NotRequested, result(IOException("network"), null))
        assertEquals(LoginVerification.WebsiteRequired, result(challenge, null))
        assertEquals(LoginVerification.AwaitingAnswer, result(challenge, verification::requestFromScreen))
        assertEquals(LoginVerification.NotRequested, result(challenge, verification::requestFromScreen))
        current = false
        verification.answer("confirmed")
        assertEquals(0, retries)
        current = true
        assertEquals(LoginVerification.AwaitingAnswer, result(challenge, verification::requestFromScreen))
        verification.answer("confirmed")
        verification.answer("confirmed")
        assertEquals(1, retries)
    }

    @Test
    fun leavingAFormWhileVerifyingDoesNotKeepTheAnswerForTheNextSubmission() = runBlocking {
        var answer: String? = null
        val verification = ClientVerification<Any>(
            this, { _, response -> answer = response }, { answer = null }, { _, _ -> },
        )
        verification.requestFromScreen(CaptchaRequiredException("verify")) {
            assertEquals("checked", answer)
            // The screen is gone, so no HTTP call consumes this answer.
        }
        verification.answer("checked")
        assertNull(answer)
    }

    @Test
    fun cancellationDropsTheActionAndClearsUnconsumedAnswers() = runBlocking {
        val opened = mutableListOf<Long>()
        var answer: String? = "stale"
        val verification = ClientVerification<Any>(
            this, { _, response -> answer = response }, { answer = null }, { _, id -> opened += id },
        )
        verification.request(CaptchaRequiredException("first")) { error("Viewer changed") }
        verification.cancel()
        verification.answer("late")
        assertNull(answer)
        verification.request(CaptchaRequiredException("second")) { }
        verification.answer("done")
        assertEquals("done", answer)
        verification.cancel()
        assertNull(answer)
        assertEquals(listOf(1L, 2L), opened)
    }
}
