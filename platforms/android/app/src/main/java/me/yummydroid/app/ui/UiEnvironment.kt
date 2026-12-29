package me.yummydroid.app.ui

import android.content.Context
import android.content.Intent
import android.util.DisplayMetrics
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.baseUiDensityDpi
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.externalVideoUrl

// ConsumeUnhandledPointerInput
internal fun Modifier.consumeUnhandledPointerInput(key: Any = Unit): Modifier {
    return pointerInput(key) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                event.changes.forEach { change ->
                    if (!change.isConsumed) {
                        change.consume()
                    }
                }
            }
        }
    }
}

// HomeBackToTopHandler
internal class HomeBackToTopHandler(
    val section: BrowseSection,
    private val canHandle: () -> Boolean,
    private val handle: (withFocus: Boolean) -> Boolean,
) {
    fun canHandleBackToTop(): Boolean = canHandle()

    fun handleBackToTop(withFocus: Boolean): Boolean = handle(withFocus)
}

// SiteNavigation
internal fun Context.openUrl(url: String) {
    if (url.isNotBlank()) tryOpenUrl(url.trim())
}

private fun Context.tryOpenUrl(url: String?): Boolean {
    val opened = url != null && runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    }.isSuccess
    if (!opened) Toast.makeText(this, getString(R.string.ui_could_not_open_the_site), Toast.LENGTH_SHORT).show()
    return opened
}

// Only called by explicit UI actions. Invalid links and missing handlers must not start a player load.
internal fun Context.openExternalVideo(video: VideoVariant, onOpened: () -> Unit = {}) {
    if (tryOpenUrl(video.externalVideoUrl())) onOpened()
}

// WindowSize
@Composable
internal fun currentResponsiveWindowSizeDp(): DpSize {
    val containerSize = LocalWindowInfo.current.containerSize
    return responsiveWindowSizeDp(
        widthPixels = containerSize.width,
        heightPixels = containerSize.height,
        densityDpi = LocalContext.current.baseUiDensityDpi(),
    )
}

internal fun responsiveWindowSizeDp(
    widthPixels: Int,
    heightPixels: Int,
    densityDpi: Int,
): DpSize {
    if (widthPixels <= 0 || heightPixels <= 0 || densityDpi <= 0) return DpSize.Zero
    val dpPerPixel = DisplayMetrics.DENSITY_DEFAULT.toFloat() / densityDpi
    return DpSize(
        width = (widthPixels * dpPerPixel).dp,
        height = (heightPixels * dpPerPixel).dp,
    )
}
