package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import java.io.File
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.ui.theme.YummyDroidTheme

@Composable
internal fun ClassicAuditTheme(content: @Composable () -> Unit) {
    YummyDroidTheme { AppAppearanceTheme(AppAppearance.Classic, content) }
}

internal fun Bitmap.assertClassicSecondaryButton(button: SemanticsNodeInteraction) {
    val bounds = button.assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInWindow
    val w = bounds.width.toInt()
    val h = bounds.height.toInt()
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, bounds.left.toInt(), bounds.top.toInt(), w, h)
    // The fill occupies most of the button even with rounded corners, text or a compact icon.
    val filled = pixels.count { it == 0xFF353741.toInt() }
    assertTrue(filled > pixels.size / 2, "Expected #353741 on button at $bounds, found $filled of ${pixels.size} pixels")
}

internal fun AndroidComposeTestRule<*, *>.captureCatalogPage(
    name: String,
    settle: Boolean = true,
    dialog: Boolean = false,
) = captureUi(name, settle) {
    if (dialog) checkNotNull(frontDialog().window).decorView else activity.window.decorView
}

internal fun ComposeTestRule.captureDialog(name: String, verify: (Bitmap) -> Unit = {}) = captureUi(name, true, verify) {
    // A sub-dialog can share its title with the still-mounted parent behind it.
    checkNotNull(frontDialog().window).decorView
}

private fun ComposeTestRule.captureUi(
    name: String, settle: Boolean, verify: (Bitmap) -> Unit = {}, view: () -> View,
) {
    if (settle) mainClock.advanceTimeBy(600)
    val image = runOnIdle {
        val root = view()
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }
    try {
        val directory = File("build/reports/gui-audit").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Failed to write $name.png" }
        }
        verify(image)
    } finally {
        image.recycle()
    }
}
