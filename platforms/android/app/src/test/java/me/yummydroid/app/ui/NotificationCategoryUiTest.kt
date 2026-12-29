package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
class NotificationCategoryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun cancelApplyAccountSwitchAndResetLeaveServerStateUntouched() {
        val profile = mutableStateOf(4001L)
        val notices = LoadState.Ready(listOf(siteNotification(1, title = "Episode notice")))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    ProfileNotificationsDialog(
                        notificationsState = notices, profileId = profile.value, onOpenNotification = {},
                        onMarkRead = { error("Unexpected mark") }, onMarkAllRead = { error("Unexpected mark all") },
                        onDelete = { error("Unexpected deletion") }, onRefresh = {}, onDismiss = {},
                    )
                }
            }
        }
        val categories = compose.onNodeWithContentDescription("Notification categories")
        val episodes = compose.onNodeWithText("New episodes")
        val notice = compose.onNodeWithText("Episode notice")
        categories.performClick()
        episodes.assertIsOn().performClick()
        compose.onNodeWithText("Cancel").performClick()
        notice.assertIsDisplayed()
        categories.performClick()
        episodes.assertIsOn().performClick()
        compose.onNodeWithText("Apply").performClick()
        notice.assertDoesNotExist()
        compose.onNodeWithText("No notifications in the selected categories").assertIsDisplayed()
        compose.runOnIdle { profile.value = 4002L }
        notice.assertIsDisplayed()
        compose.runOnIdle { profile.value = 4001L }
        notice.assertDoesNotExist()
        categories.performClick()
        episodes.assertIsOff()
        compose.onNodeWithText("Reset").performClick()
        episodes.assertIsOn()
        compose.onNodeWithText("Apply").performClick()
        notice.assertIsDisplayed()
    }
}
