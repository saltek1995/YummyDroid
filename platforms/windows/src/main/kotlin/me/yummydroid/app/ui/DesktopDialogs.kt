package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp

@Composable
internal fun DialogBackdrop(onDismiss: () -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    Box(Modifier.fillMaxSize().secondaryClickBack(onDismiss).pointerInput(Unit) {
        detectTapGestures { dismiss() }
    })
}

internal const val DialogNeedsKeyTarget = true

internal fun Modifier.bindDialogInput(onDismiss: () -> Unit): Modifier =
    secondaryClickBack(onDismiss).onPreviewKeyEvent {
        if (!it.isDesktopBack()) return@onPreviewKeyEvent false
        if (it.type == KeyEventType.KeyUp) onDismiss()
        true
    }

internal fun Modifier.navigationVerticalScroll(state: ScrollState): Modifier = verticalScroll(state)

@Composable
internal fun DesktopDialog(
    title: String, onDismiss: () -> Unit, maxPanelWidth: Dp = DefaultShelfDialogWidth,
    article: ScrollableState? = null,
    bodyModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = CompositionLocalProvider(LocalArticleScroll provides article) {
    ShelfDialog(title, onDismiss, modifier = bodyModifier, maxPanelWidth = maxPanelWidth, content = content)
}
