package me.yummydroid.app.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.*
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAccountActions
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.hasInternetConnection
import me.yummydroid.app.data.uiLanguage
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerSessionRestoreTest.SessionApplication::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidRuntimeTransitionsTest : OfflineGuestFixture() {
    private val viewer = UserProfile(42, "Viewer", "", unreadMessages = 3)
    private val other = UserProfile(77, "Second", "", unreadMessages = 8)

    @Test
    fun cancelledLoginCannotCommitAndTheNextLoginCanBeLoggedOut() = withRuntime {
        val release = CountDownLatch(1)
        val attempts = AtomicInteger()
        respond = { request ->
            if (request.url.encodedPath != "/profile/login") null
            else if (attempts.incrementAndGet() == 1) {
                if (!release.await(10, TimeUnit.SECONDS)) throw IOException("First attempt was never released")
                """{"success":true,"token":"cancelled"}"""
            } else """{"success":true,"token":"next"}"""
        }
        try {
            runtime.login("first", "password")
            await("password request") { attempts.get() == 1 && state.auth.loading }
            runtime.login("duplicate", "password")
            runtime.cancelLogin()
            assertFalse(state.auth.loading)
            assertNull(auth.readProfile())
            runtime.login("second", "password")
        } finally {
            release.countDown()
        }
        await("replacement login committed") { state.auth.profile?.id == viewer.id && !state.auth.loading }
        assertEquals(2, attempts.get())
        assertEquals("next", auth.readToken())
        assertEquals(viewer.id, auth.readProfile()?.id)
        assertEquals("Bearer next", requests.last { it.url.encodedPath == "/profile" }.header("Authorization"))

        val revision = state.contentSessionRevision
        runtime.logout()
        await("guest content restored") { state.auth.profile == null && !state.auth.loading }
        assertTrue(state.contentSessionRevision > revision)
        assertNull(auth.readProfile())
        assertNull(auth.readToken())
        assertTrue(state.cardAnimeMarks.isEmpty())
        assertNull(state.localWatchHistoryMergePrompt)
    }

    @Test
    fun switchingAccountsDiscardsOldLibraryRepliesAndUnreadEvents() = withRuntime {
        activate(viewer)
        await("initial library index") { state.cardAnimeMarksReady }
        val original = state.contentSessionRevision
        val index = runtime.onLibraryIndex(viewer.id, original)
        val favorite = UserAnimeMark(isFavorite = true)
        runtime.onLibraryMarkChanged(viewer.id, 100, favorite)
        val planned = UserAnimeMark(UserAnimeListMark.Planned)
        index(mapOf(100L to planned, 101L to planned))
        assertEquals(favorite, state.cardAnimeMarks[100L])
        assertEquals(planned, state.cardAnimeMarks[101L])
        val late = runtime.onLibraryIndex(viewer.id, original)

        runtime.onMessagesRead(viewer.id, 2)
        assertEquals(1, state.auth.profile?.unreadMessages)
        await("unread counter persisted") { auth.readProfile()?.unreadMessages == 1 }
        runtime.onMessagesRead(viewer.id, 10)
        assertEquals(0, state.auth.profile?.unreadMessages)
        await("unread count clamped") { auth.readProfile()?.unreadMessages == 0 }

        activate(other)
        assertTrue(state.contentSessionRevision > original)
        late(mapOf(102L to favorite))
        runtime.onProfileSaved(viewer.copy(nickname = "Stale edit"))
        runtime.onMessagesRead(viewer.id, 1)
        runtime.onSessionEnded(viewer.id)
        runtime.onLibraryMarkChanged(viewer.id, 103, planned)
        assertTrue(state.cardAnimeMarks.isEmpty())
        assertEquals(other, state.auth.profile)
        runtime.onProfileSaved(other.copy(nickname = "Changed"))
        assertEquals("Changed", state.auth.profile?.nickname)
        assertEquals(other.unreadMessages, state.auth.profile?.unreadMessages)
    }

    @Test
    fun activatingAnAccountReplaysQueuedFieldsOnceAndRetainsConfirmedChanges() = withRuntime {
        auth.saveSession("viewer", viewer)
        val edits = OfflineAccountActions(app, runtime.repository)
        runBlocking {
            edits.enqueueFavorite(viewer.id, 100, true)
            edits.enqueueRating(viewer.id, 101, 9)
        }
        respond = { request ->
            when (request.url.encodedPath) {
                "/anime/100/list/fav", "/anime/101/rate" -> "{}"
                "/anime/100/list" -> """{"is_favorite":true}"""
                else -> null
            }
        }
        runtime.onSessionActivated(viewer)
        await("both queued fields acknowledged") {
            state.auth.profile?.id == viewer.id && !state.accountEdits.loading && !state.accountEdits.syncing &&
                state.accountEdits.pending.isEmpty() && state.cardAnimeRatings[101L] == 9
        }
        assertTrue(runBlocking { edits.pending(viewer.id) }.isEmpty())
        assertFalse(state.accountEdits.failed)
        assertEquals(true, state.cardAnimeMarks[100L]?.isFavorite)
        val writes = requests.filter { it.method == "PUT" }
        assertEquals(listOf("/anime/100/list/fav", "/anime/101/rate"), writes.map { it.url.encodedPath })
        assertTrue(writes.all { it.header("Authorization") == "Bearer viewer" })
        assertEquals(viewer.id, runtime.repository.animeMarksChanges.value.userId)
        assertTrue(runtime.repository.accountContentChanges.value > 0)
    }

    @Test
    fun subscriptionNoticesReflectTheConfirmedStateAndFailedAttemptsCanBeRetried() = withRuntime {
        activate(viewer)
        val video = episode()
        val path = "/video/${video.id}/subscribe"
        respond = { request -> if (request.url.encodedPath == path) "false" else null }
        runtime.togglePlayerVideoSubscription(video)
        expectNotice(R.string.ui_subscription_enable_failed)
        assertEquals(video, state.voiceEdit.failed)
        respond = { request -> if (request.url.encodedPath == path) "true" else null }
        runtime.togglePlayerVideoSubscription(video)
        expectNotice(R.string.ui_subscription_enabled)
        assertNull(state.voiceEdit.failed)
        val subscribed = video.copy(subscribed = true)
        respond = { request -> if (request.url.encodedPath == path) """{"subscribed":true}""" else null }
        runtime.togglePlayerVideoSubscription(subscribed)
        expectNotice(R.string.ui_subscription_disable_failed)
        assertEquals(subscribed, state.voiceEdit.failed)
        respond = { request -> if (request.url.encodedPath == path) """{"subscribed":false}""" else null }
        runtime.togglePlayerVideoSubscription(subscribed)
        expectNotice(R.string.ui_subscription_disabled)
        assertNull(state.voiceEdit.failed)
        assertEquals(listOf("PUT", "PUT", "DELETE", "DELETE"),
            requests.filter { it.url.encodedPath == path }.map { it.method })
    }

    @Test
    fun failedNotificationDeletionKeepsTheRowAndTheSelectionForRetry() = withRuntime {
        activate(viewer)
        respond = { request ->
            when (request.url.encodedPath) {
                "/profile/notifications" -> """[{"id":7},{"id":9}]"""
                "/profile/notifications/7" -> "false"
                else -> null
            }
        }
        runtime.refreshProfileNotifications()
        await("inbox rows") { state.profileNotifications.readyListOrEmpty().size == 2 }
        var remaining: Set<Long>? = null
        runtime.deleteSelectedProfileNotifications(viewer.id, setOf(7L)) { remaining = it }
        expectNotice(R.string.notification_delete_rejected)
        assertEquals(setOf(7L), remaining)
        assertEquals(setOf(7L, 9L), state.profileNotifications.readyListOrEmpty().map { it.id }.toSet())
        assertEquals(listOf("/profile/notifications/7"),
            requests.filter { it.method == "DELETE" }.map { it.url.encodedPath })
    }

    @Test
    fun manualRefreshAndLanguageChangesReloadOnlyTheVisibleRoute() = withRuntime {
        val pages = AtomicInteger()
        val titles = AtomicInteger()
        respond = { request ->
            when (request.url.encodedPath) {
                "/anime" -> """[{"anime_id":100,"title":"Page ${pages.incrementAndGet()}"}]"""
                "/anime/100" -> """{"anime_id":100,"title":"Visit ${titles.incrementAndGet()}"}"""
                else -> null
            }
        }
        runtime.refresh()
        await("explicit catalog refresh") { state.featured.readyListOrEmpty().singleOrNull()?.title == "Page 1" }
        runtime.updateSettings(state.settings.copy(contentLanguage = ContentLanguage.English))
        await("catalog in the selected language") { state.featured.readyListOrEmpty().singleOrNull()?.title == "Page 2" }
        runtime.openAnime(AnimeOpenTarget(100))
        await("first title") { state.details.readyDataOrNull()?.title == "Visit 1" }
        val parents = state.navigationBackStack
        runtime.refresh()
        await("refreshed title") { state.details.readyDataOrNull()?.title == "Visit 2" }
        runtime.updateSettings(state.settings.copy(contentLanguage = ContentLanguage.Ukrainian))
        await("title in the new language") { state.details.readyDataOrNull()?.title == "Visit 3" }
        assertEquals(parents, state.navigationBackStack)
        assertEquals(2, pages.get())
        assertEquals(AppRoute.Details(100), state.route)
        runtime.navigateBack()
        assertEquals(AppRoute.Home, state.route)
        assertEquals(BrowseSection.Catalog, state.homeSection)
        assertTrue(state.navigationBackStack.isEmpty())
    }

    @Test
    fun failedFilterCatalogCanBeRetriedWithoutDiscardingTheVisibleResults() = withRuntime {
        respond = { request -> if (request.url.encodedPath == "/anime/catalog") "[]" else null }
        runtime.updateSettings(state.settings.copy(contentLanguage = ContentLanguage.English))
        await("invalid filter response") { state.filterCatalog is LoadState.Error && state.featured is LoadState.Ready }
        val featured = state.featured
        val before = calls("/anime/catalog")
        respond = { null }
        runtime.refreshFilterCatalog()
        await("recovered filters") { state.filterCatalog is LoadState.Ready }
        assertEquals(before + 1, calls("/anime/catalog"))
        assertEquals(featured, state.featured)
        assertEquals(ContentLanguage.English, state.settings.contentLanguage)
    }

    @Test
    fun shelfWithNoMatchingEpisodeKeepsTheTitleOpenAndOffersBack() {
        val progress = watchHistoryProgress(100, 11, positionMs = 32_000, durationMs = 180_000, updatedAtMs = 60_000)
        PlaybackProgressStorage(app).replaceAll(listOf(progress))
        HistoryAnimeCacheStorage(app).save(hostAnime(100))
        withRuntime {
            await("continue shelf") { state.shelfResume?.videoId == progress.videoId }
            runtime.resumeFromShelf(progress.animeId)
            expectNotice(R.string.preview_resume_unavailable)
            assertEquals(AppRoute.Details(100), state.route)
            assertEquals(100L, state.details.readyDataOrNull()?.id)
            assertTrue(state.videos.readyListOrEmpty().isEmpty())
            runtime.navigateBack()
            assertEquals(AppRoute.Home, state.route)
            assertEquals(progress.videoId, PlaybackProgressStorage(app).readForProfile(null, 100).single().videoId)
        }
    }

    @Test
    fun losingValidationRequiresConfirmationAndRecoveryWaitsForAReachableSite() = withRuntime {
        val callbacks = shadowOf(connectivity).networkCallbacks.toList()
        assertTrue(callbacks.isNotEmpty())
        runtime.setAppForeground(true)
        val unavailable = setConnectivity(false)
        callbacks.forEach { it.onCapabilitiesChanged(network, unavailable) }
        main.idleFor(1_000, TimeUnit.MILLISECONDS)
        assertFalse(state.forcedOfflineMode)
        callbacks.forEach { it.onLost(network) }
        main.idleFor(1_600, TimeUnit.MILLISECONDS)
        assertTrue(state.forcedOfflineMode)
        assertTrue(state.networkUnavailable)
        runtime.login("viewer", "password")
        await("offline sign-in refused") { !state.auth.loading }
        assertEquals(localized(R.string.saved_accounts_offline), state.auth.error)
        assertEquals(0, calls("/profile/login"))
        runtime.cancelLogin()
        val probes = siteChecks.get()
        setConnectivity(true)
        callbacks.forEach { it.onAvailable(network) }
        await("unreachable site checked") { siteChecks.get() > probes && !state.checkingConnection }
        assertTrue(state.forcedOfflineMode)
        assertFalse(state.networkUnavailable)
        val before = siteChecks.get()
        reachable = true
        callbacks.forEach { it.onBlockedStatusChanged(network, false) }
        await("verified site and catalog") {
            !state.forcedOfflineMode && siteChecks.get() > before && state.featured is LoadState.Ready
        }
        assertEquals(100L, state.featured.readyListOrEmpty().single().id)
        assertEquals(state.siteBaseUrl, runtime.lastVerifiedSite.value?.first)
        assertNull(state.auth.profile)
        assertNull(state.auth.error)
    }

    private val main get() = shadowOf(Looper.getMainLooper())
    private val connectivity get() = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
    private val network get() = checkNotNull(connectivity.activeNetwork)

    private fun setConnectivity(online: Boolean): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(connectivity).setNetworkCapabilities(network, capabilities)
        check(app.hasInternetConnection() == online)
        return capabilities
    }

    private fun withRuntime(test: Session.() -> Unit) {
        val job = SupervisorJob()
        try {
            setConnectivity(true)
            AppSettingsStorage(app).save(defaults.copy(notificationsEnabled = false, contentLanguage = ContentLanguage.Russian))
            val session = Session(CoroutineScope(job + Dispatchers.Main.immediate))
            await("guest catalog ready") {
                !session.state.auth.loading && session.state.featured is LoadState.Ready &&
                    session.state.filterCatalog is LoadState.Ready
            }
            assertFalse(session.state.forcedOfflineMode)
            session.test()
        } finally {
            job.cancel()
            await("runtime stopped") { job.isCompleted }
        }
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!ready() && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(ready(), description)
    }

    private inner class Session(scope: CoroutineScope) {
        val auth = GuiAuditSession.create(app)
        val requests = CopyOnWriteArrayList<Request>()
        val siteChecks = AtomicInteger()
        @Volatile var reachable = false
        @Volatile var respond: (Request) -> String? = { null }

        private val site = OkHttpClient.Builder().addInterceptor { chain ->
            siteChecks.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (reachable) 200 else 403).message("Fixture").body("".toResponseBody()).build()
        }.build()

        val runtime = YummyDroidRuntime(
            application = app,
            scope = scope,
            authStorage = auth,
            siteResolver = { SiteDomainResolver(site, it) },
            api = profileNavigationApi { request ->
                requests.add(request)
                respond(request) ?: when (request.url.encodedPath) {
                    "/profile" -> """{"id":42,"nickname":"Viewer","messages":{"unread_count":3}}"""
                    "/profile/token" -> """{"token":"renewed"}"""
                    "/anime/catalog" -> "{}"
                    "/anime" -> """[{"anime_id":100,"title":"Anime 100"}]"""
                    "/anime/100" -> """{"anime_id":100,"title":"Anime 100"}"""
                    else -> "[]"
                }
            },
        )
        val state get() = runtime.uiState.value

        fun activate(profile: UserProfile) {
            auth.saveSession("session-${profile.id}", profile)
            runtime.onSessionActivated(profile)
            await("active viewer ${profile.id}") {
                state.auth.profile?.id == profile.id && !state.auth.loading && !state.accountEdits.loading
            }
        }

        fun calls(path: String) = requests.count { it.url.encodedPath == path }

        fun localized(message: Int) = app.localizedString(message, state.settings.uiLanguage)

        fun expectNotice(resource: Int) {
            await("runtime notice") { state.playerNotice != null }
            val notice = assertNotNull(state.playerNotice)
            assertEquals(localized(resource), notice.message)
            runtime.consumePlayerNotice(notice.id)
            assertNull(state.playerNotice)
        }
    }
}
