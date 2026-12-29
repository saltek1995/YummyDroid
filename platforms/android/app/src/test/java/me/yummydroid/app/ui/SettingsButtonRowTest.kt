package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SubtitleAppearance
import me.yummydroid.app.defaultHomeSections
import me.yummydroid.app.ui.theme.YummySpacing
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w720dp-h1080dp-mdpi")
class SettingsButtonRowTest {
    @get:Rule val compose = createComposeRule()

    private fun open(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                ClassicAuditTheme(content)
            }
        }
    }

    private fun bounds(label: String) = compose.onNodeWithText(label).getUnclippedBoundsInRoot()

    private fun assertLabelFits(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(label, useUnmergedTree = true)
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val button = bounds(label)
        val text = node.getUnclippedBoundsInRoot()
        val geometry = "$label at $text in $button, line ${layout.getLineLeft(0)}..${layout.getLineRight(0)} " +
            "× ${layout.getLineBottom(0)}, size ${layout.size}"
        assertEquals(1, layout.lineCount, geometry)
        assertFalse(layout.isLineEllipsized(0), geometry)
        assertEquals(label.length, layout.getLineEnd(0, visibleEnd = true), geometry)
        // Centered lines use paragraph coordinates. The text node only spans the label itself.
        val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
        assertTrue(lineWidth <= layout.size.width + 1f, geometry)
        assertTrue(layout.getLineBottom(0) <= layout.size.height + 1f, geometry)
        assertTrue(text.left >= button.left && text.right <= button.right, geometry)
        assertTrue(text.top >= button.top && text.bottom <= button.bottom, geometry)
    }

    @Test
    fun subtitleChoicesAndCommandsFillTheSameWidthWithEqualGaps() {
        open { SubtitleAppearanceDialog(SubtitleAppearance(), onApply = {}, onDismiss = {}) }
        compose.captureDialog("settings-subtitle-choices")
        val left = bounds("Сбросить").left
        val right = bounds("Применить").right
        assertEquals(500.dp - YummySpacing.lg * 2, right - left)
        for (labels in listOf(
            listOf("Белый", "Жёлтый", "Голубой"),
            listOf("Прозрачный", "Полупрозрачный", "Чёрный"),
            listOf("Обводка", "Тень", "Без эффекта"),
            listOf("Сбросить", "Отмена", "Применить"),
        )) {
            val (first, middle, last) = labels.map(::bounds)
            assertEquals(left, first.left)
            assertEquals(right, last.right)
            assertEquals(first.top, middle.top)
            assertEquals(first.top, last.top)
            assertEquals(YummySpacing.sm, middle.left - first.right)
            assertEquals(YummySpacing.sm, last.left - middle.right)
            labels.forEach(::assertLabelFits)
        }
        compose.onNodeWithText("Полупрозрачный").performClick().assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w320dp-h760dp-mdpi")
    fun narrowOrderEditorKeepsCancelAndApplyTogetherBelowFullWidthReset() {
        var closed = false
        val order = SettingsOrder(defaultHomeSections.reversed(), visibility = true) { _, _ ->
            error("Cancelling the draft must not save the order")
        }
        open { order.homeEditor().dialog("Разделы") { closed = true } }
        compose.captureDialog("settings-order-narrow")
        val reset = bounds("Сбросить порядок")
        val cancel = bounds("Отмена")
        val apply = bounds("Применить")
        assertEquals(reset.left, cancel.left)
        assertEquals(reset.right, apply.right)
        assertEquals(YummySpacing.sm, cancel.top - reset.bottom)
        assertEquals(cancel.top, apply.top)
        assertEquals(YummySpacing.sm, apply.left - cancel.right)
        listOf("Сбросить порядок", "Отмена", "Применить").forEach(::assertLabelFits)
        compose.onNodeWithText("Сбросить порядок").performClick().assertIsNotEnabled()
        compose.onNodeWithText("Отмена").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }
}
