package me.yummydroid.app.ui

import android.view.KeyEvent
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.FullscreenBackHandler
import me.yummydroid.app.MainActivityInputRouter
import me.yummydroid.app.MainActivityWindowController
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.usesPhoneGestureBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class FullscreenWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun phoneBackRestoresFullscreenWithoutChangingWindowOrRoute() {
        assumeFalse(compose.activity.isTelevisionDevice())
        val window = compose.activity.window
        var backCount = 0
        val input = MainActivityInputRouter().apply { setHandler { backCount++; true } }
        compose.runOnIdle { MainActivityWindowController(compose.activity).applyCurrentMode(false, false) }
        compose.setContent {
            FullscreenBackHandler(window, onBack = input::handleBackPressed)
            Box(Modifier.fillMaxSize())
        }
        repeat(2) { index ->
            showStatusBar(window)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            awaitAppBars(window, player = false)
            compose.runOnIdle { assertEquals(index + 1, backCount) }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 30)
    @OptIn(ExperimentalLayoutApi::class)
    fun imeDismissalRestoresFullscreenWithoutNavigatingBack() {
        assumeFalse(compose.activity.isTelevisionDevice())
        val window = compose.activity.window
        lateinit var editor: EditText
        var composeImeVisible = false
        var backs = 0
        compose.runOnIdle { MainActivityWindowController(compose.activity).applyCurrentMode(false, false) }
        compose.setContent {
            FullscreenBackHandler(window) { backs++ }
            val visible = WindowInsets.isImeVisible
            SideEffect { composeImeVisible = visible }
            AndroidView(factory = { context ->
                EditText(context).apply {
                    editor = this
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                }
            })
        }
        val ime = WindowInsetsCompat.Type.ime()
        fun awaitKeyboard(visible: Boolean) {
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.runOnUiThread {
                    composeImeVisible == visible && ViewCompat.getRootWindowInsets(editor)?.isVisible(ime) == visible
                }
            }
        }
        awaitStatusBar(window, visible = false)
        compose.runOnIdle {
            editor.requestFocus()
            WindowCompat.getInsetsController(window, editor).show(ime)
        }
        awaitKeyboard(visible = true)
        compose.runOnIdle {
            WindowCompat.getInsetsController(window, editor).show(WindowInsetsCompat.Type.statusBars())
        }
        awaitStatusBar(window, visible = true)
        awaitKeyboard(visible = true)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitKeyboard(visible = false)
        awaitStatusBar(window, visible = false)
        compose.runOnIdle { assertEquals(0, backs) }
    }

    @Test
    @SdkSuppress(minSdkVersion = 30)
    fun singlePosterUsesTheWholeViewportAndBackOnlyClosesTheViewer() {
        val activity = compose.activity
        val poster = "android.resource://${activity.packageName}/${R.drawable.app_logo_foreground}"
        val open = mutableStateOf(true)
        var dismissals = 0
        var pageNumber = ""
        compose.runOnIdle { MainActivityWindowController(activity).applyCurrentMode(false, false) }
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    pageNumber = uiText(R.string.gallery_position, 1, 1)
                    if (open.value) ScreenshotViewerDialog(
                        screenshots = listOf(poster),
                        initialIndex = 0,
                        onDismiss = { dismissals++; open.value = false },
                        onRegisterInputActionHandler = {},
                        description = "Poster",
                    )
                }
            }
        }
        compose.waitForIdle()
        val image = compose.onNodeWithContentDescription("Poster").fetchSemanticsNode().boundsInWindow
        val viewport = compose.runOnIdle { activity.windowManager.currentWindowMetrics.bounds }
        assertEquals(viewport.width(), image.width.toInt())
        assertEquals(viewport.height(), image.height.toInt())
        compose.onNodeWithText(pageNumber).assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.runOnIdle { assertEquals(1, dismissals) }
        compose.onNodeWithContentDescription("Poster").assertDoesNotExist()
    }

    @Test
    fun backFromShelfDialogReturnsToTheSamePhoneBarModeOnce() {
        assumeFalse(compose.activity.isTelevisionDevice())
        val window = compose.activity.window
        val open = mutableStateOf(true)
        var dialogBacks = 0
        var activityBacks = 0
        compose.runOnIdle { MainActivityWindowController(compose.activity).applyCurrentMode(false, false) }
        compose.setContent {
            FullscreenBackHandler(window) { activityBacks++ }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                if (open.value) ShelfDialog("Dialog", { dialogBacks++; open.value = false }) {
                    Box(Modifier.size(80.dp))
                }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnUiThread { !window.decorView.hasWindowFocus() }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitAppBars(window, player = false)
        compose.runOnIdle {
            assertEquals(1, dialogBacks)
            assertEquals(0, activityBacks)
        }
    }

    @Test
    fun phoneBackRestoresTheDialogThatRemainsOpenWithoutAlsoPoppingTheActivity() {
        assumeFalse(compose.activity.isTelevisionDevice())
        var activityBacks = 0
        var dialogBacks = 0
        lateinit var dialog: ComponentDialog
        val activityWindow = compose.activity.window
        val back = { dialogBacks++; Unit }
        compose.setContent {
            FullscreenBackHandler(activityWindow) { activityBacks++ }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                Dialog(
                    onDismissRequest = back,
                    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
                ) {
                    val view = LocalView.current
                    SideEffect { dialog = view.findViewTreeOnBackPressedDispatcherOwner() as ComponentDialog }
                    Box(Modifier.fillMaxSize().dialogNavigation(back))
                }
            }
        }
        val window = compose.runOnIdle { checkNotNull(dialog.window) }
        showStatusBar(window)
        compose.runOnIdle { dialog.onBackPressedDispatcher.onBackPressed() }
        awaitStatusBar(window, visible = false)
        compose.runOnIdle {
            assertEquals(1, dialogBacks)
            assertEquals(0, activityBacks)
        }
    }

    private fun showStatusBar(window: Window) {
        awaitStatusBar(window, visible = false)
        compose.runOnIdle {
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.statusBars())
        }
        awaitStatusBar(window, visible = true)
    }

    private fun awaitStatusBar(window: Window, visible: Boolean) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnUiThread {
                val root = window.decorView
                root.hasWindowFocus() &&
                    ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.statusBars()) == visible
            }
        }
    }

    @Test
    fun sectionToolbarUsesSpaceBesideDisplayCutout() {
        compose.runOnIdle { MainActivityWindowController(compose.activity).applyCurrentMode(false, false) }
        val state = YummyDroidUiState()
        val actions = mutableListOf<String>()
        lateinit var labels: List<String>
        lateinit var backLabel: String
        var camera: TopCutout? = null
        var width = 0.dp
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    backLabel = uiText(R.string.ui_back)
                    labels = listOf(
                        uiText(R.string.ui_refresh), uiText(R.string.home_shortcuts),
                        uiText(R.string.ui_settings), uiText(R.string.ui_account),
                    )
                    camera = currentTopCutout()
                    CatalogPageChrome(
                        "Upcoming", AppScreenKey.Home, 0L, state, { actions += it.name },
                        { actions += "menu" }, { actions += "settings" }, { actions += "account" },
                        ShelfPageTools(ShelfPageAction({ actions += "refresh" })),
                    ) { available -> SideEffect { width = available } }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(backLabel).assertDoesNotExist()
        val bounds = labels.map { compose.onNodeWithContentDescription(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        val cutout = camera
        if (cutout != null) {
            for (button in bounds) {
                assertTrue("Cutout $cutout overlaps $button", button.top >= cutout.bottom - 1.dp ||
                    button.right <= cutout.left || button.left >= cutout.right)
            }
        }
        if (width >= 400.dp && (cutout == null || cutout.right - cutout.left <= 60.dp)) {
            assertTrue("Toolbar moved below $cutout: $bounds", bounds.all { it.top <= 9.dp })
        }
        for (label in labels) compose.onNodeWithContentDescription(label).performClick()
        compose.runOnIdle { assertEquals(listOf("refresh", "menu", "settings", "account"), actions) }
    }

    @Test
    fun toolbarOnlySeesWindowCutoutsThatReachTheTopRow() {
        compose.runOnIdle {
            MainActivityWindowController(compose.activity).applyCurrentMode(false, false)
        }
        var actual: TopCutout? = null
        var scale = 1f
        compose.setContent {
            val density = LocalDensity.current
            val cutout = currentTopCutout()
            SideEffect { actual = cutout; scale = density.density }
            Box(Modifier.fillMaxSize())
        }
        compose.runOnIdle {
            val root = compose.activity.window.decorView
            val bounds = ViewCompat.getRootWindowInsets(root)?.displayCutout?.boundingRects.orEmpty().ifEmpty {
                // Some inner screens report their camera only through a separate panel outline.
                val origin = IntArray(2).also { root.getLocationOnScreen(it) }
                val frame = IntRect(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height)
                root.readCutouts(frame, root.rootWindowInsets, null).takeIf { it.fromConfiguration }
                    ?.bounds.orEmpty().map { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
            }
            val rect = bounds.firstOrNull { !it.isEmpty && it.top < 56 * scale && it.bottom > 0 }
            val expected = rect?.let { TopCutout((it.left / scale).dp, (it.right / scale).dp, (it.bottom / scale).dp) }
            assertEquals(expected, actual)
        }
    }

    @Test
    fun enteringAndLeavingPlaybackRestoresTheCorrectNavigationBarMode() {
        val window = compose.activity.window
        val modes = MainActivityWindowController(compose.activity)
        compose.setContent { Box(Modifier.fillMaxSize()) }
        val bars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
        for (player in listOf(false, true, false)) {
            compose.runOnIdle {
                WindowCompat.getInsetsController(window, window.decorView).show(bars)
            }
            compose.waitForIdle()
            compose.runOnIdle { modes.applyCurrentMode(isPlayerRoute = player, isInPictureInPictureMode = false) }
            awaitAppBars(window, player)
        }
    }

    private fun awaitAppBars(window: Window, player: Boolean) {
        val navigationVisible = compose.runOnIdle { compose.activity.usesPhoneGestureBar(player) }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnUiThread {
                val root = window.decorView
                val insets = ViewCompat.getRootWindowInsets(root)
                root.hasWindowFocus() && insets != null && !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                    insets.isVisible(WindowInsetsCompat.Type.navigationBars()) == navigationVisible
            }
        }
    }
}
