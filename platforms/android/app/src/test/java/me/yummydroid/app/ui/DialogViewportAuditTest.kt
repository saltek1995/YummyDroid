package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h260dp-land-television-mdpi")
class DialogViewportAuditTest {
    @get:Rule val compose = createComposeRule()

    @Test @Config(fontScale = 1.6f)
    fun remoteReadsConfirmationAndReturnsToCancel() = readConfirmation(1.6f)

    @Test @Config(fontScale = 2f)
    fun remoteReadsConfirmationAtDoubleFontSize() = readConfirmation(2f)

    @Test
    fun aShortMessageAddsNoFocusStopAndBackCancels() {
        openConfirmation("Remove the saved copy?")
        press(Key.DirectionUp)
        compose.onNodeWithText("Cancel").assertIsFocused()
        press(Key.DirectionRight)
        compose.onNodeWithText("Delete").assertIsFocused()
        press(Key.Back)
        assertClosed()
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun shortEnglishCommandsFitOneRow() = checkCommands(
        ContentLanguage.English, listOf("Reset", "Cancel", "Apply"), wrap = false,
    )

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.2f)
    fun longerRussianCommandsWrapAndRemainReachable() = checkCommands(
        ContentLanguage.Russian, listOf("Сбросить", "Отмена", "Применить"), wrap = true,
    )

    private var dismissals = 0
    private val open = mutableStateOf(false)

    private fun show(language: ContentLanguage, content: @Composable () -> Unit) {
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides language,
            ) {
                ClassicAuditTheme {
                    DialogActionButton("Open", { open.value = true })
                    if (open.value) content()
                }
            }
        }
        compose.onNodeWithText("Open").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle {
            val decor = checkNotNull(frontDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    private fun dismiss() {
        dismissals++
        open.value = false
    }

    private fun assertClosed() {
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Open").assertIsFocused()
        assertEquals(1, dismissals)
    }

    private fun press(key: Key) {
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(key) }
        compose.mainClock.advanceTimeBy(250)
    }

    private fun openConfirmation(message: String) {
        show(ContentLanguage.English) {
            ConfirmActionDialog("Saved episodes", message, "Delete", ::dismiss) { error("Unexpected deletion") }
        }
        compose.onNodeWithText("Cancel").assertIsDisplayed().assertIsFocused()
    }

    private fun readConfirmation(scale: Float) {
        val message = "Delete all saved episodes of The Lighthouse at the End of the World from this device? " +
            "You can keep watching online. To watch offline again, open the title and download the episodes " +
            "in your preferred language and quality. Your watch history will be kept."
        openConfirmation(message)
        assertEquals(scale, layout(message).layoutInput.density.fontScale, .01f)
        val viewport = scrollContaining(message)
        val range = viewport.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        fun offset() = compose.runOnIdle { range.value() }
        val end = compose.runOnIdle { range.maxValue() }
        assertTrue(end > 0f)
        assertEquals(0f, offset())
        compose.captureDialog("dialog-audit-reading-$scale-start") {
            it.assertClassicSecondaryButton(compose.onNodeWithText("Delete"))
        }
        press(Key.DirectionUp)
        compose.onNodeWithText("Cancel").assertIsNotFocused()
        press(Key.DirectionDown)
        val firstStep = offset()
        assertTrue(firstStep > 0f && firstStep < end)
        press(Key.DirectionUp)
        assertEquals(0f, offset())
        while (offset() < end) {
            val before = offset()
            press(Key.DirectionDown)
            assertTrue(offset() > before, "Down must advance the message at $before of $end")
        }
        val text = compose.onNodeWithText(message).getUnclippedBoundsInRoot()
        assertTrue(text.bottom <= viewport.getUnclippedBoundsInRoot().bottom + 1.dp)
        compose.captureDialog("dialog-audit-reading-$scale-end") {
            it.assertClassicSecondaryButton(compose.onNodeWithText("Delete"))
        }
        press(Key.DirectionDown)
        compose.onNodeWithText("Cancel").assertIsDisplayed().assertIsFocused()
        press(Key.Enter)
        assertClosed()
    }

    private fun checkCommands(language: ContentLanguage, labels: List<String>, wrap: Boolean) {
        show(language) {
            PlaybackTimingDialog(AppSettings(), onApply = { error("Unexpected apply") }, onDismiss = ::dismiss)
        }
        val buttons = labels.map { compose.onNodeWithText(it).assertIsDisplayed().assertHasClickAction()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp) }
        val row = scrollContaining(labels.first()).getUnclippedBoundsInRoot()
        assertEquals(268.dp, row.right - row.left)
        val (reset, cancel, apply) = buttons.map { it.getUnclippedBoundsInRoot() }
        val lastSwitch = if (language == ContentLanguage.Russian) "Показывать вступления и титры на шкале времени"
            else "Show intros and credits on the timeline"
        val markers = compose.onNodeWithText(lastSwitch).assertIsDisplayed().getUnclippedBoundsInRoot()
        val viewport = scrollContaining(lastSwitch).getUnclippedBoundsInRoot()
        assertTrue(markers.bottom <= viewport.bottom && markers.bottom < reset.top)
        compose.captureDialog("dialog-audit-commands-$language") {
            it.assertClassicSecondaryButton(buttons[0])
            it.assertClassicSecondaryButton(buttons[1])
        }
        assertEquals(reset.top, cancel.top)
        assertTrue(reset.right < cancel.left)
        assertEquals(row.left, reset.left)
        assertEquals(row.right, apply.right)
        if (wrap) {
            assertTrue(cancel.bottom < apply.top)
            assertEquals(row.right, cancel.right)
            assertEquals(row.left, apply.left)
        }
        else {
            assertEquals(cancel.top, apply.top)
            assertTrue(cancel.right < apply.left)
        }
        labels.forEachIndexed { index, label ->
            val bounds = buttons[index].getUnclippedBoundsInRoot()
            val layout = layout(label)
            val text = compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= row.left && bounds.right <= row.right)
            assertTrue(bounds.top >= row.top && bounds.bottom <= row.bottom)
            assertEquals(1, layout.lineCount)
            assertTrue(!layout.isLineEllipsized(0))
            val left = text.left - bounds.left
            val right = bounds.right - text.right
            assertTrue(left >= 12.dp && right >= 12.dp, "$label lost padding")
            assertTrue(left - right in (-1).dp..1.dp, "$label should be centred")
            assertTrue(text.top >= bounds.top && text.bottom <= bounds.bottom, "$label at $text in $bounds")
        }
        buttons[0].performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        press(Key.DirectionRight)
        buttons[1].assertIsFocused()
        press(if (wrap) Key.DirectionDown else Key.DirectionRight)
        buttons[2].assertIsFocused()
        press(if (wrap) Key.DirectionUp else Key.DirectionLeft)
        buttons[1].assertIsFocused()
        press(Key.Enter)
        assertClosed()
    }

    private fun scrollContaining(label: String) = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasText(label)),
        useUnmergedTree = true,
    )

    private fun layout(label: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }
}
