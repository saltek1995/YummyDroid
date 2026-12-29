package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.view.drawToBitmap
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h640dp-mdpi")
class ReviewScorePickerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val score = mutableStateOf<Int?>(null)
    private val enabled = mutableStateOf(true)

    @Test
    fun narrowEditorKeepsLargeTargetsAndDistinguishesZeroFromAnUnsetScore() {
        showPicker()
        compose.onNodeWithText("—/10").assertIsDisplayed()
        val rows = (0..10).groupBy { value ->
            option(value).assertIsDisplayed().assertIsNotSelected().assertHasClickAction()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot().top
        }
        assertEquals(listOf(4, 4, 3), rows.values.map { it.size })
        option(0).performClick().assertIsSelected()
        compose.onNodeWithText("0/10").assertIsDisplayed()
        option(10).performClick().assertIsSelected()
        option(0).assertIsNotSelected()
        compose.onNodeWithText("10/10").assertIsDisplayed()
        compose.runOnIdle { enabled.value = false }
        option(10).assertIsSelected().assertIsNotEnabled().assertHasNoClickAction()
        option(0).assertIsNotEnabled().assertHasNoClickAction()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun savingKeepsDraftTextReadableUntilEditingResumes() {
        val saving = mutableStateOf(true)
        val draft = mutableStateOf(TextFieldValue("Свет над морем"))
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                AppAppearanceTheme(AppAppearance.Light) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                        ReadingTextField(draft.value, { draft.value = it }, "Рецензия", saving.value, isError = false, review = true)
                    }
                }
            }
        }
        val field = compose.onNodeWithText(draft.value.text)
        val bounds = field.assertIsDisplayed().assertIsNotEnabled().fetchSemanticsNode().boundsInWindow
        compose.captureCatalogPage("phone-light-review-draft")
        val image = compose.runOnIdle { compose.activity.window.decorView.drawToBitmap() }
        try {
            // Exclude the outline and floating label, so they cannot mask a faint draft.
            val background = image.getPixel(bounds.center.x.toInt(), bounds.bottom.toInt() - 10)
            assertTrue(ColorUtils.calculateLuminance(background) > 0.5)
            val readable = (bounds.top.toInt() + 20 until bounds.bottom.toInt() - 10).sumOf { y ->
                (bounds.left.toInt() + 10 until bounds.right.toInt() - 10).count { x ->
                    ColorUtils.calculateContrast(image.getPixel(x, y), background) >= 4.5
                }
            }
            assertTrue(readable >= draft.value.text.length * 2, "Only $readable high-contrast draft pixels")
        } finally {
            image.recycle()
        }
        compose.runOnIdle { saving.value = false }
        field.assertIsEnabled().performTextReplacement("Новый текст")
        compose.runOnIdle { assertEquals("Новый текст", draft.value.text) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun savingInLightModeKeepsTheRatingVisibleAndLocksTheScale() {
        score.value = 6
        enabled.value = false
        showPicker(appearance = AppAppearance.Light)
        compose.onNodeWithText("6/10").assertIsDisplayed()
        option(6).assertIsSelected()
        for (value in 0..10) option(value).assertIsDisplayed().assertIsNotEnabled().assertHasNoClickAction()
        compose.captureCatalogPage("phone-light-review-saving")
        compose.runOnIdle { enabled.value = true }
        option(6).assertIsSelected().assertHasClickAction()
        option(8).performClick().assertIsSelected()
        compose.onNodeWithText("8/10").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun remoteCanTraverseTheWholeScaleWithoutChangingTheScoreUntilEnter() {
        score.value = 0
        showPicker(remote = true)
        option(0).performSemanticsAction(SemanticsActions.RequestFocus)
        for (value in 0..9) {
            option(value).assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        }
        option(0).assertIsSelected()
        option(10).assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        option(10).assertIsSelected()
        option(0).assertIsNotSelected()
    }

    private fun option(value: Int) = compose.onNodeWithText(value.toString())

    private fun showPicker(remote: Boolean = false, appearance: AppAppearance = AppAppearance.Classic) {
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { if (remote) mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.4f),
            ) {
                AppAppearanceTheme(appearance) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                        .padding(24.dp).navigationFocusBoundary()) {
                        ReviewScorePicker("Your rating from 0 to 10", score.value, enabled.value) { score.value = it }
                    }
                }
            }
        }
    }
}
