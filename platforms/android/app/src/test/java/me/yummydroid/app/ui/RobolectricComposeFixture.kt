package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
abstract class RobolectricComposeFixture {
    @get:Rule val compose = createComposeRule()

    protected fun setEnglishContent(
        vararg locals: ProvidedValue<*>,
        initialSection: BrowseSection = BrowseSection.Catalog,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController(initialSection) },
                LocalUiLanguage provides ContentLanguage.English,
                *locals,
            ) {
                YummyDroidTheme(content)
            }
        }
    }

    protected fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    protected fun awaitDisplayedText(text: String) {
        awaitText(text)
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
