package me.yummydroid.app.ui

import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopSiteSessionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val alice = UserProfile(1, "Alice", "")
    private val bob = UserProfile(2, "Bob", "")

    @Test
    fun offlineLoginIsRecheckedOnlyAfterTheSiteProbeAndOnlyTheExpiredTokenIsRemoved() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val other = DesktopSavedLogin(bob.id, bob.nickname, "bob-test")
        val saved = shelf.accounts.update {
            DesktopVaultState(listOf(DesktopSavedLogin(alice.id, alice.nickname, "alice-test"), other), alice.id)
        }
        var online = false
        val count = AtomicInteger()
        val state = state(shelf, connected = { online }) { request ->
            count.incrementAndGet()
            assertEquals("Bearer alice-test", request.header("Authorization"))
            request.reply(401)
        }
        state.start()
        assertEquals(alice, state.profile)
        assertEquals(saved, shelf.accounts.read())
        online = true
        val probing = CompletableDeferred<Unit>()
        val accessible = CompletableDeferred<String>()
        val monitor = state.monitorConnectivity(this, MutableStateFlow(true), emptyFlow(), checkSite = {
            probing.complete(Unit)
            accessible.await()
        })
        try {
            withTimeout(5_000) { probing.await() }
            assertNull(state.recheckSiteSession(state.sessionRevision))
            assertEquals(0, count.get())
            accessible.complete("https://fixture.invalid")
            withTimeout(5_000) { while (state.signInNotice == null) delay(5) }
            assertNull(state.profile)
            assertNull(state.token)
            assertEquals(1, count.get())
            assertEquals(DesktopVaultState(listOf(other)), shelf.accounts.read())
        } finally {
            monitor.cancelAndJoin()
        }
    }

    @Test
    fun rejectedLoginOrDifferentIdentityReturnsToGuestAndOnlyDropsTheRejectedCredential() = runBlocking {
        for (mismatch in listOf(false, true)) {
            val shelf = DesktopShelf(temporary.newFolder())
            val count = AtomicInteger()
            val state = state(shelf) { request ->
                count.incrementAndGet()
                assertEquals("GET", request.method)
                assertEquals("Bearer alice-test", request.header("Authorization"))
                if (mismatch) request.reply(200, """{"response":{"id":2,"nickname":"Bob"}}""")
                else request.reply(401, """{"error":"alice-test"}""")
            }
            state.start()
            assertNull(state.recheckSiteSession(state.sessionRevision))
            state.login(bob, "bob-test", true)
            state.login(alice, "alice-test", true)
            val revision = state.sessionRevision
            state.panel = DesktopPanel.Profile
            checkNotNull(state.recheckSiteSession(revision)).join()

            assertEquals(1, count.get())
            assertEquals(revision + 1, state.sessionRevision)
            assertNull(state.token)
            assertNull(state.profile)
            assertTrue(state.downloads.guest)
            assertFalse(state.siteHistory)
            assertEquals(listOf(bob.id), state.savedAccounts.map { it.id })
            assertEquals(bob.id, shelf.accounts.read().entries.single().id)
            assertNull(shelf.accounts.read().activeId)
            assertEquals(DesktopPanel.Profile, state.panel)
            assertNotNull(state.signInNotice)
            assertFalse(state.signInNotice.orEmpty().contains("alice-test"))
            state.back()
            assertNull(state.panel)
        }
    }

    @Test
    fun temporaryLoginAndExternallyReplacedCredentialsAreNotForgottenByViewerId() = runBlocking {
        checkRejectedSession { state, _ -> state.login(alice, "temporary", false) }
        checkRejectedSession { _, shelf ->
            shelf.accounts.update { live -> live.copy(entries = listOf(live.entries.single().copy(token = "new"))) }
        }
    }

    private suspend fun CoroutineScope.checkRejectedSession(
        replace: suspend (DesktopState, DesktopShelf) -> Unit,
    ) {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = state(shelf) { it.reply(401) }
        state.start()
        state.login(alice, "first", true)
        replace(state, shelf)
        val before = shelf.accounts.read()

        checkNotNull(state.recheckSiteSession(state.sessionRevision)).join()
        assertNull(state.profile)
        assertEquals(before, shelf.accounts.read())
    }

    @Test
    fun unreadableVaultDoesNotKeepARejectedSessionAliveOrOverwriteOtherData() = runBlocking {
        val directory = temporary.newFolder()
        val state = state(DesktopShelf(directory)) { it.reply(401) }
        state.start()
        state.login(alice, "old", true)
        val vault = File(directory, "accounts.dpapi")
        val damaged = byteArrayOf(21, 12, 4)
        vault.writeBytes(damaged)

        checkNotNull(state.recheckSiteSession(state.sessionRevision)).join()
        assertNull(state.profile)
        assertNull(state.token)
        assertTrue(state.savedAccounts.isEmpty())
        assertNotNull(state.accountNotice)
        assertTrue(damaged.contentEquals(vault.readBytes()))
    }

    @Test
    fun healthyAndInconclusiveChecksLeaveNavigationAndAccountUntouched() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val replies = listOf<(Request) -> Response>(
            { it.reply(200, """{"response":{"id":1,"nickname":"Alice"}}""") },
            { it.reply(200, """{"response":{"id":0,"nickname":""}}""") },
            { it.reply(403) }, { it.reply(420) }, { it.reply(503) },
            { throw SocketTimeoutException() }, { throw UnknownHostException() },
        )
        val count = AtomicInteger()
        val state = state(shelf, denyHistory = true) { replies[count.getAndIncrement()](it) }
        state.start()
        state.login(alice, "alice-test", true)
        val revision = state.sessionRevision
        state.panel = DesktopPanel.Profile
        val before = state.accountNavigation
        withTimeout(5_000) { while (state.historyLoading) delay(1) }
        assertNotNull(state.historyError)
        assertEquals(0, count.get())
        repeat(replies.size) {
            checkNotNull(state.recheckSiteSession(revision)).join()
            assertEquals(revision, state.sessionRevision)
            assertEquals(alice, state.profile)
            assertSame(before, state.accountNavigation)
            assertNull(state.signInNotice)
            assertTrue(state.rememberSession)
            assertEquals("alice-test", shelf.token())
        }
        assertEquals(replies.size, count.get())
    }

    @Test
    fun lateRejectionCannotAffectANewLoginOrPasswordRotation() = runBlocking {
        for (change in listOf("switch", "reauthenticate", "rotate")) {
            val shelf = DesktopShelf(temporary.newFolder())
            val arrived = CompletableDeferred<Unit>()
            val finish = CountDownLatch(1)
            val count = AtomicInteger()
            val state = state(shelf) {
                count.incrementAndGet()
                arrived.complete(Unit)
                check(finish.await(5, TimeUnit.SECONDS))
                it.reply(401)
            }
            state.start()
            state.login(alice, "old", true)
            val revision = state.sessionRevision
            val check = checkNotNull(state.recheckSiteSession(revision))
            try {
                withTimeout(5_000) { arrived.await() }
                assertSame(check, state.recheckSiteSession(revision))
                when (change) {
                    "switch" -> state.login(bob, "new", true)
                    "reauthenticate" -> state.login(alice, "new", true)
                    else -> state.passwordChanged(revision, "new")
                }
            } finally {
                finish.countDown()
            }
            check.join()
            assertTrue(check.isCancelled)
            assertNull(state.recheckSiteSession(revision))
            assertEquals(1, count.get())
            assertEquals(if (change == "switch") bob else alice, state.profile)
            assertEquals("new", state.token)
            assertEquals("new", shelf.token())
            assertNull(state.signInNotice)
        }
    }

    private fun CoroutineScope.state(
        shelf: DesktopShelf, denyHistory: Boolean = false, connected: () -> Boolean = { true },
        profile: (Request) -> Response,
    ): DesktopState {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when (request.url.encodedPath) {
                "/profile" -> profile(request)
                "/video/watch-history" -> if (denyHistory) request.reply(403) else request.reply(200)
                "/anime" -> request.reply(200)
                else -> throw AssertionError("Unexpected session request")
            }
        }.build()
        return DesktopState(this, DesktopCatalog(YummyAnimeApi(client), connected = connected), shelf,
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()))
    }

    private fun Request.reply(code: Int, body: String = """{"response":[]}""") =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(code).message("Test")
            .body(body.toResponseBody()).build()
}
