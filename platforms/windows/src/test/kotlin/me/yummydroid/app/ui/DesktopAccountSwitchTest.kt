package me.yummydroid.app.ui

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopAccountSwitchTest {
    @get:Rule val temporary = TemporaryFolder()
    private val alice = UserProfile(1, "Alice", "")
    private val bob = UserProfile(2, "Bob", "")

    @Test
    fun rememberedAccountsSwitchBothWaysAndKeepTheirOwnLocalData() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf) { profileReply(it) }
        state.start()
        state.login(alice, "alice-token", remember = true)
        val aliceSession = state.sessionRevision
        val favorite = UserAnimeMark(isFavorite = true)
        state.markChanged(aliceSession, 10, favorite)
        assertEquals(mapOf(10L to favorite), state.viewerMarks)
        shelf.save(alice.id, progress(10))
        state.changeSync(true)
        state.login(bob, "bob-token", remember = true)
        state.markChanged(aliceSession, 10, favorite)
        assertTrue(state.viewerMarks.isEmpty())
        state.markChanged(state.sessionRevision, 20, favorite)
        assertEquals(mapOf(20L to favorite), state.viewerMarks)
        shelf.save(bob.id, progress(20))
        state.switchAccount(alice.id, state.sessionRevision)
        assertEquals(alice, state.profile)
        assertEquals("alice-token", state.token)
        assertTrue(state.viewerMarks.isEmpty())
        assertEquals(listOf(10L), state.history.map { it.anime.id })
        assertTrue(state.sync)
        state.switchAccount(bob.id, state.sessionRevision)
        assertEquals(bob, state.profile)
        assertTrue(state.viewerMarks.isEmpty())
        assertEquals(listOf(20L), state.history.map { it.anime.id })
        assertFalse(state.sync)
        assertEquals(listOf(alice.id, bob.id), state.savedAccounts.map { it.id }.sorted())
    }

    @Test
    fun guestModeSurvivesRestartWithoutDiscardingSavedAccounts() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        state(shelf) { profileReply(it) }.also {
            it.start()
            it.login(alice, "alice-token", remember = true)
            it.enterGuest(it.sessionRevision)
            assertNull(it.profile)
            assertNull(it.token)
            assertEquals(listOf(alice.id), it.savedAccounts.map { account -> account.id })
        }

        val restored = state(shelf) { profileReply(it) }
        restored.start()
        assertNull(restored.profile)
        assertNull(restored.token)
        assertEquals(listOf(alice.id), restored.savedAccounts.map { it.id })
    }

    @Test
    fun restartRestoresTheRememberedActiveAccount() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        state(shelf) { profileReply(it) }.also {
            it.start()
            it.login(alice, "alice-token", remember = true)
            it.login(bob, "bob-token", remember = true)
        }

        val restored = state(shelf) { profileReply(it) }
        restored.start()
        assertEquals(bob, restored.profile)
        assertEquals("bob-token", restored.token)
        assertTrue(restored.rememberSession)
    }

    @Test
    fun offlineStartRestoresOnlyTheActiveViewerWithoutCheckingOrSwitchingCredentials() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val saved = shelf.accounts.update {
            DesktopVaultState(
                entries = listOf(
                    DesktopSavedLogin(alice.id, alice.nickname, "alice-token"),
                    DesktopSavedLogin(bob.id, bob.nickname, "bob-token"),
                ),
                activeId = bob.id,
            )
        }
        shelf.save(alice.id, progress(10))
        shelf.save(bob.id, progress(20))
        val restored = offlineState(shelf)
        restored.start()
        val revision = restored.sessionRevision
        restored.recheckSiteSession(revision)?.join()
        val attempt = runCatching { restored.switchAccount(alice.id, revision) }
        assertTrue(attempt.exceptionOrNull() is DesktopAccountProblem)
        assertEquals(revision, restored.sessionRevision)
        assertEquals(bob, restored.profile)
        assertEquals("bob-token", restored.token)
        assertEquals(listOf(20L), restored.history.map { it.anime.id })
        assertTrue(restored.rememberSession)
        assertEquals(saved, shelf.accounts.read())
    }

    @Test
    fun guestAndUnownedLegacyCredentialsStayInactiveOffline() = runBlocking {
        val guest = DesktopShelf(temporary.newFolder())
        guest.accounts.update {
            DesktopVaultState(entries = listOf(DesktopSavedLogin(alice.id, alice.nickname, "alice-token")))
        }
        checkInactiveOffline(guest)

        val legacy = DesktopShelf(temporary.newFolder())
        legacy.saveToken("legacy-token")
        checkInactiveOffline(legacy) {
            val attempt = runCatching { restoreLegacy(sessionRevision) }
            assertTrue(attempt.exceptionOrNull() is DesktopAccountProblem)
        }
    }

    private suspend fun CoroutineScope.checkInactiveOffline(
        shelf: DesktopShelf,
        afterStart: suspend DesktopState.() -> Unit = {},
    ) {
        val before = shelf.accounts.read()
        val restored = offlineState(shelf)
        restored.start()
        restored.afterStart()
        assertNull(restored.profile)
        assertNull(restored.token)
        assertNull(restored.accountEdits)
        assertEquals(before, shelf.accounts.read())
    }

    @Test
    fun forgettingAnInactiveAccountKeepsTheActiveSession() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf) { profileReply(it) }
        state.start()
        state.login(alice, "alice-token", remember = true)
        state.login(bob, "bob-token", remember = true)
        state.forgetAccount(alice.id, state.sessionRevision)

        assertEquals(bob, state.profile)
        assertEquals("bob-token", state.token)
        assertEquals(listOf(bob.id), state.savedAccounts.map { it.id })
        assertEquals("bob-token", shelf.token())
    }

    @Test
    fun logoutForgetsOnlyTheOutgoingAccount() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf) { profileReply(it) }
        state.start()
        state.login(alice, "alice-token", remember = true)
        state.login(bob, "bob-token", remember = true)
        state.logout()

        assertNull(state.profile)
        assertNull(state.token)
        assertEquals(listOf(alice.id), state.savedAccounts.map { it.id })
        assertNull(shelf.token())
    }

    @Test
    fun logoutFromTemporaryLoginForgetsTheOlderSavedLoginButGuestModeKeepsIt() = runBlocking {
        for (logout in listOf(false, true)) {
            val shelf = DesktopShelf(temporary.newFolder())
            val state = state(shelf, ::profileReply)
            state.start()
            state.login(bob, "bob-token", remember = true)
            state.login(alice, "saved-alice", remember = true)
            state.login(alice, "temporary-alice", remember = false)
            assertFalse(state.rememberSession)

            if (logout) state.logout() else state.enterGuest(state.sessionRevision)

            assertNull(state.profile)
            assertNull(state.token)
            val saved = shelf.accounts.read()
            assertNull(saved.activeId)
            assertEquals("bob-token", saved.entries.single { it.id == bob.id }.token)
            assertEquals(if (logout) null else "saved-alice", saved.entries.find { it.id == alice.id }?.token)
            assertEquals(saved.entries.map { it.id }, state.savedAccounts.map { it.id })
        }
    }

    @Test
    fun logoutFromTemporaryLoginPreservesAnUnseenReplacementAndItsActiveSelection() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, ::profileReply)
        state.start()
        state.login(alice, "saved-alice", remember = true)
        state.login(alice, "temporary-alice", remember = false)
        val replacement = shelf.accounts.update { live ->
            live.copy(entries = listOf(live.entries.single().copy(token = "new-alice")), activeId = alice.id)
        }

        state.logout()

        assertNull(state.profile)
        assertNull(state.token)
        assertEquals(replacement, shelf.accounts.read())
        assertEquals(listOf(alice.id), state.savedAccounts.map { it.id })
    }

    @Test
    fun sameAccountLoginHonorsBothRememberChoicesAndOnlyActivatesARememberedIncomingLogin() = runBlocking {
        for (rememberOutgoing in listOf(false, true)) for (rememberIncoming in listOf(false, true)) {
            val shelf = DesktopShelf(temporary.newFolder())
            val state = state(shelf, ::profileReply)
            state.start()
            state.login(alice, "saved", remember = true)
            state.login(alice, "outgoing", remember = false)
            state.login(alice, "incoming", remember = rememberIncoming, rememberOutgoing = rememberOutgoing)

            val expected = when {
                rememberIncoming -> "incoming"
                rememberOutgoing -> "outgoing"
                else -> "saved"
            }
            val saved = shelf.accounts.read()
            assertEquals(expected, saved.entries.single().token)
            assertEquals(if (rememberIncoming) alice.id else null, saved.activeId)
            assertEquals("incoming", state.token)
            assertEquals(rememberIncoming, state.rememberSession)
        }
    }

    @Test
    fun sameAccountOutgoingOptInCannotOverwriteAnUnseenReplacement() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, ::profileReply)
        state.start()
        state.login(alice, "outgoing", remember = false)
        val revision = state.sessionRevision
        val replacement = shelf.accounts.update {
            it.copy(entries = listOf(DesktopSavedLogin(alice.id, alice.nickname, "other")), activeId = alice.id)
        }

        val failure = runCatching {
            state.login(alice, "incoming", remember = false, rememberOutgoing = true)
        }.exceptionOrNull()

        assertTrue(failure is DesktopAccountProblem)
        assertEquals(revision, state.sessionRevision)
        assertEquals("outgoing", state.token)
        assertEquals(replacement, shelf.accounts.read())
    }

    @Test
    fun sessionOnlyOutgoingLoginIsSavedOnlyWithExplicitOptIn() = runBlocking {
        for (rememberOutgoing in listOf(false, true)) {
            val shelf = DesktopShelf(temporary.newFolder())
            val state = state(shelf) { profileReply(it) }
            state.start()
            state.login(alice, "alice-token", remember = false)
            state.login(bob, "bob-token", remember = true, rememberOutgoing = rememberOutgoing)
            val expected = if (rememberOutgoing) listOf(bob.id, alice.id) else listOf(bob.id)
            assertEquals(expected, state.savedAccounts.map { it.id })
            assertEquals("bob-token", shelf.token())
        }
    }

    @Test
    fun passwordRotationUpdatesRememberedTokenButNotSessionOnlyToken() = runBlocking {
        val rememberedShelf = DesktopShelf(temporary.newFolder())
        val remembered = state(rememberedShelf) { profileReply(it) }
        remembered.start()
        remembered.login(alice, "old", remember = true)
        remembered.passwordChanged(remembered.sessionRevision, "new")
        assertEquals("new", rememberedShelf.token())

        val temporaryShelf = DesktopShelf(temporary.newFolder())
        val sessionOnly = state(temporaryShelf) { profileReply(it) }
        sessionOnly.start()
        sessionOnly.login(alice, "old", remember = false)
        sessionOnly.passwordChanged(sessionOnly.sessionRevision, "new")
        assertNull(temporaryShelf.token())
        assertEquals("new", sessionOnly.token)
    }

    @Test
    fun legacyTokenMigratesOnlyAfterItsProfileIsRestored() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.saveToken("alice-token")
        val state = state(shelf) { profileReply(it) }
        state.start()
        assertEquals(alice.id, state.profile?.id)
        assertEquals(listOf(alice.id), state.savedAccounts.map { it.id })
        assertEquals("alice-token", shelf.accounts.read().entries.single().token)
        assertNull(shelf.accounts.read().legacy)
    }

    @Test
    fun transientLegacyRestoreKeepsTheLegacyTokenForRetry() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.saveToken("temporary")
        val unavailable = java.util.concurrent.atomic.AtomicBoolean(true)
        val state = state(shelf) { request ->
            if (unavailable.get()) response(request, 503, "{}") else profileReply(request)
        }
        state.start()
        assertTrue(state.hasLegacyLogin)
        assertEquals("temporary", shelf.accounts.read().legacy)
        assertTrue(state.savedAccounts.isEmpty())
        unavailable.set(false)
        state.restoreLegacy(state.sessionRevision)
        assertEquals(alice.id, state.profile?.id)
        assertEquals("temporary", shelf.accounts.read().entries.single().token)
        assertFalse(state.hasLegacyLogin)
    }

    @Test
    fun rejectedAndMismatchedLoginsAreRemovedButAnUncertainStartupRetainsTheActiveViewer() = runBlocking {
        fun saved(id: Long, token: String) = DesktopSavedLogin(id, "Saved", token)
        val deniedShelf = DesktopShelf(temporary.newFolder())
        deniedShelf.accounts.update { it.copy(entries = listOf(saved(alice.id, "denied")), activeId = alice.id) }
        val denied = state(deniedShelf) { request -> response(request, 401, "{}") }
        denied.start()
        assertTrue(denied.savedAccounts.isEmpty())

        val retryShelf = DesktopShelf(temporary.newFolder())
        retryShelf.accounts.update { it.copy(entries = listOf(saved(alice.id, "later")), activeId = alice.id) }
        val retry = state(retryShelf) { request -> response(request, 503, "{}") }
        retry.start()
        assertEquals(listOf(alice.id), retry.savedAccounts.map { it.id })
        assertEquals(alice.id, retry.profile?.id)
        assertEquals("later", retry.token)

        val mismatchShelf = DesktopShelf(temporary.newFolder())
        mismatchShelf.accounts.update { it.copy(entries = listOf(saved(alice.id, "wrong")), activeId = alice.id) }
        val mismatch = state(mismatchShelf) { request -> response(request, 200, "{\"response\":{\"id\":2,\"nickname\":\"Bob\"}}") }
        mismatch.start()
        assertNull(mismatch.profile)
        assertFalse(mismatch.savedAccounts.any { it.id == alice.id })
    }

    @Test
    fun outagesCannotSwitchToAnotherSavedAccountOrConsumeGuestConsent() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val initial = state(shelf, ::profileReply)
        initial.start()
        initial.login(alice, "alice-token", remember = true)
        initial.login(bob, "bob-token", remember = true)
        val restored = state(shelf) { response(it, 503, "{}") }
        restored.start()
        assertEquals(bob.id, restored.profile?.id)
        assertNull(restored.guestOffer)
        val attempt = runCatching { restored.switchAccount(alice.id, restored.sessionRevision) }
        assertTrue(attempt.exceptionOrNull() is DesktopAccountProblem)
        assertEquals(bob.id, restored.profile?.id)
        assertEquals(bob.id, shelf.accounts.read().activeId)
    }

    @Test
    fun forgetCurrentRetainsLiveSessionAndDoesNotSaveLaterPasswordOrProfileChanges() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, ::profileReply)
        state.start()
        state.login(alice, "initial", remember = true)
        val revision = state.sessionRevision
        state.forgetAccount(alice.id, revision)
        assertFalse(state.rememberSession)
        assertEquals(alice, state.profile)
        assertEquals("initial", state.token)
        state.profileEdited(revision, alice.copy(nickname = "Changed"))
        state.passwordChanged(revision, "replacement")
        assertTrue(shelf.accounts.read().entries.isEmpty())
        assertEquals("replacement", state.token)
        state.rememberCurrent(state.sessionRevision)
        assertEquals(DesktopSavedLogin(1, "Changed", "replacement"), shelf.accounts.read().entries.single())
        state.profileEdited(state.sessionRevision, alice.copy(nickname = "New name"))
        withTimeout(5_000) { while (state.savedAccounts.single().nickname != "New name") delay(1) }
        assertEquals("New name", shelf.accounts.read().entries.single().nickname)
        state.passwordChanged(state.sessionRevision, null)
        assertNull(state.profile)
        assertTrue(shelf.accounts.read().entries.isEmpty())
    }

    @Test
    fun delayedValidationCannotUndoLogoutForgetOrRotation() = runBlocking {
        checkDelayedSwitch("logout", expectedViewer = null) { state, _, _ -> state.logout() }
        val forgotten = checkDelayedSwitch("forget") { state, _, revision -> state.forgetAccount(alice.id, revision) }
        assertFalse(forgotten.vault.entries.any { it.id == alice.id })
        val rotated = checkDelayedSwitch("rotate") { state, _, revision -> state.passwordChanged(revision, "new-bob") }
        assertEquals("new-bob", rotated.state.token)
        checkReplacedLogin(rejected = false)
        checkReplacedLogin(rejected = true)
    }

    private data class SwitchResult(val state: DesktopState, val vault: DesktopVaultState)

    private suspend fun CoroutineScope.checkReplacedLogin(rejected: Boolean) {
        val result = checkDelayedSwitch("replace (rejected=$rejected)", rejected = rejected) { _, shelf, _ ->
            shelf.accounts.update { live ->
                live.copy(entries = live.entries.map { if (it.id == alice.id) it.copy(token = "new-alice") else it })
            }
        }
        assertEquals("new-alice", result.vault.entries.single { it.id == alice.id }.token)
    }

    private suspend fun CoroutineScope.checkDelayedSwitch(
        change: String,
        expectedViewer: Long? = bob.id,
        rejected: Boolean = false,
        mutate: suspend (DesktopState, DesktopShelf, Long) -> Unit,
    ): SwitchResult {
        val shelf = DesktopShelf(temporary.newFolder())
        val arrived = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val state = state(shelf) { request ->
            arrived.complete(Unit)
            check(finish.await(5, TimeUnit.SECONDS))
            if (rejected) response(request, 401, "{}") else profileReply(request)
        }
        state.start()
        state.login(alice, "alice-token", remember = true)
        state.login(bob, "bob-token", remember = true)
        val revision = state.sessionRevision
        val pending = async {
            runCatching { state.switchAccount(alice.id, revision) }.exceptionOrNull()
        }
        try {
            withTimeout(5_000) { arrived.await() }
            mutate(state, shelf, revision)
        } finally {
            finish.countDown()
        }
        assertTrue(change, pending.await() is DesktopAccountProblem)
        assertEquals(change, expectedViewer, state.profile?.id)
        val live = shelf.accounts.read()
        assertEquals(change, state.profile?.id, live.activeId)
        return SwitchResult(state, live)
    }

    @Test
    fun cancelledValidationLeavesTheExistingLoginAndNavigationAlone() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val arrived = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val state = state(shelf) { request ->
            arrived.complete(Unit)
            check(finish.await(5, TimeUnit.SECONDS))
            profileReply(request)
        }
        state.start()
        state.login(alice, "alice-token", remember = true)
        state.login(bob, "bob-token", remember = true)
        state.panel = DesktopPanel.Profile
        val before = shelf.accounts.read()
        val pending = launch { state.switchAccount(alice.id, state.sessionRevision) }
        try {
            withTimeout(5_000) { arrived.await() }
            pending.cancel()
        } finally {
            finish.countDown()
        }
        pending.cancelAndJoin()
        assertEquals(before, shelf.accounts.read())
        assertEquals(bob, state.profile)
        assertEquals(DesktopPanel.Profile, state.panel)
    }

    @Test
    fun oldLoginAndSyncCallbacksCannotWriteIntoANewerViewer() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf, ::profileReply)
        state.start()
        state.login(alice, "alice-token", remember = true)
        val revision = state.sessionRevision
        state.message = "Previous account"
        val switching = async(start = CoroutineStart.UNDISPATCHED) {
            state.login(bob, "bob-token", remember = true)
        }
        state.changeSync(true, revision)
        switching.await()
        val failed = runCatching { state.login(alice, "stale", true, revision) }.exceptionOrNull()
        assertTrue(failed is DesktopAccountProblem)
        assertEquals(bob, state.profile)
        assertFalse(shelf.syncEnabled(bob.id))
        assertFalse(state.sync)
        assertNull(state.message)
        assertEquals("bob-token", shelf.token())
    }

    @Test
    fun storageFailureDoesNotSilentlyChangeTheCurrentViewerOrDestroyAnUnreadableVault() = runBlocking {
        val directory = temporary.newFolder()
        val shelf = DesktopShelf(directory)
        val state = state(shelf, ::profileReply)
        state.start()
        state.login(alice, "alice-token", remember = true)
        val vault = File(directory, "accounts.dpapi")
        val damaged = byteArrayOf(21, 12, 4)
        vault.writeBytes(damaged)
        val failed = runCatching { state.login(bob, "bob-token", remember = true) }.exceptionOrNull()
        assertTrue(failed is DesktopAccountProblem)
        assertEquals(alice, state.profile)
        assertTrue(vault.readBytes().contentEquals(damaged))
        val fresh = state(shelf, ::profileReply)
        fresh.start()
        assertNull(fresh.profile)
        assertTrue(fresh.accountNotice != null)
        assertTrue(vault.readBytes().contentEquals(damaged))
    }

    private fun CoroutineScope.offlineState(shelf: DesktopShelf): DesktopState {
        val api = offlineCommunityApi { throw AssertionError("Unexpected request during offline startup") }
        return DesktopState(this, DesktopCatalog(api, connected = { false }), shelf,
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()))
    }

    private suspend fun state(shelf: DesktopShelf, replies: (Request) -> Response): DesktopState {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when (request.url.encodedPath) {
                "/anime", "/video/watch-history" -> response(request, 200, """{"response":[]}""")
                "/profile/token" -> response(request, 503, "{}")
                "/profile" -> replies(request)
                else -> throw AssertionError("Unexpected account request")
            }
        }.build()
        val scope = CoroutineScope(currentCoroutineContext())
        return DesktopState(scope, DesktopCatalog(YummyAnimeApi(client), connected = { true }), shelf,
            DesktopPlayback(), DesktopDownloads(scope, temporary.newFolder()))
    }

    private fun profileReply(request: Request): Response {
        val token = request.header("Authorization")?.removePrefix("Bearer ")
        val user = if (token == "bob-token") bob else alice
        return response(request, 200, "{\"response\":{\"id\":${user.id},\"nickname\":\"${user.nickname}\"}}")
    }

    private fun response(request: Request, code: Int, body: String) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("Test").body(body.toResponseBody()).build()

    private fun anime(id: Long) = Anime(
        id, "Title $id", "", "", "", null, null, views = 0, status = "", type = "",
        genres = emptyList(), blockedIn = emptyList(),
    )

    private fun progress(id: Long) = DesktopProgress(anime(id), 1, "1", "Voice", 10, 100, 1)
}
