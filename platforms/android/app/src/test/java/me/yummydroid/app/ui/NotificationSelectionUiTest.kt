package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.LoadState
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
class NotificationSelectionUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun confirmOnlyShownRowsKeepFailuresSelectedAndResetOnAccountSwitch() {
        val profile = mutableStateOf(4801L)
        val notices = mutableStateOf(
            listOf(
                siteNotification(1, title = "First"),
                siteNotification(2, title = "Second", viewed = true),
                siteNotification(3, title = "Hidden").copy(type = "news"),
            ),
        )
        val attempts = mutableListOf<Set<Long>>()
        val delete: (Long, Set<Long>, (Set<Long>) -> Unit) -> Unit = { owner, ids, done ->
            assertEquals(4801L, owner)
            attempts += ids
            notices.value = notices.value.filterNot { it.id == 1L }
            done(setOf(2L))
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalDeleteProfileNotifications provides delete,
            ) {
                YummyDroidTheme {
                    ProfileNotificationsDialog(
                        notificationsState = LoadState.Ready(notices.value), profileId = profile.value,
                        onOpenNotification = { error("Opened notification") }, onMarkRead = { error("Marked read") },
                        onMarkAllRead = { error("Marked all read") }, onDelete = { error("Single delete") },
                        onRefresh = {}, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Notification categories").performClick()
        compose.onNodeWithText("News and announcements").performClick()
        compose.onNodeWithText("Apply").performClick()
        val select = compose.onNodeWithContentDescription("Select notifications")
        select.performClick()
        compose.onNodeWithText("Hidden").assertDoesNotExist()
        compose.onNodeWithText("Delete selected (0)").assertIsNotEnabled()
        compose.onNodeWithText("Select all shown").performClick()
        compose.onNodeWithText("First").assertIsOn()
        compose.onNodeWithText("Second").assertIsOn()
        val deleteSelected = compose.onNodeWithText("Delete selected (2)")
        deleteSelected.performClick()
        compose.onNodeWithText("Delete the selected notifications (2)", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(attempts.isEmpty()) }
        deleteSelected.performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Could not delete 1", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Delete selected (1)").assertIsDisplayed()
        compose.onNodeWithText("First").assertDoesNotExist()
        compose.onNodeWithText("Second").assertIsOn()
        compose.runOnIdle {
            assertEquals(listOf(setOf(1L, 2L)), attempts)
            profile.value = 4802L
        }
        select.performClick()
        compose.onNodeWithText("Second").assertIsOff()
        compose.onNodeWithText("Hidden").assertIsOff()
    }
}
