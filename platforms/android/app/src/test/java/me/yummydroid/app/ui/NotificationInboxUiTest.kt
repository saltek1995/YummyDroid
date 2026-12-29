package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.NotificationInboxSnapshot
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.ProfileNotificationCategory
import me.yummydroid.app.data.CachedProfileNotifications
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.siteNotification
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class NotificationInboxUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun hiddenPageStillOffersAppendAndKeepsTheFilterOnRetry() {
        var requests = 0
        val paging = mutableStateOf(PagingUiState(nextOffset = 80))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    NotificationList(
                        state = NotificationInboxSnapshot(rows = emptyList(), paging = paging.value),
                        onOpenNotification = {}, onMarkRead = {}, onMarkAllRead = {}, onDelete = {},
                        filteredEmpty = true,
                        onLoadMore = {
                            requests++
                            paging.value = paging.value.copy(error = "Test error")
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("Load more notifications").performClick()
        compose.onNodeWithText("Test error").assertIsDisplayed()
        compose.onNodeWithText("No notifications in the selected categories").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle { assertEquals(2, requests) }
    }

    @Test
    fun offlineViewHasNoWriteActionsAndRejectsLateDataFromAnotherProfile() {
        val viewer = mutableLongStateOf(42L)
        val saved = CachedProfileNotifications(
            42, 1_700_000_000_000,
            listOf(siteNotification(1, title = "Visible"), siteNotification(2, title = "Muted").copy(type = "news")),
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    OfflineNotificationInbox(viewer.longValue, setOf(ProfileNotificationCategory.News), { saved }, {})
                }
            }
        }
        compose.onNodeWithText("Visible").assertIsDisplayed()
        compose.onNodeWithText("Muted").assertDoesNotExist()
        compose.onNodeWithText("Read-only", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mark read").assertDoesNotExist()
        compose.onNodeWithText("Mark all read").assertDoesNotExist()
        compose.onNodeWithContentDescription("Select notifications").assertDoesNotExist()
        compose.onNodeWithContentDescription("Refresh").assertDoesNotExist()
        compose.runOnIdle { viewer.longValue = 71L }
        compose.onNodeWithText("Visible").assertDoesNotExist()
        compose.onNodeWithText("No saved notifications.", substring = true).assertIsDisplayed()
    }

    @Test
    fun tappingAnOfflineRowRevealsEverySavedLineAndSwitchingProfilesClosesIt() {
        val viewer = mutableLongStateOf(42L)
        val title = (1..5).joinToString("\n") { "Title line $it" }
        val body = (1..40).joinToString("\n") { "Message line $it" }
        val saved = CachedProfileNotifications(42, 123, listOf(siteNotification(1, title, body)))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme { OfflineNotificationInbox(viewer.longValue, emptySet(), { saved }, {}) }
            }
        }
        compose.onNodeWithText(title).performClick()
        listOf(title, body).forEach { text ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(text.lines().size, layout.lineCount)
            assertFalse(layout.isLineEllipsized(layout.lineCount - 1))
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
        }
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mark read").assertDoesNotExist()
        compose.runOnIdle { viewer.longValue = 71L }
        compose.onNodeWithText(body).assertDoesNotExist()
        compose.onNodeWithText("No saved notifications.", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun remoteScrollsTheOfflineReaderInBothDirections() {
        val body = (1..70).joinToString("\n") { "Message line $it" }
        // The dialog has its own Android window. Exercise the reader here and window focus on device.
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    NotificationReader(siteNotification(2, text = body), LocalAppNavigationController.current::scrollFocusedRegion)
                }
            }
        }
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        scroll.performSemanticsAction(SemanticsActions.RequestFocus)
        scroll.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.mainClock.advanceTimeBy(300)
        val range = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val afterDown = compose.runOnIdle { range.value() }
        assertTrue(afterDown > 0f)
        scroll.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.mainClock.advanceTimeBy(300)
        assertTrue(compose.runOnIdle { range.value() } < afterDown)
        scroll.assertIsFocused()
    }
}
