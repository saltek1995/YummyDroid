package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w640dp-h320dp-land-mdpi")
class CommunityMessagesLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun largeTextAndConcurrentErrorsLeaveTheDraftAndSendActionReachable() {
        val client = OkHttpClient.Builder().addInterceptor { error("A missing session must not reach the network") }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides InterfaceMode.Phone,
                LocalUiLanguage provides ContentLanguage.English,
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.4f),
            ) {
                YummyDroidTheme {
                    CommunityMessages(repository, 42, 7, "Peer") { error("Unexpected dismissal") }
                }
            }
        }
        val errors = listOf("Could not load messages.", "Could not check whether this user is blocked.")
        compose.waitUntil(timeoutMillis = 5_000) {
            errors.all { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        }
        errors.forEach { compose.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        val draft = "First line\nSecond line\nThird line"
        compose.onNode(hasSetTextAction()).assertIsDisplayed().performTextReplacement(draft)
        compose.onNode(hasSetTextAction()).assertTextContains(draft).assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertHeightIsAtLeast(48.dp)
            .assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Refresh").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
    }
}
