package me.yummydroid.app.ui

import android.graphics.Color
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.view.descendants
import androidx.core.view.drawToBitmap
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.LoadState
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SubtitleAppearance
import me.yummydroid.app.data.SubtitleBackground
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackSettingsDialogTest {
    @get:Rule val compose = createComposeRule()

    private fun openSettings(original: AppSettings, changes: MutableList<AppSettings>) {
        val current = mutableStateOf(original)
        compose.setContent {
            val input = LocalInputModeManager.current
            // Enter the page in keyboard mode, just as a remote would.
            val ready = remember(input) { mutableStateOf(false) }
            LaunchedEffect(input) {
                input.requestInputMode(InputMode.Keyboard)
                ready.value = true
            }
            if (!ready.value) return@setContent
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SettingsDialog(
                        settings = current.value,
                        offlineEntries = LoadState.Ready(emptyList()),
                        appContentCacheSizeBytes = 0L,
                        updateState = UpdateCheck.Idle,
                        onSettingsChange = { current.value = it; changes += it },
                        onClearAppContentCache = {},
                        onCheckForUpdates = {},
                        onRegisterModalInputActionHandler = {},
                        onDismiss = { error("The settings page should stay open") },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun selectSection(title: String) {
        val action = hasClickAction() and isEnabled()
        val section = hasText(title) and action
        val picker = hasContentDescription("Sections") and action
        if (compose.onAllNodes(picker).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNode(picker).performClick()
            compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasDialogTitle("Sections")))
                .performScrollToNode(section)
        }
        compose.onNode(section).performScrollTo().assertIsDisplayed().performClick()
    }

    @Test
    fun homeScreenSharingIsOptionalAndOnlyShownOnTelevisions() {
        val original = AppSettings()
        val changes = mutableListOf<AppSettings>()
        openSettings(original, changes)
        selectSection("Viewing statuses")
        compose.onNodeWithText("Mark as watched after final episode").performScrollTo().assertIsDisplayed()
        val label = "Show the last unfinished episode on the TV home screen"
        val option = compose.onNodeWithText(label)
        if (InstrumentationRegistry.getInstrumentation().targetContext.isTelevisionDevice()) {
            option.performScrollTo().assertIsDisplayed().assertIsOff()
            option.performSemanticsAction(SemanticsActions.RequestFocus)
            val focusedBounds = option.assertIsFocused().getUnclippedBoundsInRoot()
            repeat(2) { step ->
                option.performKeyInput {
                    keyDown(Key.DirectionCenter)
                    keyUp(Key.DirectionCenter)
                }
                if (step == 0) option.assertIsOn() else option.assertIsOff()
                assertEquals(focusedBounds, option.assertIsDisplayed().assertIsFocused().getUnclippedBoundsInRoot())
            }
            assertEquals(listOf(original.copy(watchNextEnabled = true), original), changes)
            changes.clear()
            // Change from D-pad to pointer. Releasing keyboard focus must not scroll
            // this switch away between the two clicks.
            val bounds = option.getUnclippedBoundsInRoot()
            option.performClick()
            assertEquals(bounds, option.assertIsOn().getUnclippedBoundsInRoot())
            option.assertIsDisplayed().performClick()
            assertEquals(bounds, option.assertIsOff().getUnclippedBoundsInRoot())
            assertEquals(listOf(original.copy(watchNextEnabled = true), original), changes)
        } else {
            option.assertDoesNotExist()
            assertTrue(changes.isEmpty())
        }
    }

    @Test
    fun remoteEditsUpdateThePreviewAndOnlyApplyChangesSettings() {
        val original = AppSettings(autoplayNextEpisode = false)
        val changes = mutableListOf<AppSettings>()
        openSettings(original, changes)
        selectSection("Player")
        openEditor()
        val initialPixels = previewPixels(original.subtitleAppearance)
        val size = compose.onNode(SemanticsMatcher("subtitle size slider") {
            it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.range == 50f..200f
        })
        size.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        // A system immersive-mode prompt can intercept device-wide input on a fresh tablet.
        // Deliver D-pad events through the dialog's own focused Compose root.
        for (percent in 105..120 step 5) {
            size.assertIsFocused().performKeyInput {
                keyDown(Key.DirectionRight)
                keyUp(Key.DirectionRight)
            }
            compose.onNodeWithText("$percent%").assertExists()
        }
        val larger = original.subtitleAppearance.copy(sizePercent = 120)
        val largerPixels = previewPixels(larger)
        assertTrue("The sample text should grow", largerPixels > initialPixels)

        val black = compose.onNodeWithText("Black")
        black.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        black.assertIsFocused().performKeyInput {
            keyDown(Key.DirectionCenter)
            keyUp(Key.DirectionCenter)
        }
        black.assertIsSelected()
        val styled = larger.copy(background = SubtitleBackground.Black)
        assertTrue("The sample should gain a solid background", previewPixels(styled) > largerPixels)
        compose.runOnIdle { assertTrue(changes.isEmpty()) }

        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Text size").assertDoesNotExist()
        val expected = listOf(original.copy(subtitleAppearance = styled))
        compose.runOnIdle { assertEquals(expected, changes) }

        openEditor()
        previewPixels(styled)
        compose.onNodeWithText("Reset").performClick()
        previewPixels(original.subtitleAppearance)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Text size").assertDoesNotExist()
        compose.runOnIdle { assertEquals(expected, changes) }
        openEditor()
        previewPixels(styled)
    }

    private fun openEditor() {
        compose.onNodeWithText("Subtitle appearance").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Text size").assertExists()
    }

    // Draw only the native subtitle layer so the decorative Compose backdrop cannot affect the count.
    private fun previewPixels(expected: SubtitleAppearance): Int {
        val root = compose.onNodeWithText("Text size").fetchSemanticsNode().root as ViewRootForTest
        return compose.runOnIdle {
            val preview = (root.view.rootView as ViewGroup).descendants.filterIsInstance<SubtitleView>().single()
            assertEquals(expected, preview.getTag(R.id.yummy_subtitle_appearance))
            val bitmap = preview.drawToBitmap()
            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                pixels.count { Color.alpha(it) > 0 }.also { assertTrue("The sample cue should render", it > 0) }
            } finally {
                bitmap.recycle()
            }
        }
    }
}
