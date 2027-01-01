package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.EditableCommunityProfile
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.UserProfile

class ProfileEditorCancellationTest {
    private val saved = EditableCommunityProfile(7, "old", null, emptyMap())
    private val edited = saved.copy(about = "new")

    private suspend fun draft(
        onRemove: suspend (ProfileImageKind) -> Unit = { error("Unexpected image change") },
        onSave: suspend () -> Unit = { error("Unexpected profile change") },
    ): ProfileEditorState {
        val state = ProfileEditorState(
            saved.profileId, load = { saved },
            writeImage = { kind, picture ->
                assertNull(picture)
                onRemove(kind)
            },
            writeFields = { original, changed ->
                assertEquals(saved, original)
                assertEquals(edited, changed)
                onSave()
                null
            },
            refresh = { UserProfile(saved.profileId, "Viewer", "") },
        )
        state.runStage()
        state.edit(edited)
        return state
    }

    @Test
    fun leavingBeforeImagePreparationStartsDoesNotBlockTheRetainedDraft() = runBlocking {
        val state = draft()
        val job = Job(coroutineContext[Job])
        val scope = CoroutineScope(coroutineContext + job)
        job.cancelAndJoin()
        var launched = false
        state.prepareImage(scope, ProfileImageKind.Avatar) {
            launched = true
            null
        }
        assertFalse(launched)
        assertReady(state)
    }

    @Test
    fun cancellationDuringImagePreparationUnlocksSaveWithoutAnError() = runBlocking {
        val state = draft()
        val started = CompletableDeferred<Unit>()
        val job = Job(coroutineContext[Job])
        try {
            state.prepareImage(CoroutineScope(coroutineContext + job), ProfileImageKind.Banner) {
                started.complete(Unit)
                awaitCancellation()
            }
            withTimeout(5_000) { started.await() }
            assertFalse(state.canSave)
            assertEquals(ProfileImageKind.Banner, state.preparing)
        } finally {
            job.cancelAndJoin()
        }
        assertReady(state)
    }

    private fun assertReady(state: ProfileEditorState) {
        assertNull(state.preparing)
        assertNull(state.imageError)
        assertTrue(state.images.isEmpty())
        assertEquals(edited, state.draft)
        assertTrue(state.canSave)
    }

    @Test
    fun resumingAnInterruptedSaveDoesNotRemoveTheSamePictureTwice() = runBlocking {
        val removals = mutableListOf<ProfileImageKind>()
        var attempts = 0
        val state = draft(onRemove = { removals += it }) {
            if (++attempts == 1) throw CancellationException("editor detached")
        }
        state.changeImage(ProfileImageKind.Avatar, null)
        state.save()
        assertFailsWith<CancellationException> { state.runStage() }
        assertFalse(state.saveFailed)
        assertEquals(edited, state.draft)
        assertTrue(state.images.isEmpty())

        state.runStage()
        assertEquals(ProfileEditorStage.Refreshing, state.stage)
        assertEquals(saved.profileId, state.runStage()?.id)
        assertEquals(2, attempts)
        assertEquals(listOf(ProfileImageKind.Avatar), removals)
    }
}
