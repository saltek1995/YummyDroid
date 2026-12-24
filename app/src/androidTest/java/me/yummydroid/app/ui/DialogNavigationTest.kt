package me.yummydroid.app.ui

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.NextTitleSuggestion
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.AppSettings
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

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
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
    fun jumpingToLastSettingsSectionFocusesItsFirstControl() {
        var sections = ""
        var network = ""
        var domains = ""
        show {
            sections = uiText(R.string.ux_sections)
            network = uiText(UiStringKey.SettingsNetworkAndUpdates)
            domains = uiText(UiStringKey.SiteDomains)
            SettingsDialog(
                settings = AppSettings(),
                offlineEntries = LoadState.Ready(emptyList()),
                appContentCacheSizeBytes = 0L,
                updateState = LoadState.Ready(null),
                onSettingsChange = {},
                onDeleteOfflineVideo = { _, _, _ -> },
                onDeleteOfflineAnime = {},
                onRefreshOfflineDownloads = {},
                onClearAppContentCache = {},
                onCheckForUpdates = {},
                onRegisterModalInputActionHandler = {},
                onDismiss = {},
            )
        }
        compose.onNodeWithContentDescription(sections).performClick()
        compose.onNodeWithText(network).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText(network).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(domains).assertIsDisplayed().assertIsFocused()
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
        compose.onNodeWithText("6/10").assertIsDisplayed()
        saved.assertIsSelected()
        assertTrue(ratings.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(6), ratings)
    }

    @Test
    fun ratingStarsFormOneRowAndAcceptTheLastScore() {
        var label = ""
        val ratings = mutableListOf<Int?>()
        show {
            label = uiText(UiStringKey.Rating)
            DetailsHeroRatingDialog(true, 1L, AnimeRatingSummary(userRating = null), {}, { ratings += it })
        }
        val stars = (1..10).map { compose.onNodeWithContentDescription("$label $it").assertIsDisplayed() }
        val bounds = stars.map { it.getUnclippedBoundsInRoot() }
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.top == right.top && left.left < right.left })
        stars.last().performClick()
        assertEquals(listOf(10), ratings)
    }

    @Test
    fun dismissingRatingPreviewLeavesSavedScoreAlone() {
        var close = ""
        var dismissals = 0
        show {
            close = uiText(UiStringKey.Close)
            DetailsHeroRatingDialog(
                true, 1L, AnimeRatingSummary(userRating = 7),
                onDismiss = { dismissals++ },
                onSelected = { error("Unexpected rating change") },
            )
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("8/10").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, dismissals)
        compose.onNodeWithContentDescription(close).performClick()
        assertEquals(2, dismissals)
    }

    @Test
    fun subscriptionsKeepCloseAndRefreshReachableWithAnEmptyList() {
        var refresh = ""
        var close = ""
        var refreshes = 0
        var dismissals = 0
        show {
            refresh = uiText(UiStringKey.Refresh)
            close = uiText(UiStringKey.Close)
            ProfileSubscriptionsDialog(
                LoadState.Ready(emptyList()), {}, {}, { refreshes++ }, { dismissals++ },
            )
        }
        compose.onNodeWithContentDescription(close).assertIsDisplayed().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithContentDescription(refresh).assertIsFocused()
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
            ProfileSubscriptionsDialog(
                LoadState.Ready(listOf(item)), { open = it }, { error("Unsubscribe requires confirmation") }, {}, {},
            )
        }
        compose.onNodeWithContentDescription(remove).assertIsDisplayed().performClick()
        compose.onNodeWithText(cancel).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(null, open) }
        compose.onNodeWithText(item.title).performClick()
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
    fun nextTitleConfirmsWithoutAnExtraDirection() {
        var confirms = 0
        show { PlayerNextTitleDialog(NextTitleSuggestion(1, 2, 3, "Next"), { confirms++ }, {}) }
        compose.onNode(isFocused()).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, confirms)
    }

    @Test
    fun selectedStatusGetsFocusAndBackRestoresTheTriggerWithoutChangingTheMark() {
        val selected = mutableListOf<UserAnimeListMark>()
        lateinit var label: String
        show {
            label = uiText(R.string.ux_choose_status)
            AnimeMarkSegmentedControl(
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
        trigger.assertIsFocused()
        assertTrue(selected.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        options[3].assertIsSelected().assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        options.assertCountEquals(0)
        assertEquals(listOf(UserAnimeListMark.Planned), selected)
    }
}
