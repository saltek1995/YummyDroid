package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-mdpi")
class PhoneDiscoveryDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun cancelAfterClearingLeavesTheAppliedCatalogQueryAlone() {
        var closed = 0
        phone(fontScale = 1.8f) {
            SearchDialog(
                query = "Initial",
                onQueryChange = { error("Catalog draft leaked") },
                onSubmitQuery = { error("Unexpected submission") },
                onDismiss = { closed++ },
            )
        }
        compose.onNodeWithContentDescription("Clear").performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNodeWithText("Cancel").assertHeightIsAtLeast(48.dp).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, closed) }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun phoneLandscapeRejectsShortImeInputAndSubmitsLatestDraftByTouch() {
        val submissions = mutableListOf<String>()
        var closed = 0
        phone {
            SearchDialog(
                query = "", onQueryChange = { error("Catalog draft leaked") },
                onSubmitQuery = { submissions += it }, onDismiss = { closed++ },
            )
        }
        val input = compose.onNode(hasSetTextAction())
        input.performTextReplacement("A")
        input.performImeAction()
        compose.onNodeWithText("Enter at least 2 characters").assertIsDisplayed()
        compose.onNodeWithText("Search").assertIsNotEnabled()
        input.performTextReplacement("A title")
        compose.onNodeWithText("Search").assertHeightIsAtLeast(48.dp).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("A title"), submissions)
            assertEquals(1, closed)
        }
    }

    @Test
    fun missingCatalogEntriesStayEditableAndApplyOnlyOnConfirmation() {
        val initial = BrowseFilters(types = setOf("Missing"), fromYear = 2001)
        val applied = mutableListOf<BrowseFilters>()
        phone { Filters(initial) { applied += it } }
        compose.onNodeWithText("Unfinished").assertDoesNotExist()
        compose.onNodeWithText("Advanced mode").assertDoesNotExist()
        compose.onNodeWithText("Type").performScrollTo().performClick()
        compose.onNode(hasText("Missing") and isSelectable()).performScrollTo().performClick()
        compose.onNodeWithText("Apply").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(initial.copy(types = emptySet())), applied) }
    }

    @Test
    fun guestsCanApplyTheUnfinishedHistoryFilterWithoutOpeningAdvancedMode() {
        val applied = mutableListOf<BrowseFilters>()
        phone { Filters(BrowseFilters(), isHistory = true) { applied += it } }
        compose.onNodeWithText("Unfinished").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(0, applied.size) }
        compose.onNodeWithText("Apply").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(BrowseFilters(unfinishedOnly = true)), applied) }
    }

    @Test
    fun nextMovesBetweenStackedRangeFieldsAndDoneDoesNotApply() {
        phone(fontScale = 1.8f) {
            Filters(BrowseFilters(fromYear = 2001)) { error("Cancelled draft applied") }
        }
        compose.onNodeWithText("Year").performScrollTo().performClick()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performScrollTo().performClick().performTextReplacement("200")
        fields[0].assertTextContains("200").performTextReplacement("2005")
        fields[0].performImeAction()
        fields[1].assertIsFocused().performTextReplacement("2015")
        fields[1].performImeAction()
        compose.onNodeWithText("2005 - 2015").assertExists()
        compose.onNode(hasContentDescription("Cancel") or hasText("Cancel"))
            .assertHeightIsAtLeast(48.dp).performClick()
    }

    @Composable
    private fun Filters(initial: BrowseFilters, isHistory: Boolean = false, apply: (BrowseFilters) -> Unit) {
        FiltersDialogAccordion(
            filters = initial, auth = AuthUiState(), catalogState = LoadState.Ready(FilterCatalog.Empty),
            offlineEntries = emptyList(), forcedOfflineMode = false, onApply = apply,
            isHistory = isHistory,
            onReset = { error("Unexpected reset") }, onRetryCatalog = {}, onDismiss = {},
        )
    }

    private fun phone(fontScale: Float = 1f, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides InterfaceMode.Phone,
                LocalUiLanguage provides ContentLanguage.English,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                YummyDroidTheme { content() }
            }
        }
    }
}
