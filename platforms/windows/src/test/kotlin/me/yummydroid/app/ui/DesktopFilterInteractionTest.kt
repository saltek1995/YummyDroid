package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.animeReference
import me.yummydroid.app.data.offlineDetails

class DesktopFilterInteractionTest {
    private val savedGenre = FilterOption("Драма", "drama")
    private val remoteGenre = FilterOption("Комедия", "comedy")
    private val catalog = mutableStateOf<FilterCatalog?>(FilterCatalog(genres = listOf(remoteGenre)))
    private val error = mutableStateOf<String?>(null)
    private val applied = mutableListOf<BrowseFilters>()
    private var requests = 0
    private var dismissals = 0
    private var resets = 0

    @Test
    fun failedCatalogUsesSavedGenresAndRetryKeepsTheDraftUntilApply() {
        val anime = animeReference(7, "Весна")
        val details = anime.offlineDetails().copy(genreTags = listOf(savedGenre))
        val saved = OfflineAnimeEntry(anime, details, emptyList(), 1)
        error.value = "Список жанров устарел"
        withSettingsWindow({ Filters(saved = listOf(saved)) }) {
            activate(R.string.ui_genres)
            assertFalse(shows(remoteGenre.title))
            choose(savedGenre)
            activate(R.string.ui_genres)
            assertTrue(shows("Список жанров устарел"))
            assertEquals(0, requests)
            activate(R.string.ui_retry)
            assertEquals(1, requests)
            assertTrue(applied.isEmpty())
            error.value = null
            settle()
            assertFalse(shows(R.string.ui_retry))
            activate(R.string.ui_genres)
            assertTrue(shows(remoteGenre.title))
            activate(R.string.ui_apply)
            assertEquals(listOf(BrowseFilters(genres = setOf(savedGenre.value))), applied)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun forcedOfflineHistoryLocksDownloadsAndDropsAccountFiltersWithoutRequestingTheCatalog() {
        val filters = BrowseFilters(userMarks = setOf("watching"), excludedUserMarks = setOf("planned"))
        error.value = "Список недоступен"
        withSettingsWindow({ Filters(filters, history = true, offline = true, viewer = 42L) }) {
            activate(R.string.history_unfinished)
            val advanced = "${russianText(R.string.ui_advanced_mode)} • 1"
            focus(nodes().single { it.hasTestLabel(advanced) && SemanticsActions.OnClick in it.config })
            press(Key.Enter)
            scrollToLastFilter()
            assertTrue(shows(R.string.ui_offline_only_downloaded_anime_are_shown))
            assertFalse(shows(R.string.ui_available_offline))
            assertFalse(shows(R.string.ui_marks))
            assertFalse(shows(R.string.ui_retry))
            activate(R.string.ui_apply)
            assertEquals(listOf(BrowseFilters(offlineOnly = true, unfinishedOnly = true)), applied)
            assertEquals(0, requests)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun guestLoadsGenresOnExpansionAndCanMoveFromTheCheckboxToApplyByKeyboard() {
        catalog.value = null
        withSettingsWindow({ Filters(deferred = true) }) {
            assertEquals(0, requests)
            activate(R.string.ui_genres)
            assertEquals(1, requests)
            assertTrue(shows(R.string.ui_loading))
            error.value = "Повторите запрос"
            settle()
            activate(R.string.ui_retry)
            assertEquals(2, requests)
            error.value = null
            catalog.value = FilterCatalog(genres = listOf(remoteGenre))
            settle()
            choose(remoteGenre)
            press(Key.DirectionRight)
            assertTrue(action(R.string.ui_apply).config[SemanticsProperties.Focused])
            assertTrue(applied.isEmpty())
            press(Key.Enter)
            assertEquals(listOf(BrowseFilters(genres = setOf(remoteGenre.value))), applied)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun reversedYearsBlockApplyAndCancellingTheCorrectionDoesNotResetTheExistingFilter() {
        catalog.value = FilterCatalog.Empty
        withSettingsWindow({ Filters(BrowseFilters(fromYear = 2020, toYear = 2024)) }) {
            activate(R.string.ui_year)
            editFirstYear("2025")
            assertTrue(shows(R.string.filter_range_reversed))
            assertTrue(disabled(R.string.ui_apply))
            editFirstYear("2021")
            assertFalse(disabled(R.string.ui_apply))
            assertTrue(shows("2021 - 2024"))
            activate(R.string.ui_cancel)
            assertTrue(applied.isEmpty())
            assertEquals(0, resets)
            assertEquals(1, dismissals)
        }
    }

    @Composable
    private fun Filters(
        initial: BrowseFilters = BrowseFilters(),
        saved: List<OfflineAnimeEntry> = emptyList(),
        history: Boolean = false,
        offline: Boolean = false,
        viewer: Long? = null,
        deferred: Boolean = false,
    ) {
        CatalogFiltersDialog(
            filters = initial, remoteCatalog = catalog.value, savedEntries = saved, errorMessage = error.value,
            onApply = { applied += it }, onReset = { resets++ }, onRequestCatalog = { requests++ },
            onDismiss = { dismissals++ }, isHistory = history, loadOnDemand = deferred, viewer = viewer,
            forcedOfflineMode = offline,
        )
    }

    private suspend fun SettingsTestWindow.choose(genre: FilterOption) {
        focus(nodes().single { it.hasTestLabel(genre.title) && SemanticsProperties.ToggleableState in it.config })
        press(Key.Enter)
    }

    private suspend fun SettingsTestWindow.scrollToLastFilter() {
        val body = nodes().single { node ->
            SemanticsActions.ScrollBy in node.config && node.testSubtree().any { it.hasTestLabel(russianText(R.string.ui_status)) }
        }
        val extent = body.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
        assertTrue(checkNotNull(body.config[SemanticsActions.ScrollBy].action)(0f, extent))
        settle()
    }

    private suspend fun SettingsTestWindow.editFirstYear(year: String) {
        val from = nodes().filter { SemanticsActions.SetText in it.config }.minBy { it.boundsInRoot.left }
        assertTrue(checkNotNull(from.config[SemanticsActions.SetText].action)(AnnotatedString(year)))
        settle()
    }
}
