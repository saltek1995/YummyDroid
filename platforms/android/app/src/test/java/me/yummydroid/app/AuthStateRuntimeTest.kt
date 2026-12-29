package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.UserProfile
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthStateRuntimeTest {
    @Test
    fun lateRejectionCannotEndANewerSignInForTheSameViewer() {
        val profile = UserProfile(42, "Viewer", "")
        val state = YummyDroidUiState().withSignedInProfile(profile)
        val revision = state.contentSessionRevision
        assertTrue(state.canEndRejectedSession(profile.id, revision))
        assertFalse(state.canEndRejectedSession(84, revision))
        assertFalse(state.withSignedInProfile(profile).canEndRejectedSession(profile.id, revision))
        assertFalse(state.copy(auth = state.auth.copy(loading = true)).canEndRejectedSession(profile.id, revision))
        assertFalse(state.withEndedProfileSession(state.settings).canEndRejectedSession(profile.id, revision))
    }

    @Test
    fun dismissingSignInCancelsTheRequestAndPreventsLateCommit() {
        val request = Job()
        val attempt = LoginAttempt().apply { job = request }
        assertTrue(attempt.cancel())
        assertTrue(request.isCancelled)
        assertFailsWith<CancellationException> { attempt.beforeCommit() }
        assertFalse(attempt.cancel())
    }

    @Test
    fun dismissingAnOldDialogDoesNotCancelANewerAuthOperation() = runBlocking {
        val operations = LatestStateOperationCoordinator()
        val attempt = LoginAttempt()
        attempt.job = operations.launchLatest(this) { awaitCancellation() }
        val replacement = operations.launchLatest(this) { }
        assertTrue(attempt.cancel())
        replacement.join()
        assertFalse(replacement.isCancelled)
    }

    @Test
    fun dismissalAfterTheCommitCheckCannotInterruptPublication() {
        val request = Job()
        val attempt = LoginAttempt().apply { job = request }
        attempt.beforeCommit()
        assertFalse(attempt.cancel())
        assertTrue(request.isActive)
        request.complete()
    }
}
