package me.yummydroid.app.ui

import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(qualifiers = "w840dp-h480dp-land-mdpi")
class DownloadCutoutTest : RobolectricComposeFixture() {
    @Test
    fun downloadActionsAvoidTheCameraOnlyWhileTheirRowOverlapsIt() {
        val task = DownloadTaskUi(11, 42, 17, "Series", "Episode 2", state = DownloadTaskState.Running)
        val top = mutableStateOf(64.dp)
        var cancelled = 0
        lateinit var observer: WindowCutouts
        setEnglishContent {
            val view = LocalView.current
            observer = remember(view) { WindowCutouts(view) }
            CompositionLocalProvider(LocalWindowCutouts provides observer) {
                Box(Modifier.fillMaxSize()) {
                    val position = Modifier.offset { IntOffset(0, top.value.roundToPx()) }
                    DownloadTaskCard(task, {}, { cancelled++ }, {}, {}, position)
                }
            }
        }
        val cancel = compose.onNodeWithContentDescription("Cancel download")
        val initial = cancel.assertIsDisplayed().getUnclippedBoundsInRoot()
        val display = compose.runOnIdle { checkNotNull(observer.view.display) }
        val screen = shadowOf(display)
        val camera = DisplayCutout(Insets.of(0, 0, 64, 0), null, null, Rect(776, 60, 840, 220), null)
        try {
            compose.runOnIdle {
                screen.setDisplayCutout(camera)
                observer.onDisplayAdded(display.displayId)
                observer.refresh()
            }
            val moved = cancel.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(initial.right > 776.dp && moved.right <= 772.dp, "$initial -> $moved")
            assertEquals(initial.right - initial.left, moved.right - moved.left)
            cancel.performClick()
            compose.runOnIdle {
                assertEquals(1, cancelled)
                top.value = 250.dp
            }
            assertEquals(initial.right, cancel.getUnclippedBoundsInRoot().right)
            compose.runOnIdle { top.value = 64.dp }
            assertEquals(moved, cancel.getUnclippedBoundsInRoot())
            compose.runOnIdle {
                screen.setDisplayCutout(null)
                observer.onDisplayRemoved(display.displayId)
                observer.refresh()
            }
            assertEquals(initial, cancel.getUnclippedBoundsInRoot())
        } finally {
            screen.setDisplayCutout(null)
        }
    }
}
