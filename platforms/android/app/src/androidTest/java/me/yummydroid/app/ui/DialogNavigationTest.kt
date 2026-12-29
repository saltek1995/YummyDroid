package me.yummydroid.app.ui

import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.NextTitleSuggestion
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.LoadState
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class DialogNavigationTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var hostView: View

    // Compose can restore the selected node before WindowManager routes keys back to its window.
    private fun awaitHostInput() {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnUiThread { hostView.hasWindowFocus() }
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            hostView = LocalView.current
            val input = LocalInputModeManager.current
            val ready = remember { mutableStateOf(false) }
            LaunchedEffect(input) {
                input.requestInputMode(InputMode.Keyboard)
                ready.value = true
            }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme { if (ready.value) content() }
            }
        }
        compose.waitForIdle()
    }

    private fun press(key: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
        compose.waitForIdle()
    }

    @Test
    fun jumpingToLastSettingsSectionFocusesItsFirstControlAndRestoresItAfterBack() {
        var sections = ""
        var network = ""
        var domains = ""
        show {
            sections = uiText(R.string.ux_sections)
            network = uiText(UiStringKey.SettingsNetworkAndApp)
            domains = uiText(UiStringKey.SiteDomains)
            SettingsDialog(
                settings = AppSettings(),
                offlineEntries = LoadState.Ready(emptyList()),
                appContentCacheSizeBytes = 0L,
                updateState = UpdateCheck.Idle,
                onSettingsChange = {},
                onClearAppContentCache = {},
                onCheckForUpdates = {},
                onRegisterModalInputActionHandler = {},
                onDismiss = {},
            )
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        val action = hasClickAction() and isEnabled()
        val section = hasText(network) and action
        val picker = hasContentDescription(sections) and action
        if (compose.onAllNodes(picker).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNode(picker).performClick()
            compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasDialogTitle(sections)))
                .performScrollToNode(section)
        }
        compose.onNode(section).performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        val first = compose.onNodeWithText(domains)
        first.assertIsDisplayed().assertIsFocused()
        awaitHostInput()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(isDialog()).assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        awaitHostInput()
        compose.onNode(isDialog()).assertDoesNotExist()
        first.assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun ratingFocusStartsOnSavedScore() {
        var label = ""
        val ratings = mutableListOf<Int?>()
        show {
            label = uiText(UiStringKey.Rating)
            DetailsHeroRatingDialog(true, 1L, AnimeRatingSummary(userRating = 7), {}, { ratings += it })
        }
        val saved = compose.onNodeWithContentDescription("$label 7")
        saved.assertIsSelected().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithContentDescription("$label 6").assertIsFocused()
        compose.onNodeWithText("6/10").assertDoesNotExist()
        saved.assertIsSelected()
        assertTrue(ratings.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(6), ratings)
    }

    @Test
    fun ratingStarsAdaptToAvailableWidthAndAcceptTheLastScore() {
        var label = ""
        val ratings = mutableListOf<Int?>()
        show {
            label = uiText(UiStringKey.Rating)
            DetailsHeroRatingDialog(true, 1L, AnimeRatingSummary(userRating = null), {}, { ratings += it })
        }
        val stars = (1..10).map { compose.onNodeWithContentDescription("$label $it").assertIsDisplayed() }
        val bounds = stars.map { it.getUnclippedBoundsInRoot() }
        val width = bounds.maxOf { it.right } - bounds.minOf { it.left }
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.top == right.top && left.right <= right.left })
        // Weighted columns may differ by one pixel after rounding.
        assertTrue(bounds.all { it.bottom - it.top >= 48.dp && it.right - it.left >= width / 10 - 1.dp })
        stars.last().performClick()
        assertEquals(listOf(10), ratings)
    }

    @Test
    fun dismissingRatingPreviewLeavesSavedScoreAlone() {
        var close = ""
        var title = ""
        var label = ""
        var dismissals = 0
        show {
            close = uiText(UiStringKey.Close)
            title = uiText(UiStringKey.RateAnime)
            label = uiText(UiStringKey.Rating)
            DetailsHeroRatingDialog(
                true, 1L, AnimeRatingSummary(userRating = 7),
                onDismiss = { dismissals++ },
                onSelected = { error("Unexpected rating change") },
            )
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription("$label 8").assertIsFocused()
        compose.onNodeWithText(title).assertDoesNotExist()
        compose.onNodeWithContentDescription(close).assertDoesNotExist()
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, dismissals)
    }

    @Test
    fun selectingTheSavedStarAgainRemovesTheRating() {
        var label = ""
        val ratings = mutableListOf<Int?>()
        show {
            label = uiText(UiStringKey.Rating)
            DetailsHeroRatingDialog(true, 1L, AnimeRatingSummary(userRating = 7), {}, { ratings += it })
        }
        compose.onNodeWithContentDescription("$label 7").assertIsSelected().performClick()
        assertEquals(listOf<Int?>(null), ratings)
    }

    @Test
    fun emptySubscriptionsFocusRefreshAndBackClosesThePage() {
        var refresh = ""
        var close = ""
        var title = ""
        var refreshes = 0
        var dismissals = 0
        show {
            refresh = uiText(UiStringKey.Refresh)
            close = uiText(UiStringKey.Close)
            title = uiText(UiStringKey.Subscriptions)
            ProfileSubscriptionsDialog(
                SubscriptionInboxState(), {}, {}, { refreshes++ }, { dismissals++ },
            )
        }
        compose.assertCatalogPage(title)
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithContentDescription(close).assertDoesNotExist()
        compose.onNodeWithContentDescription(refresh).assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, refreshes)
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, dismissals)
    }

    @Test
    fun singleSubscriptionOpensSeparatelyFromUnsubscribe() {
        val item = VideoSubscription(7L, "Fixture", "", "Player", "Voice")
        var open: Long? = null
        var remove = ""
        var cancel = ""
        show {
            remove = uiText(R.string.ux_unsubscribe)
            cancel = uiText(UiStringKey.Cancel)
            Box(Modifier.navigationFocusBoundary()) {
                ProfileSubscriptionsDialog(
                    SubscriptionInboxState(LoadState.Ready(listOf(item))), { open = it }, { error("Unsubscribe requires confirmation") }, {}, {},
                )
            }
        }
        val poster = compose.onNodeWithText(item.title)
        val action = compose.onNodeWithText(remove)
        action.assertIsDisplayed()
        assertTrue(action.getUnclippedBoundsInRoot().top >= poster.getUnclippedBoundsInRoot().bottom)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        poster.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        action.assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(isDialog()).assertExists()
        compose.onNode(hasText(remove) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasDialogTitle(remove)).performSemanticsAction(SemanticsActions.Dismiss)
        compose.onNodeWithText(cancel).assertDoesNotExist()
        awaitHostInput()
        action.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(cancel).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(null, open) }
        awaitHostInput()
        action.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        poster.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(item.animeId, open) }
    }

    @Test
    fun resumeChoiceConfirmsResumeWithoutAnExtraDirection() {
        val video = VideoVariant(
            id = 1L, animeId = 1L, player = "Player", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = 600, views = 0,
        )
        var resumes = 0
        show { PlayerResumeChoiceDialog(video, 60_000L, { error("Restarted") }, { resumes++ }, {}) }
        compose.onNode(isFocused()).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, resumes)
    }

    @Test
    fun downloadPagerRemainsReachableWhenEveryEpisodeOnTheFirstPageIsSaved() {
        val videos = (1..13).map { number ->
            VideoVariant(
                id = number.toLong(), animeId = 1L, player = "CVH", dubbing = "Voice", episode = number.toString(),
                url = "https://media.invalid/$number.mp4", index = number, durationSeconds = 600, views = 0,
            )
        }
        lateinit var next: String
        lateinit var previous: String
        lateinit var jump: String
        lateinit var last: String
        var closed = false
        show {
            next = uiText(R.string.ui_next_6ff11d)
            previous = uiText(R.string.ui_previous)
            jump = uiText(R.string.ux_jump_episode)
            last = uiText(R.string.client_download_episode, "13")
            DownloadPlanDialog(
                1L, "Title", videos, videos.first(), PreferredQuality.Auto,
                onResolveSampledQualities = { voices, _ -> voices.associateWith { listOf(PreferredQuality.P720) } },
                onConfirm = { error("Paging must not start a download") },
                onDismiss = { closed = true },
                downloaded = (1L..12L).toSet(),
            )
        }
        compose.onNodeWithText(last).assertDoesNotExist()
        val forward = compose.onNodeWithContentDescription(next)
        forward.assertIsDisplayed().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        var pages = 0
        while (compose.onAllNodes(hasText(last)).fetchSemanticsNodes().isEmpty()) {
            assertTrue(++pages <= 3)
            forward.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        val grid = compose.onNodeWithText(last).fetchSemanticsNode().root as ViewRootForTest
        fun awaitGridInput() = compose.waitUntil(5_000) { compose.runOnUiThread { grid.view.hasWindowFocus() } }
        awaitGridInput()
        compose.onNodeWithContentDescription(previous).assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        // The hardware event and the dialog's focus update are dispatched on separate frames.
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(jump) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(jump).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        // Dispatch to the nested dialog, since a visible keyboard consumes the first hardware Back.
        compose.onNode(hasDialogTitle(jump)).assertIsDisplayed().pressDialogBack()
        compose.waitUntil(5_000) { compose.onAllNodes(hasDialogTitle(jump)).fetchSemanticsNodes().isEmpty() }
        awaitGridInput()
        compose.onNodeWithContentDescription(jump).assertIsFocused()
        compose.onNodeWithText(last).assertIsDisplayed()
        assertTrue(!closed)
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText(last).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(last).assertIsSelected()
        press(KeyEvent.KEYCODE_BACK)
        assertTrue(closed)
    }

    @Test
    fun cancellingResumeKeepsEpisodeFocusAndStartingDoesNotRequestFocusBack() {
        val video = VideoVariant(
            id = 5L, animeId = 1L, player = "Player", dubbing = "Voice", episode = "5",
            url = "", index = 5, durationSeconds = 600, views = 0,
        )
        val events = mutableListOf<String>()
        val visible = mutableStateOf(true)
        val episodes = ClientTitleEpisodes(
            EpisodeCatalog(listOf(video)), video.groupKey, HeroResumeTarget(video, 60_000L), emptyList(),
            onPlay = { selected, ms -> events += "play " + selected.id + " at " + ms },
            onSelect = {},
        )
        lateinit var episodeLabel: String
        lateinit var resumeLabel: String
        show {
            episodeLabel = video.localizedEpisodeTitle()
            resumeLabel = uiText(R.string.client_episode_resume, formatPlaybackTime(60_000L))
            if (visible.value) ClientTitleEpisodeDialog(
                episodes,
                offline = false,
                onDismiss = { events += "restore" },
                beforePlay = { visible.value = false; events += "close" },
            )
        }
        val row = compose.onNodeWithText(episodeLabel)
        row.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(resumeLabel).assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        row.assertIsFocused()
        assertTrue(events.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(resumeLabel).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitHostInput()
        assertEquals(listOf("close", "play 5 at 60000"), events)
    }

    @Test
    fun nextTitleConfirmsWithoutAnExtraDirection() {
        var confirms = 0
        show { PlayerNextTitleDialog(NextTitleSuggestion(1, 2, 3, "Next"), { confirms++ }, {}) }
        compose.onNode(isFocused()).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, confirms)
    }

    @Test
    fun selectedStatusGetsFocusAndBackRestoresTheTriggerWithoutChangingTheMark() {
        val selected = mutableListOf<UserAnimeListMark?>()
        lateinit var label: String
        show {
            label = uiText(R.string.ux_choose_status)
            TestTitleMarkControls(
                mark = UserAnimeMark(list = UserAnimeListMark.Watched),
                onSelectListMark = { selected += it },
                onToggleFavorite = {},
            )
        }
        val trigger = compose.onNodeWithContentDescription(label)
        trigger.performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        val options = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        options.assertCountEquals(6)
        val bounds = options[3].getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left <= 288.dp)
        options[3].assertIsSelected().assertIsFocused()
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_UP) }
        options[0].assertIsDisplayed().assertIsFocused()
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        options[5].assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        options.assertCountEquals(0)
        awaitHostInput()
        trigger.assertIsFocused()
        assertTrue(selected.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        options[3].assertIsSelected().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        options.assertCountEquals(0)
        assertEquals(listOf<UserAnimeListMark?>(UserAnimeListMark.Planned), selected)
    }
}
