package me.yummydroid.app.ui

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.yummydroid.app.*
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.hasInternetConnection
import me.yummydroid.app.data.uiLanguage
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class RuntimeHistoryRefreshTest : OfflineGuestFixture() {
    private val viewer = UserProfile(42, "Viewer", "")
    private val watched = """[{"anime_id":100,"video_id":11,"title":"Anime","ep_title":"1","end_time":48,"duration":180,"date":900}]"""

    @Test
    fun guestRefreshReadsLocalProgressAndExplainsHowToEnableSync() = withHistory(signedIn = false) {
        saveLocalProgress()
        refreshExpecting(R.string.ui_history_sync_sign_in)
        assertEquals(11L, state.historyProgress[100L]?.videoId)
        assertEquals(100L, state.historyAnime.readyListOrEmpty().single().id)
        assertEquals(0, requests.get())
    }

    @Test
    fun malformedRefreshKeepsTheLastCompleteSnapshotUntilAValidEmptyPageArrives() = withHistory {
        val before = requests.get()
        historyPage = { watched }
        refreshExpecting(R.string.ui_history_refreshed)
        assertEquals(before + 2, requests.get())
        val saved = storedHistory().single()
        assertEquals(48_000L, saved.positionMs)
        assertEquals(saved, state.historyProgress[100L])

        historyPage = { """[{"anime_id":100}]""" }
        refreshExpecting(R.string.ui_history_refresh_failed)
        assertEquals(listOf(saved), storedHistory())
        assertEquals(saved, state.historyProgress[100L])

        historyPage = { "[]" }
        refreshExpecting(R.string.ui_history_refreshed)
        assertTrue(storedHistory().isEmpty())
        assertTrue(state.historyProgress.isEmpty())
        assertTrue(state.historyAnime.readyDataOrNull()?.isEmpty() == true)
    }

    @Test
    fun duplicateRefreshAndLateResponseAfterDisablingSyncCannotReplaceHistory() = withHistory {
        val before = requests.get()
        val release = CountDownLatch(1)
        historyPage = {
            if (!release.await(10, TimeUnit.SECONDS)) throw IOException("History request was never released")
            watched
        }
        val notice = state.playerNotice
        try {
            runtime.refresh()
            await("history request in flight") { requests.get() > before && state.historyRefreshing }
            runtime.refresh()
            runtime.setHistoryMode(state.contentContext(), SiteHistoryMode.Disabled)
        } finally {
            release.countDown()
        }
        await("local history settled") { !state.historyRefreshing }
        assertEquals(SiteHistoryMode.Disabled, state.historyMode)
        assertEquals(notice, state.playerNotice)
        assertTrue(state.historyProgress.isEmpty())
        assertTrue(storedHistory().isEmpty())
        refreshExpecting(R.string.settings_enable_history_first)
        assertEquals(before + 1, requests.get())
    }

    @Test
    fun offlineLibraryCanReloadLocalHistoryWithoutLeavingDownloads() {
        saveLocalProgress()
        withGuest {
            loadLibraryHistory(force = true)
            awaitState("local history ready") { !it.historyRefreshing && it.historyProgress[100L]?.videoId == 11L }
            refresh()
            assertTrue(uiState.value.forcedOfflineMode)
            assertEquals(BrowseSection.Downloads, uiState.value.homeSection)
            assertEquals(100L, uiState.value.historyAnime.readyListOrEmpty().single().id)
            assertNull(uiState.value.playerNotice)
        }
    }

    private fun saveLocalProgress() {
        PlaybackProgressStorage(app).replaceAll(listOf(watchHistoryProgress(100, 11, updatedAtMs = 60_000L)))
        HistoryAnimeCacheStorage(app).save(hostAnime(100))
    }

    private fun withHistory(signedIn: Boolean = true, test: Session.() -> Unit) {
        val job = SupervisorJob()
        try {
            simulateConnectivity()
            AppSettingsStorage(app).save(defaults.copy(notificationsEnabled = false))
            HistoryAnimeCacheStorage(app).save(hostAnime(100))
            val session = Session(CoroutineScope(job + Dispatchers.Main.immediate), signedIn)
            session.enterHistory(signedIn)
            session.test()
        } finally {
            job.cancel()
            await("runtime stopped") { job.isCompleted }
        }
    }

    private fun simulateConnectivity() {
        val manager = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        val network = ShadowNetworkCapabilities.newInstance()
        shadowOf(network).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(network).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(network).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(manager).setNetworkCapabilities(checkNotNull(manager.activeNetwork), network)
        check(app.hasInternetConnection())
    }

    private fun await(description: String, ready: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!ready() && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(ready(), description)
    }

    private inner class Session(scope: CoroutineScope, signedIn: Boolean) {
        val requests = AtomicInteger()
        @Volatile var historyPage: () -> String = { "[]" }
        private val auth = GuiAuditSession.create(app).also {
            if (signedIn) it.saveSession("fixture", viewer)
        }
        // Both HTTP clients intercept before DNS. The resolver is independent of the catalog API.
        private val offlineSite = OkHttpClient.Builder().addInterceptor { throw IOException("Offline fixture") }.build()
        val runtime = YummyDroidRuntime(
            application = app,
            scope = scope,
            api = profileNavigationApi { request ->
                when (request.url.encodedPath) {
                    "/profile/token" -> """{"token":"renewed"}"""
                    "/profile" -> """{"id":42,"nickname":"Viewer"}"""
                    "/anime/catalog" -> "{}"
                    "/video/watch-history" -> {
                        requests.incrementAndGet()
                        // Even a short page needs an empty successor to prove the snapshot is complete.
                        if (request.url.queryParameter("offset") == "0") historyPage() else "[]"
                    }
                    else -> "[]"
                }
            },
            siteResolver = { SiteDomainResolver(offlineSite, it) },
            authStorage = auth,
        )
        val state get() = runtime.uiState.value

        fun enterHistory(signedIn: Boolean) {
            await("viewer restored") { !state.auth.loading && !state.historyRefreshing }
            assertFalse(state.forcedOfflineMode)
            assertEquals(if (signedIn) viewer.id else null, state.auth.profile?.id)
            runtime.selectBrowseSection(BrowseSection.History)
            await("history opened") { !state.historyRefreshing && state.historyAnime is LoadState.Ready }
            assertEquals(BrowseSection.History, state.homeSection)
        }

        fun storedHistory() = PlaybackProgressStorage(app).readForProfile(viewer.id)

        fun refreshExpecting(message: Int) {
            val revision = state.historyBrowseRevision
            runtime.refresh()
            await("manual refresh completed") { !state.historyRefreshing && state.historyBrowseRevision > revision }
            assertEquals(app.localizedString(message, state.settings.uiLanguage), state.playerNotice?.message)
        }
    }
}
