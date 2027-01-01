package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.view.drawToBitmap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.BuildConfig
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PosterCardSize
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h760dp-mdpi")
class SettingsNavigationUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var handler: ((InputAction) -> Boolean)? = null
    private val current = mutableStateOf(AppSettings())
    private val pageWidth = mutableStateOf(Dp.Unspecified)
    private val pageHeight = mutableStateOf(Dp.Unspecified)
    private lateinit var pageView: View

    private var checks = 0
    private var closedChecks = 0
    private val update = mutableStateOf<UpdateCheck>(UpdateCheck.Idle)

    private fun openSettings(
        mode: InterfaceMode = InterfaceMode.Automatic,
        online: Boolean = true,
        onDismiss: () -> Unit = { error("Settings should stay open") },
    ) {
        current.value = AppSettings(interfaceMode = mode)
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ClassicAuditTheme {
                    pageView = LocalView.current
                    Box(Modifier.widthIn(max = pageWidth.value).heightIn(max = pageHeight.value)) {
                        SettingsDialog(
                            settings = current.value,
                            offlineEntries = LoadState.Ready(emptyList()),
                            appContentCacheSizeBytes = 0,
                            updateState = update.value,
                            onSettingsChange = { current.value = it },
                            onClearAppContentCache = {},
                            onCheckForUpdates = if (!online) null else ({
                                checks++
                                update.value = UpdateCheck.Failure.Offline
                            }),
                            onCloseUpdateCheck = { closedChecks++ },
                            onRegisterModalInputActionHandler = { handler = it },
                            onDismiss = onDismiss,
                        )
                    }
                }
            }
        }
    }

    private fun choose(section: String) {
        compose.onNodeWithContentDescription("Sections").performClick()
        val option = isSelectable() and hasText(section)
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(isSelectable())).performScrollToNode(option)
        compose.onNode(option).performScrollTo().assertIsDisplayed().performClick()
    }

    private fun openAboutAndReturn() {
        val version = compose.onNodeWithText(BuildConfig.VERSION_NAME, substring = true)
        version.performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        version.assertIsDisplayed()
    }

    @Test
    fun backClosesThePickerBeforeLeavingTheSettingsPage() {
        var exits = 0
        openSettings(online = false) { exits++ }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithText("App language").performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("App language").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, exits)
            assertNull(handler)
        }
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun resizingThePagePreservesTheOpenPickerAndSelectedSection() {
        pageWidth.value = 360.dp
        openSettings(online = false)
        choose("Player")
        val speed = compose.onNodeWithText("Playback speed")
        speed.performScrollTo().performClick()
        compose.runOnIdle { pageWidth.value = 960.dp }
        compose.onNode(isSelectable() and hasText("1×")).assertIsSelected()
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNode(isSelectable() and hasText("Player")).assertIsSelected()
        speed.assertIsDisplayed()
        compose.runOnIdle { pageWidth.value = 360.dp }
        compose.onNodeWithContentDescription("Sections").assertIsDisplayed()
        compose.onNodeWithText("Default quality").assertIsDisplayed()
    }

    @Test
    fun updateControlsLiveInAboutAndRetryReturnsThere() {
        if (BuildConfig.UI_PREVIEW) return
        openSettings()
        choose("Network and app")
        val manual = compose.onNodeWithText("Check for updates")
        val startup = compose.onNodeWithText("Check updates on startup")
        val prefetch = compose.onNodeWithText("Download updates in advance")
        manual.assertDoesNotExist()
        startup.assertDoesNotExist()
        prefetch.assertDoesNotExist()
        val version = compose.onNodeWithText(BuildConfig.VERSION_NAME, substring = true)
        version.performScrollTo().performClick()
        compose.onNodeWithText("beta", substring = true, ignoreCase = true).assertDoesNotExist()
        prefetch.performScrollTo().assertIsDisplayed()
        startup.performScrollTo().performClick()
        compose.runOnIdle { assertFalse(current.value.autoCheckUpdates) }
        manual.performScrollTo().performClick()
        compose.onNodeWithText("Go online to check for updates").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle {
            assertEquals(2, checks)
            assertEquals(0, closedChecks)
            assertTrue(requireNotNull(handler)(InputAction.Back))
        }
        manual.assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, closedChecks) }
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        version.assertIsDisplayed()
        manual.assertDoesNotExist()
    }

    @Test
    fun offlineAboutKeepsThePreferencesAndExplainsWhyCheckingIsDisabled() {
        if (BuildConfig.UI_PREVIEW) return
        openSettings(online = false)
        choose("Network and app")
        compose.onNodeWithText(BuildConfig.VERSION_NAME, substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Go online to check for updates", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Check updates on startup").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun narrowPhoneCanJumpToEveryGroupAndReturnToTheFirstOne() {
        openSettings(online = false)
        compose.onNodeWithText("Sections").assertIsDisplayed()
        compose.onNodeWithContentDescription("Sections").assertIsDisplayed()
        // The narrow layout remains browsable without opening the shortcut.
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Default quality"))
        compose.onNodeWithText("Default quality").performScrollTo().assertIsDisplayed()
        list.performScrollToNode(hasText("App language"))
        compose.onNodeWithText("App language").performScrollTo().assertIsDisplayed()
        val separator = Regex("[^a-z0-9]+")
        for ((section, control) in listOf(
            "Network and app" to "Site domains",
            "Saved discussions" to "Save discussions I open",
            "Episode completion" to "Count episodes as watched by time remaining",
            "Notifications" to "App notifications",
            "Downloads and storage" to "Simultaneous downloads",
            "Viewing statuses" to "Mark as watching on playback",
            "Player" to "Default quality",
            "Interface and catalog" to "App language",
        )) {
            choose(section)
            compose.onNodeWithText(control).assertIsDisplayed()
            compose.captureCatalogPage("android-settings-phone-${section.lowercase().replace(separator, "-").trim('-')}")
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun sliderShowsItsOutlineForArrowKeysAndHidesItForMouseAndTouch() {
        val value = mutableStateOf(50)
        var primary = 0
        lateinit var view: View
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ClassicAuditTheme {
                    view = LocalView.current
                    primary = MaterialTheme.colorScheme.primary.toArgb()
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).observeNavigationInput()) {
                        SettingsGroup {
                            SettingsSliderRow("Speed limit", value.value, 0..100, valueStep = 5) { value.value = it }
                        }
                    }
                }
            }
        }
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        val slider = compose.onNodeWithContentDescription("Speed limit")
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        fun hasOutline(): Boolean {
            compose.mainClock.advanceTimeBy(150)
            assertEquals(bounds, slider.fetchSemanticsNode().boundsInRoot)
            return compose.runOnIdle {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(bitmap))
                    // A horizontal stroke above the track cannot be mistaken for the thumb or value.
                    val middle = (bounds.center.x - 30).toInt()..(bounds.center.x + 30).toInt()
                    (bounds.top.toInt() until bounds.top.toInt() + 4).any { y ->
                        middle.all { x -> bitmap.getPixel(x, y) == primary }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        slider.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        slider.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(55, value.value) }
        compose.captureCatalogPage("android-settings-slider-focused")
        slider.assertHeightIsAtLeast(48.dp)
        assertTrue(hasOutline())
        slider.performMouseInput {
            moveTo(centerLeft)
            moveTo(center)
        }
        assertFalse(hasOutline())
        slider.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertEquals(50, value.value) }
        assertTrue(hasOutline())
        slider.performTouchInput { click() }
        assertFalse(hasOutline())
    }

    @Test
    fun lightSettingsFocusKeepsTheSubtitleReadable() {
        val subtitle = "Разделы и продолжение просмотра"
        var clicks = 0
        var outline = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                AppAppearanceTheme(AppAppearance.Light) {
                    outline = MaterialTheme.colorScheme.primary.toArgb()
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).observeNavigationInput()) {
                        SettingsGroup {
                            SettingsActionRow("Главный экран", subtitle, { clicks++ })
                        }
                    }
                }
            }
        }
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        val row = compose.onNodeWithText(subtitle)
        row.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        row.performKeyInput { pressKey(Key.DirectionRight) }
        compose.mainClock.advanceTimeBy(300)
        val bounds = row.assertIsFocused().fetchSemanticsNode().boundsInWindow
        compose.captureCatalogPage("phone-light-settings-focused")
        val label = compose.onNodeWithText(subtitle, useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        val image = compose.runOnIdle { compose.activity.window.decorView.drawToBitmap() }
        try {
            val top = bounds.top.toInt()
            assertTrue((top..top + 3).any { image.getPixel(bounds.center.x.toInt(), it) == outline })
            val background = image.getPixel(label.right.toInt() - 1, label.center.y.toInt())
            assertTrue(ColorUtils.calculateLuminance(background) > 0.5)
            val readable = (label.top.toInt() until label.bottom.toInt()).sumOf { y ->
                (label.left.toInt() until label.right.toInt()).count { x ->
                    ColorUtils.calculateContrast(image.getPixel(x, y), background) >= 4.5
                }
            }
            assertTrue(readable >= subtitle.length * 2, "Only $readable high-contrast subtitle pixels under focus")
        } finally {
            image.recycle()
        }
        row.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun offlineSpeedPickerUsesTheSharedPlayerPreferenceAndReturnsToTheSameRow() {
        openSettings(online = false)
        val initial = current.value
        choose("Player")
        val speed = compose.onNodeWithText("Playback speed")
        speed.performScrollTo().performClick()
        compose.onNode(isSelectable() and hasText("1×")).assertIsSelected()
        compose.onNode(isSelectable() and hasText("1.25×")).performScrollTo().performClick()
        compose.onNode(hasText("Playback speed") and hasText("1.25×")).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(initial.copy(playerSpeed = PlayerSpeed.X125), current.value)
            assertNull(handler)
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h640dp-mdpi")
    fun wrappedDescriptionsStayUnderTheirLabelWhileShortValuesStayInline() {
        val width = mutableStateOf(320.dp)
        val longValue = "An initial line\nAnother line of text\nFinal line"
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ClassicAuditTheme {
                    Column(Modifier.width(width.value)) {
                        SettingsActionRow("Details", longValue, {})
                        SettingsActionRow("Picker", "Short", {}, isPicker = true)
                    }
                }
            }
        }
        for (size in listOf(320.dp, 660.dp)) {
            compose.runOnIdle { width.value = size }
            val long = compose.onNodeWithText(longValue, useUnmergedTree = true)
            val short = compose.onNodeWithText("Short", useUnmergedTree = true)
            val details = compose.onNodeWithText("Details", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val picker = compose.onNodeWithText("Picker", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val description = long.getUnclippedBoundsInRoot()
            val value = short.getUnclippedBoundsInRoot()
            assertEquals(details.left, description.left)
            assertTrue(details.bottom <= description.top)
            assertTrue(value.left > picker.right && value.top < picker.bottom && value.bottom > picker.top)
            val layouts = mutableListOf<TextLayoutResult>()
            long.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(3, layout.lineCount)
            // Text layout uses fractional pixels, while the measured node has integer bounds.
            val last = layout.lineCount - 1
            val bounds = "width=$size, text=${layout.size}, lastBottom=${layout.getLineBottom(last)}"
            assertEquals(longValue.length, layout.getLineEnd(last), bounds)
            assertTrue(layout.getLineBottom(last) <= layout.size.height + 1f, bounds)
            for (line in 0..last) {
                val geometry = "$bounds, line=$line, left=${layout.getLineLeft(line)}, right=${layout.getLineRight(line)}"
                assertFalse(layout.isLineEllipsized(line), geometry)
                assertEquals(0f, layout.getLineLeft(line), 1f, geometry)
                assertTrue(layout.getLineRight(line) <= layout.size.width + 1f, geometry)
            }
            assertFalse(layout.hasVisualOverflow, bounds)
        }
    }

    @Test
    fun offlinePosterSizePickerUpdatesTheRowAndBackKeepsTheSelection() {
        openSettings(online = false)
        val initial = current.value
        val row = compose.onNodeWithText("Card size")
        row.performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(isSelectable() and hasText("Standard")).assertIsSelected()
        val large = compose.onNode(isSelectable() and hasText("Large"))
        large.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(initial.copy(posterCardSize = PosterCardSize.Large), current.value)
            assertNull(handler)
        }
        row.assertIsDisplayed().performClick()
        large.assertIsSelected()
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        compose.onNode(hasText("Card size") and hasText("Large")).assertIsDisplayed()
        compose.runOnIdle { assertEquals(PosterCardSize.Large, current.value.posterCardSize) }
    }

    @Test
    fun clampedLastSectionPinsTheFirstVisibleGroupAndKeepsTheExplicitChoice() {
        openSettings(online = false)
        choose("Network and app")
        compose.onNodeWithText("About the app").assertIsDisplayed()
        compose.onNodeWithText("Downloads and storage").assertIsNotDisplayed()
        val sections = compose.onNodeWithContentDescription("Sections")
        val header = sections.fetchSemanticsNode().boundsInRoot
        val pinned = compose.onNodeWithText("Saved discussions").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(pinned.top >= header.top && pinned.bottom <= header.bottom)
        sections.performClick()
        compose.onNode(isSelectable() and hasText("Network and app")).assertIsSelected()
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        choose("Interface and catalog")
        compose.onNodeWithText("App language").assertIsDisplayed()
        val first = compose.onNodeWithText("Interface and catalog").fetchSemanticsNode().boundsInRoot
        assertEquals(pinned.top, first.top)
    }

    @Test
    fun aShortGroupNearTheEndStaysSelectedAndBackDismissesOnlyThePicker() {
        openSettings(online = false)
        choose("Notifications")
        val before = current.value
        compose.onNodeWithText("App notifications").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Sections").performClick()
        compose.onNode(isSelectable() and hasText("Notifications")).assertIsSelected()
        compose.captureDialog("android-settings-phone-sections-picker-notifications")
        compose.runOnIdle {
            assertEquals(before.copy(notificationsEnabled = !before.notificationsEnabled), current.value)
            val close = requireNotNull(handler)
            assertFalse(close(InputAction.Confirm))
            assertTrue(close(InputAction.Back))
        }
        compose.onNodeWithText("App notifications").assertIsDisplayed()
        compose.runOnIdle { assertNull(handler) }
    }

    @Test
    @Config(qualifiers = "w560dp-h280dp-land-mdpi")
    fun shortLandscapeCanReachBothEndsOfThePickerAndReturnFromAChild() {
        openSettings(online = false)
        compose.onNodeWithContentDescription("Sections").performClick()
        compose.captureDialog("android-settings-wide-sections-picker")
        val network = isSelectable() and hasText("Network and app")
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(isSelectable())).performScrollToNode(network)
        compose.onNode(network).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Site domains").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(requireNotNull(handler)(InputAction.Back)) }
        compose.onNodeWithText("Site domains").assertIsDisplayed()
        openAboutAndReturn()
        choose("Interface and catalog")
        compose.onNodeWithText("App language").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h740dp-land-television-mdpi")
    fun sectionIndicatorFollowsRemoteFocusAndReleasesSpaceWhenEverythingFits() {
        pageHeight.value = 300.dp
        openSettings(InterfaceMode.Television, online = false)
        val sidebar = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(isSelectable()))
        val first = compose.onNode(isSelectable() and hasText("Interface and catalog"))
        val fullRight = sidebar.fetchSemanticsNode().boundsInRoot.right + 12f
        fun indicatorBrightness(): Pair<Double, Double> {
            val bounds = sidebar.fetchSemanticsNode().boundsInRoot
            return compose.runOnIdle {
                val bitmap = pageView.drawToBitmap()
                try {
                    val x = bounds.right.toInt() + 10
                    fun brightness(y: Int) = ColorUtils.calculateLuminance(bitmap.getPixel(x, y))
                    brightness(bounds.top.toInt() + 6) to brightness(bounds.bottom.toInt() - 6)
                } finally {
                    bitmap.recycle()
                }
            }
        }
        val start = indicatorBrightness()
        assertTrue(start.first > start.second, "Expected the thumb at the top, got $start")
        compose.captureCatalogPage("android-settings-sections-top")
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        first.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        repeat(7) {
            sidebar.performKeyInput { pressKey(Key.DirectionDown) }
            compose.waitForIdle()
        }
        compose.onNode(isSelectable() and hasText("Network and app")).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("App language").assertIsDisplayed()
        val end = indicatorBrightness()
        assertTrue(end.first < end.second, "Expected the thumb at the bottom, got $end")
        compose.captureCatalogPage("android-settings-sections-bottom")
        compose.runOnIdle { pageHeight.value = 700.dp }
        first.assertIsDisplayed().assertIsSelected()
        assertEquals(fullRight, sidebar.fetchSemanticsNode().boundsInRoot.right)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun televisionSidebarOpensJustTheChosenSectionWithTheRemote() {
        openSettings(InterfaceMode.Television, online = false)
        compose.onNodeWithContentDescription("Sections").assertDoesNotExist()
        compose.onAllNodes(isSelectable()).assertCountEquals(8)
        val network = compose.onNode(isSelectable() and hasText("Network and app")).assertIsDisplayed()
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        network.performSemanticsAction(SemanticsActions.RequestFocus)
        network.assertIsFocused()
        compose.captureCatalogPage("android-settings-tv-sidebar-focused-network")
        network.performClick()
        network.assertIsSelected()
        compose.onNodeWithText("App language").assertDoesNotExist()
        compose.onNodeWithText("Site domains").assertIsDisplayed()
        openAboutAndReturn()
    }

    @Test
    fun removingAManualDomainNamesTheTargetAndStillRequiresConfirmation() {
        val first = "archive-for-friends.example.invalid"
        val second = "https://second.example.invalid/"
        val original = AppSettings(siteDomains = listOf("https://$first/", second))
        current.value = original
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ClassicAuditTheme {
                    SettingsDomainsDialog(current.value, onSettingsChange = { current.value = it }, onDismiss = {})
                }
            }
        }
        val remove = compose.onNodeWithContentDescription("Remove domain $first")
        remove.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(original, current.value) }
        remove.performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertEquals(listOf(second), current.value.siteDomains) }
        remove.assertDoesNotExist()
    }
}
