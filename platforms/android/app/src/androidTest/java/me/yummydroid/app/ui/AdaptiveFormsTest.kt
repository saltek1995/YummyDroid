package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class AdaptiveFormsTest {
    @get:Rule val compose = createComposeRule()

    private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                YummyDroidTheme { ShelfTheme(content) }
            }
        }
    }

    @Test
    fun catalogStringsTrackTheViewerLanguageAndReformattedCounts() {
        var language by mutableStateOf(ContentLanguage.Russian)
        var count by mutableIntStateOf(11)
        show {
            CompositionLocalProvider(
                LocalUiLanguage provides language,
                LocalUiStrings provides rememberUiStrings(language),
            ) {
                Column {
                    androidx.compose.material3.Text(uiText(R.string.ui_library))
                    androidx.compose.material3.Text(uiText(R.string.collection_size, count))
                }
            }
        }
        compose.onNodeWithText("Библиотека").assertIsDisplayed()
        compose.onNodeWithText("11 аниме").assertIsDisplayed()
        compose.runOnIdle { language = ContentLanguage.English }
        compose.onNodeWithText("Library").assertIsDisplayed()
        compose.onNodeWithText("Anime (11)").assertIsDisplayed()
        compose.runOnIdle { count = 203 }
        compose.onNodeWithText("Anime (203)").assertIsDisplayed()
    }

    @Test
    fun longPosterTitleKeepsItsCountAndAuthorInsideTheCaption() {
        val title = "Very long poster title ".repeat(20)
        val owner = "Author ".repeat(14)
        var expanded by mutableStateOf(false)
        show(fontScale = 1.55f) {
            CatalogPosterCaption(title, owner, expanded, Modifier.size(182.dp, 194.dp), "124")
        }
        for (focus in listOf(false, true, false)) {
            compose.runOnIdle { expanded = focus }
            val heading = compose.onNodeWithText(title).assertIsDisplayed()
            val footer = compose.onNodeWithText("124 • $owner").assertIsDisplayed()
            val bounds = footer.getUnclippedBoundsInRoot()
            assertTrue(heading.getUnclippedBoundsInRoot().bottom <= bounds.top)
            footer.assertHeightIsAtLeast(15.dp)
            val layout = mutableListOf<TextLayoutResult>()
            heading.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            assertTrue(layout.single().lineCount in 1..(if (focus) AnimeCardExpandedTitleLines else 2))
        }
    }

    @Test
    fun filterAndDownloadRowsExposeTheirCurrentStateAndAction() {
        var checked by mutableStateOf(false)
        var selected by mutableStateOf(false)
        var missing by mutableStateOf(true)
        var expanded by mutableStateOf(false)
        var missingLabel = ""
        show {
            missingLabel = uiText(UiStringKey.DownloadMissingEpisodesOnly)
            Column {
                AccordionHeader("Годы", expanded = expanded, active = false, onClick = { expanded = !expanded })
                SelectableFilterRow("Жанр", checked, { checked = !checked })
                SelectableFilterRow("Сортировка", selected, { selected = true }, singleChoice = true)
                DownloadMissingOnlyRow(missing) { missing = !missing }
            }
        }
        compose.onNodeWithText("Годы").performSemanticsAction(SemanticsActions.Expand)
        compose.onNodeWithText("Годы").performSemanticsAction(SemanticsActions.Collapse)
        compose.onNodeWithText("Жанр").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Сортировка")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected().performClick().assertIsSelected()
        compose.onNodeWithText(missingLabel).assertIsOn().performClick().assertIsOff()
        compose.runOnIdle { assertFalse(expanded) }
    }

    @Test
    fun detailsSectionTitleAndSummaryStayCenteredWhenTheTitleWraps() {
        val title = "Порядок выхода аниме"
        val summary = "Активно 3"
        var width by mutableStateOf(268.dp)
        show(fontScale = 1.4f) {
            Box(Modifier.requiredWidth(width)) {
                AccordionHeader(title, summary = summary, expanded = false, active = true,
                    onClick = {}, sectionHeader = true)
            }
        }
        for (size in listOf(268.dp, 600.dp)) {
            compose.runOnIdle { width = size }
            val header = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
            for (label in listOf(title, summary)) {
                val node = compose.onNodeWithText(label, useUnmergedTree = true)
                val bounds = node.getUnclippedBoundsInRoot()
                assertEquals((header.left + header.right).value, (bounds.left + bounds.right).value, 1f)
                val results = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                val layout = results.single()
                for (line in 0 until layout.lineCount) {
                    assertEquals(layout.size.width.toFloat(), layout.getLineLeft(line) + layout.getLineRight(line), 2f)
                }
            }
        }
    }

    @Test
    fun yearFieldsStackWhenNarrowAndKeepTheEditedValueAfterResize() {
        var width by mutableStateOf(210.dp)
        show(fontScale = 1.4f) {
            Column(Modifier.requiredWidth(width)) {
                RangeAccordionSection(
                    "year", "Год", "", "year", {}, "От", "До", "1995", "2026",
                    KeyboardType.Number, { it }, {}, {}, { false },
                )
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        assertTrue(fields[1].getUnclippedBoundsInRoot().top > fields[0].getUnclippedBoundsInRoot().bottom)
        fields[0].performTextReplacement("2001")
        compose.runOnIdle { width = 440.dp }
        val start = fields[0].getUnclippedBoundsInRoot()
        val end = fields[1].getUnclippedBoundsInRoot()
        assertEquals(start.top, end.top)
        assertTrue(start.right < end.left)
        fields[0].assertTextContains("2001")
    }

    @Test
    fun narrowDownloadKeepsSizeAndSpeedVisibleBesideTheActions() {
        val task = DownloadTaskUi(
            id = 1, animeId = 1, videoId = 1, title = "Аниме", episodeTitle = "Серия 123",
            progress = .42f, state = DownloadTaskState.Running, downloadedBytes = 598765432,
            totalBytes = 1398765432, bytesPerSecond = 3456789,
        )
        var speed = ""
        var size = ""
        show(fontScale = 1.55f) {
            speed = localizedByteSize(task.bytesPerSecond).replace(' ', '\u00a0')
            size = localizedByteSize(task.downloadedBytes).replace(' ', '\u00a0')
            Box(Modifier.requiredWidth(236.dp)) {
                DownloadTaskCard(task, {}, {}, {}, {})
            }
        }
        compose.waitForIdle()
        for (text in listOf(size, speed)) {
            val result = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, substring = true, useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            val layout = result.single()
            val last = layout.lineCount - 1
            assertEquals(text, layout.layoutInput.text.length, layout.getLineEnd(last))
            assertFalse(text, layout.isLineEllipsized(last))
            assertTrue(text, layout.getLineBottom(last) <= layout.size.height + 1f)
        }
    }
}
