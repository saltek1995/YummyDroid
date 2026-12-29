package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import me.yummydroid.app.AppRoute
import me.yummydroid.app.YummyDroidUiState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class AppLayerTransitionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun opaqueDetailsStopBackgroundDrawingOnlyUntilBackStarts() {
        val home = AppScreenLayer(AppScreenKey.Home, YummyDroidUiState())
        val details = AppScreenLayer(AppScreenKey.Details(10), YummyDroidUiState(route = AppRoute.Details(10)))
        val show = mutableStateOf(false)
        val closing = mutableStateOf(false)
        var draws = 0
        lateinit var root: View
        compose.mainClock.autoAdvance = false
        compose.setContent {
            root = LocalView.current
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                Box(Modifier.fillMaxSize()) {
                    AppScreenLayers(
                        if (show.value && !closing.value) listOf(home, details) else listOf(home),
                        if (closing.value) listOf(details) else emptyList(),
                    ) { layer, active, z, visible ->
                        AppLayerContainer(z, visible, active, opaque = layer.key is AppScreenKey.Details) {
                            if (layer.key == AppScreenKey.Home) Box(Modifier.fillMaxSize().drawBehind { draws++ })
                            else Box(Modifier.fillMaxSize().background(Color.Red))
                        }
                    }
                }
            }
        }
        fun drawsHome(): Boolean = compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            draws = 0
            root.draw(Canvas(bitmap))
            bitmap.recycle()
            draws > 0
        }
        compose.mainClock.advanceTimeBy(500)
        assertTrue(drawsHome())
        compose.runOnIdle { show.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(80)
        assertTrue(drawsHome())
        compose.mainClock.advanceTimeBy(500)
        assertFalse(drawsHome())
        compose.runOnIdle { closing.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(80)
        assertTrue(drawsHome())
        compose.mainClock.autoAdvance = true
    }

    @Test fun exitingDetailsKeepTheirCompositionAndContentUntilTheFadeFinishes() {
        val closing = mutableStateOf(false)
        val removed = mutableStateOf(false)
        val layer = AppScreenLayer(AppScreenKey.Details(10), YummyDroidUiState(route = AppRoute.Details(10)))
        var mounts = 0
        var disposals = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
            Box(Modifier.fillMaxSize().background(Color.Blue).testTag("screen")) {
                AppScreenLayers(
                    renderedLayers = if (closing.value) emptyList() else listOf(layer),
                    exitingLayers = if (closing.value && !removed.value) listOf(layer) else emptyList(),
                ) { _, active, zIndex, visible ->
                    DisposableEffect(Unit) { mounts++; onDispose { disposals++ } }
                    AppLayerContainer(zIndex, visible, active, scaleFrom = 1f) {
                        Box(Modifier.fillMaxSize().background(Color.Red).testTag("outgoing"))
                    }
                }
            }
            }
        }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle { closing.value = true }
        compose.mainClock.advanceTimeBy(112)
        compose.onNodeWithTag("outgoing").assertIsDisplayed()
        assertEquals(1, mounts)
        assertEquals(0, disposals)
        compose.mainClock.advanceTimeBy(250)
        compose.runOnIdle { removed.value = true }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("outgoing").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, disposals) }
    }
}
