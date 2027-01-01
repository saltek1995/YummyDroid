package me.yummydroid.app

import android.app.Application
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], manifest = Config.NONE)
class AppSettingsRuntimeOfflineTest {
    @Test
    fun offlineLanguageChangeReloadsTheCurrentTitleOnceAndPersistsTheLatestSettings() = runBlocking {
        val fixture = Fixture()
        val title = AppRoute.Details(17)
        fixture.state = fixture.state.copy(route = title, savedTitleId = 17)
        coroutineScope {
            val settings = fixture.settings(this)
            settings.updateSettings(fixture.state.settings.copy(
                contentLanguage = ContentLanguage.English,
                siteDomains = listOf("catalog.invalid/path", "https://catalog.invalid/"),
                nextEpisodeDelaySeconds = 90,
            ))
            settings.updateSettings(fixture.state.settings.copy(seekSeconds = 15))
        }

        assertEquals(listOf<AppRoute>(title), fixture.reloads)
        assertTrue(fixture.state.forcedOfflineMode)
        assertEquals("https://catalog.invalid/", fixture.state.siteBaseUrl)
        assertEquals(0, fixture.requests.get())
        val saved = AppSettingsStorage(fixture.app).read()
        assertEquals(ContentLanguage.English, saved.contentLanguage)
        assertEquals(listOf("https://catalog.invalid/"), saved.siteDomains)
        assertEquals(30, saved.nextEpisodeDelaySeconds)
        assertEquals(15, saved.seekSeconds)
    }

    @Test
    fun profileCatalogFiltersNeverOverwriteGuestOrOtherViewersFilters() = runBlocking {
        val fixture = Fixture()
        val guest = BrowseFilters(fromYear = 2020)
        val viewer = BrowseFilters(userMarks = setOf("favorite"))
        coroutineScope {
            val settings = fixture.settings(this)
            val global = settings.saveBrowseFilters(guest.copy(unfinishedOnly = true))
            fixture.state = fixture.state.copy(
                settings = global,
                auth = AuthUiState(profile = UserProfile(11, "Viewer", "")),
            )
            assertEquals(global, settings.saveBrowseFilters(viewer))
        }

        val profiles = SearchHistoryStorage(fixture.app)
        assertEquals(guest, AppSettingsStorage(fixture.app).read().savedBrowseFilters)
        assertEquals(viewer, profiles.readFilters(11))
        assertEquals(BrowseFilters(), profiles.readFilters(12))
        assertEquals(BrowseFilters(), profiles.readFilters(11, catalog = false))
    }

    @Test
    fun staleFilterResponseCannotReplaceCatalogAfterLanguageChange() = runBlocking {
        val fixture = Fixture()
        fixture.state = fixture.state.copy(filterCatalog = LoadState.Error("Retry"))
        val replacement = LoadState.Ready(FilterCatalog(genres = listOf(FilterOption("Comedy", "comedy"))))
        coroutineScope {
            fixture.refresh(this).loadFilterCatalog()
            assertIs<LoadState.Loading>(fixture.state.filterCatalog)
            fixture.state = fixture.state.copy(
                settings = fixture.state.settings.copy(contentLanguage = ContentLanguage.English),
                filterCatalog = replacement,
            )
        }
        assertEquals(replacement, fixture.state.filterCatalog)

        coroutineScope { fixture.refresh(this).loadFilterCatalog() }
        assertEquals(LoadState.Ready(FilterCatalog.Empty), fixture.state.filterCatalog)
        assertEquals(0, fixture.requests.get())
    }

    private class Fixture {
        val app: Application = RuntimeEnvironment.getApplication()
        val requests = AtomicInteger()
        val reloads = mutableListOf<AppRoute>()
        var state = YummyDroidUiState(forcedOfflineMode = true)
        private val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("Unexpected offline request")
        }.build()
        private val resolver = SiteDomainResolver(client, listOf("https://previous.invalid/"))
        private val repository = YummyAnimeRepository(
            api = YummyAnimeApi(client),
            siteDomainResolver = resolver,
            isNetworkAvailable = { false },
        )

        fun settings(scope: CoroutineScope) = AppSettingsRuntime(
            scope = scope,
            settingsStorage = AppSettingsStorage(app),
            searchHistoryStorage = SearchHistoryStorage(app),
            repository = repository,
            siteDomainResolver = resolver,
            currentState = { state },
            updateState = { state = it(state) },
            reloadCurrentRoute = { reloads += it },
        )

        fun refresh(scope: CoroutineScope) = AppContentRefreshRuntime(
            scope = scope,
            repository = repository,
            currentState = { state },
            updateState = { state = it(state) },
            reloadCurrentRoute = { reloads += it },
            onReconnect = { error("Offline fixture must not reconnect") },
            appForeground = MutableStateFlow(false),
        )
    }
}
