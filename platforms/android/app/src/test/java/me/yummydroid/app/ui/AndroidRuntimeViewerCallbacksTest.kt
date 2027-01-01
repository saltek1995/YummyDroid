package me.yummydroid.app.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.*
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.hasInternetConnection
import me.yummydroid.app.data.uiLanguage
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerSessionRestoreTest.SessionApplication::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AndroidRuntimeViewerCallbacksTest : OfflineGuestFixture() {
    private val viewer = UserProfile(42, "Viewer", "")

    @Test
    fun returningViewerMustAnswerTheNewGuestHistoryOfferEvenWhenItsRowsAreIdentical() {
        val storage = PlaybackProgressStorage(app)
        val guest = watchHistoryProgress(100, 11, positionMs = 32_000, durationMs = 180_000, updatedAtMs = 60_000)
        storage.replaceAll(listOf(guest))
        HistoryAnimeCacheStorage(app).save(hostAnime(100))
        withRuntime {
            activate(viewer)
            val first = states.first { it.localWatchHistoryMergePrompt != null && !it.historyRefreshing }
            val oldOffer = assertNotNull(first.localWatchHistoryMergePrompt)
            runtime.logout()
            states.first { it.auth.profile == null && !it.auth.loading && it.featured is LoadState.Ready }
            activate(viewer)
            val second = states.first { it.localWatchHistoryMergePrompt != null && !it.historyRefreshing }
            val current = assertNotNull(second.localWatchHistoryMergePrompt)
            assertEquals(oldOffer, current)
            assertNotSame(oldOffer, current)
            assertEquals(listOf(guest.videoId), current.entries.map { it.videoId })

            runtime.answerGuestHistory(oldOffer, accept = true)
            runtime.setHistoryMode(first.contentContext(), SiteHistoryMode.Disabled)
            assertSame(current, states.value.localWatchHistoryMergePrompt)
            assertEquals(SiteHistoryMode.Receive, states.value.historyMode)
            runtime.answerGuestHistory(current, accept = false)
            runtime.answerGuestHistory(current, accept = true)
            assertNull(states.value.localWatchHistoryMergePrompt)
            assertFalse(states.value.historyRefreshing)
            assertEquals(listOf(guest.videoId), storage.readForProfile(null).map { it.videoId })
            assertTrue(storage.readForProfile(viewer.id).isEmpty())
            assertTrue(requests.none { it.method == "PUT" && it.url.encodedPath == "/video/11" })
        }
    }

    private class CatalogPages {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)

        fun respond(request: Request): String? {
            if (request.url.encodedPath != "/anime") return null
            val first = request.url.queryParameter("offset") == "0"
            if (request.header("Authorization") != null) return page(if (first) 101..136 else 136..137)
            if (first) return page(1..36)
            started.complete(Unit)
            if (!release.await(10, TimeUnit.SECONDS)) throw IOException("Guest page was not released")
            return page(37..37)
        }

        private fun page(ids: IntRange) = ids.joinToString(prefix = "[", postfix = "]") {
            """{"anime_id":$it,"title":"Title $it"}"""
        }
    }

    @Test
    fun aGuestPageInFlightCannotAdvanceTheSignedInCatalogCursor() {
        val pages = CatalogPages()
        withRuntime(respond = pages::respond) {
            try {
                runtime.loadMoreAnime()
                pages.started.await()
                assertTrue(states.value.featuredPaging.isLoadingMore)
                runtime.loadMoreAnime()
                activate(viewer)
            } finally {
                pages.release.countDown()
            }
            val first = states.first { it.featured is LoadState.Ready }
            assertEquals((101L..136L).toList(), first.featured.readyListOrEmpty().map { it.id })
            assertEquals(36, first.featuredPaging.nextOffset)
            runtime.loadMoreAnime()
            val last = states.first { !it.featuredPaging.isLoadingMore && !it.featuredPaging.canLoadMore }
            assertEquals((101L..137L).toList(), last.featured.readyListOrEmpty().map { it.id })
            assertNull(last.featuredPaging.error)
            val tails = requests.filter { it.url.encodedPath == "/anime" && it.url.queryParameter("offset") == "36" }
            assertEquals(listOf(null, "Bearer viewer-42"), tails.map { it.header("Authorization") })
        }
    }

    @Test
    fun aMissingVoiceKeepsItsSubscriptionUntilTheViewerChanges() = withRuntime(respond = { request ->
        when (request.url.encodedPath) {
            "/users/42/lists/6" -> """[{"anime_id":100,"title":"Title","sub":{"player":"Local","dubbing":"Voice"}}]"""
            "/anime/100" -> """{"anime_id":100,"title":"Title","videos":[]}"""
            else -> null
        }
    }) {
        activate(viewer)
        val loaded = states.first { it.globalSubscriptions.rows?.size == 1 }
        val row = assertNotNull(loaded.globalSubscriptions.rows).single()
        runtime.unsubscribeVideoSubscription(row)
        val rejected = states.first { it.playerNotice != null && !it.globalSubscriptions.busy }
        assertEquals(app.localizedString(R.string.ui_subscription_target_missing, rejected.settings.uiLanguage),
            rejected.playerNotice?.message)
        assertEquals(listOf(row), rejected.globalSubscriptions.rows)
        assertTrue(requests.any { it.url.encodedPath == "/anime/100" })
        activate(UserProfile(77, "Next", ""))
        runtime.unsubscribeVideoSubscription(row)
        val next = states.first { it.cardAnimeMarksReady && !it.globalSubscriptions.busy }
        assertTrue(next.globalSubscriptions.rows.orEmpty().isEmpty())
        assertNull(next.playerNotice)
        assertTrue(requests.none { it.method == "DELETE" })
    }

    @Test
    fun changingContentLanguageDuringGuestPlaybackReopensTheSavedTitleAboveDownloads() {
        val saved = saveEpisode()
        withRuntime(offline = true) {
            val video = states.value.offlineEntries.readyListOrEmpty().single().downloadedVariants.single()
            runtime.playVideo(video, "Local title")
            val playing = states.first { it.playerStream.readyDataOrNull()?.url == saved.playbackUrl }
            assertEquals("Local title", assertIs<AppRoute.Player>(playing.route).animeTitle)
            runtime.updateSettings(playing.settings.copy(contentLanguage = ContentLanguage.English))
            val title = states.first { it.route == AppRoute.Details(100) && it.videos is LoadState.Ready }
            assertEquals(video.id, title.videos.readyListOrEmpty().single().id)
            assertEquals(playing.navigationBackStack, title.navigationBackStack)
            runtime.navigateBack()
            assertEquals(AppRoute.Home, states.value.route)
            assertEquals(BrowseSection.Downloads, states.value.homeSection)
            assertTrue(states.value.navigationBackStack.isEmpty())
            assertTrue(states.value.forcedOfflineMode)
            assertTrue(requests.isEmpty())
        }
    }

    private fun withRuntime(
        offline: Boolean = false,
        respond: (Request) -> String? = { null },
        test: suspend Session.() -> Unit,
    ) = runBlocking {
        val manager = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        if (offline) shadowOf(manager).clearAllNetworks() else {
            val wifi = ShadowNetworkCapabilities.newInstance()
            shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            shadowOf(wifi).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(wifi).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), wifi)
        }
        assertEquals(!offline, app.hasInternetConnection())
        AppSettingsStorage(app).save(defaults.copy(notificationsEnabled = false, contentLanguage = ContentLanguage.Russian))
        val job = Job(coroutineContext.job)
        try {
            val session = Session(CoroutineScope(coroutineContext + job), respond)
            withTimeout(10_000) {
                session.states.first {
                    !it.auth.loading && if (offline) it.offlineEntries is LoadState.Ready else it.featured is LoadState.Ready
                }
                assertNull(session.states.value.auth.profile)
                session.test()
            }
        } finally {
            job.cancelAndJoin()
        }
    }

    private inner class Session(scope: CoroutineScope, respond: (Request) -> String?) {
        private val auth = GuiAuditSession.create(app)
        private val site = OkHttpClient.Builder().addInterceptor { throw IOException("Offline fixture") }.build()
        val requests = CopyOnWriteArrayList<Request>()
        val runtime = YummyDroidRuntime(
            app, scope, authStorage = auth, siteResolver = { SiteDomainResolver(site, it) },
            api = profileNavigationApi { request ->
                requests.add(request)
                respond(request) ?: when (request.url.encodedPath) {
                    "/anime/catalog" -> "{}"
                    "/anime" -> """[{"anime_id":100,"title":"Title"}]"""
                    else -> "[]"
                }
            },
        )
        val states get() = runtime.uiState

        suspend fun activate(profile: UserProfile) {
            auth.saveSession("viewer-${profile.id}", profile)
            runtime.onSessionActivated(profile)
            states.first { it.auth.profile?.id == profile.id && !it.auth.loading }
        }
    }
}
