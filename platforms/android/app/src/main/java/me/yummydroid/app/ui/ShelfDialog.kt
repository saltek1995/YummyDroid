package me.yummydroid.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import me.yummydroid.app.FullscreenBackHandler
import me.yummydroid.app.InputAction
import me.yummydroid.app.NavigationKeys
import me.yummydroid.app.hideAppSystemBars
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.isTvBack
import me.yummydroid.app.restoreFullscreenAfterBack

// Dialog has its own Android window. Its keys never pass through MainActivity.
internal const val DialogNeedsKeyTarget = false

internal fun Modifier.bindDialogInput(onDismiss: () -> Unit): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val view = LocalView.current
    val host = LocalActivity.current
    val keys = remember(view) { NavigationKeys() }
    val window = (view.parent as? DialogWindowProvider)?.window
    if (window != null && !view.context.isTelevisionDevice()) {
        FullscreenBackHandler(window, onBack = onDismiss)
    }
    DisposableEffect(controller, view, host) {
        window?.hideAppSystemBars(host)
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) window?.hideAppSystemBars(host) else keys.cancelPending()
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        controller.enterDialog(view)
        onDispose {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
            controller.leaveDialog(view)
        }
    }
    onPreviewKeyEvent { event ->
        val back = if (event.nativeKeyEvent.isTvBack(view)) NavigationKeys.BackTarget.Dialog else null
        keys.intercept(event.nativeKeyEvent, back) { action ->
            if (action != InputAction.Back) return@intercept false
            onDismiss()
            if (host != null) window?.restoreFullscreenAfterBack(host)
            true
        } == true
    }
}

// Android's dialog window handles taps outside the panel itself.
@Composable
internal fun DialogBackdrop(@Suppress("UNUSED_PARAMETER") onDismiss: () -> Unit) = Unit
