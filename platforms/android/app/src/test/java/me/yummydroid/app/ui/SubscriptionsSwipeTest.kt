package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.LoadState
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubscriptionsSwipeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val item = VideoSubscription(7L, "Тихий город", "", "Player", "Studio")
    private val browser = SubscriptionBrowser()
    private val opened = mutableListOf<Long>()
    private var primary = 0

    @Test
    fun consecutiveSwipesReachTheEmptyTabAndReturnWithoutOpeningTheOnlyPoster() {
        show()
        val poster = compose.onNodeWithText(item.title)
        poster.performTouchInput { swipeLeft() }
        assertSettled("Озвучка")
        dragLeft()
        assertSettled("Субтитры")
        compose.onNodeWithText("Подходящих подписок нет").assertIsDisplayed()
        poster.assertDoesNotExist()
        dragLeft()
        assertSettled("Субтитры")
        compose.onRoot().performTouchInput { swipeRight() }
        assertSettled("Озвучка")
        poster.performTouchInput { swipeRight() }
        assertSettled("Все")
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        poster.performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(item.animeId), opened) }
    }

    @Test
    fun cancellationAndImmediateReselectionRestoreTheWholePage() {
        show()
        compose.mainClock.autoAdvance = false
        try {
            dragLeft(release = false)
            compose.mainClock.advanceTimeByFrame()
            compose.onRoot().performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(600)
            assertSettled("Все")

            dragLeft()
            // Both inputs can land before the next composition sees the intermediate selection.
            compose.onNodeWithText("Все").performClick()
            compose.mainClock.advanceTimeBy(600)
            assertSettled("Все")

            dragLeft()
            compose.mainClock.advanceTimeBy(80)
            compose.onNodeWithText("Субтитры").performTouchInput { click() }
            compose.mainClock.advanceTimeBy(600)
            assertSettled("Субтитры")
            compose.onNodeWithText("Подходящих подписок нет").assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun swipingBetweenIdenticalGridsPreservesEachScrollPosition() {
        show(List(48) { item.copy(animeId = it + 1L, title = "Тайтл $it") })
        compose.onRoot().performTouchInput { swipeUp() }
        val saved = compose.runOnIdle { browser.scroll.firstVisibleItemIndex to browser.scroll.firstVisibleItemScrollOffset }
        assertTrue(saved.first > 0)
        dragLeft()
        assertSettled("Озвучка")
        compose.runOnIdle { assertEquals(0, browser.scroll.firstVisibleItemIndex) }
        compose.onRoot().performTouchInput { swipeRight() }
        assertSettled("Все")
        compose.runOnIdle {
            assertEquals(saved, browser.scroll.firstVisibleItemIndex to browser.scroll.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun arrowAfterSwipeKeepsFocusOnTheSelectedTabAndDownReachesThePoster() {
        show()
        dragLeft()
        assertSettled("Озвучка")
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(view.parent).callWindowFocusChanged(true)
            view.requestFocusFromTouch()
        }
        compose.onNodeWithText("Озвучка").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Все").assertIsSelected().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText(item.title).assertIsFocused()
    }

    private fun show(rows: List<VideoSubscription> = listOf(item)) {
        val state = SubscriptionInboxState(LoadState.Ready(rows))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                YummyDroidTheme {
                    primary = MaterialTheme.colorScheme.primary.toArgb()
                    SubscriptionsScreen(
                        browser, 412.dp, state, onOpenAnime = { opened += it },
                        onUnsubscribe = { error("Unexpected unsubscribe") }, onRefresh = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun dragLeft(release: Boolean = true) {
        compose.onRoot().performTouchInput {
            down(percentOffset(0.85f, 0.6f))
            moveTo(percentOffset(0.65f, 0.6f))
            moveTo(percentOffset(0.35f, 0.6f))
            if (release) up()
        }
    }

    private fun assertSettled(expected: String) {
        // Semantics switch immediately. The plate follows the actual slide fraction.
        val selected = compose.onNodeWithText(expected).assertIsSelected().assertIsDisplayed()
        for (other in listOf("Все", "Озвучка", "Субтитры") - expected) {
            compose.onNodeWithText(other).assertIsNotSelected()
        }
        val bounds = selected.fetchSemanticsNode().boundsInWindow
        val image = compose.runOnIdle { compose.activity.window.decorView.drawToBitmap() }
        try {
            assertEquals(primary, image.getPixel(bounds.left.toInt() + 5, bounds.center.y.toInt()), expected)
        } finally {
            image.recycle()
        }
    }
}
