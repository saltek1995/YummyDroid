package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun DialogHeaderAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    ActionHint(label) {
        IconButton(
            onClick = onClick,
            modifier = modifier.focusRing(YummyRadii.actionShape, enabled),
            shape = YummyRadii.actionShape,
            enabled = enabled,
        ) {
            Icon(icon, label, modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
internal fun FieldAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    DialogHeaderAction(
        icon, label, onClick,
        Modifier.padding(end = YummySpacing.xs).size(YummySizes.actionSize).then(modifier),
        enabled,
    )
}

internal val DefaultShelfDialogWidth = 680.dp

@Composable
internal fun ShelfDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    maxPanelWidth: Dp = DefaultShelfDialogWidth,
    content: @Composable ColumnScope.() -> Unit,
) = ShelfDialog(
    maxPanelWidth = maxPanelWidth,
    onDismissRequest = onDismiss,
    paneTitle = title,
    text = {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            content = content,
        )
    },
    confirmButton = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfDialog(
    maxPanelWidth: Dp,
    onDismissRequest: () -> Unit,
    paneTitle: String,
    text: @Composable () -> Unit,
    confirmButton: (@Composable () -> Unit)?,
    dismissButton: (@Composable () -> Unit)? = null,
    scrollBody: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
    edgeToEdge: Boolean = false,
    preferredPanelHeight: Dp? = null,
    messageReturnFocus: FocusRequester? = null,
    modeless: Boolean = false,
) {
    ShelfDialogHost(modeless, onDismissRequest) { anchored ->
        val layout = dialogPanelLayout(maxPanelWidth, preferredPanelHeight, anchored)
        ShelfDialogSurface(layout, paneTitle, onDismissRequest, modeless, edgeToEdge) {
            if (edgeToEdge) {
                Box(Modifier.fillMaxWidth()) { text() }
                return@ShelfDialogSurface
            }
            if (actions != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = layout.gap),
                    horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                ) { actions() }
            }
            Box(
                Modifier.weight(1f, fill = layout.fixedHeight != null).fillMaxWidth()
                    .then(if (scrollBody) Modifier.dialogBodyScroll(messageReturnFocus) else Modifier),
            ) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
            }
            if (confirmButton == null && dismissButton == null) return@ShelfDialogSurface
            DialogActionGroup(
                modifier = Modifier.fillMaxWidth().heightIn(max = layout.footerLimit)
                    .dialogVerticalScroll(rememberScrollState())
                    .padding(top = layout.gap),
            ) {
                dismissButton?.invoke()
                confirmButton?.invoke()
            }
        }
    }
}

@Composable
private fun ShelfDialogHost(
    modeless: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable BoxWithConstraintsScope.(anchored: Boolean) -> Unit,
) {
    // Each modal has its own window. Carry the mode used to open it across that boundary once.
    val owner = LocalInputModeManager.current
    val openedWithKeys = remember { owner.inputMode == InputMode.Keyboard }
    val anchor = LocalShelfPopupAnchor.current
    val panel: @Composable () -> Unit = {
        val input = LocalInputModeManager.current
        LaunchedEffect(input) {
            if (openedWithKeys && input.inputMode == InputMode.Touch) input.requestInputMode(InputMode.Keyboard)
        }
        // A modeless panel only owns input within the visible surface. In particular,
        // don't install even a passive pointer observer over the underlying window.
        val container = if (modeless) Modifier.fillMaxSize() else Modifier.observeNavigationInput()
        BoxWithConstraints(container, contentAlignment = Alignment.Center) {
            if (!modeless && anchor == null) DialogBackdrop(onDismissRequest)
            content(anchor != null)
        }
    }
    if (modeless) {
        panel()
    } else if (anchor != null) {
        ShelfPopup(anchor, onDismissRequest, panel)
    } else {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = false),
            content = panel,
        )
    }
}

private class DialogPanelLayout(val width: Dp, val height: Dp, val fixedHeight: Dp?, short: Boolean) {
    val inset = when {
        short || width < 280.dp -> YummySpacing.sm
        width < 400.dp -> YummySpacing.md
        else -> YummySpacing.lg
    }
    val gap = if (short) YummySpacing.sm else YummySpacing.md
    val footerLimit: Dp
        get() {
            val twoRows = YummySizes.actionSize * 2 + YummySpacing.sm + gap
            return maxOf(height * .45f, minOf(twoRows, height * .60f))
        }
}

private fun BoxWithConstraintsScope.dialogPanelLayout(
    maxPanelWidth: Dp,
    preferredPanelHeight: Dp?,
    anchored: Boolean,
): DialogPanelLayout {
    val short = maxHeight < 400.dp
    val margin = when {
        short || maxWidth < 320.dp -> 8.dp
        maxWidth < 600.dp -> 14.dp
        else -> 24.dp
    }
    val width = minOf(maxPanelWidth, (maxWidth - margin * 2).coerceAtLeast(1.dp))
    val verticalMargin = if (maxHeight < 500.dp) minOf(margin, 16.dp) else margin
    val height = if (anchored) maxHeight else (maxHeight - verticalMargin * 2).coerceAtLeast(1.dp)
    // Async panels keep the same bounds through loading, errors and short/long results.
    return DialogPanelLayout(width, height, preferredPanelHeight?.coerceIn(1.dp, height), short)
}

@Composable
private fun ShelfDialogSurface(
    layout: DialogPanelLayout,
    paneTitle: String,
    onDismissRequest: () -> Unit,
    modeless: Boolean,
    edgeToEdge: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(
        LocalShelfOverlayInsets provides PaddingValues(0.dp),
        LocalDialogPanel provides !edgeToEdge,
    ) {
        Surface(
            modifier = Modifier.width(layout.width)
                .heightIn(min = layout.fixedHeight ?: 0.dp, max = layout.fixedHeight ?: layout.height)
                .semantics {
                    this.paneTitle = paneTitle
                    dismiss {
                        onDismissRequest()
                        true
                    }
                }
                .then(
                    if (modeless) Modifier.observeNavigationInput().bindDialogInput(onDismissRequest)
                        .focusGroup().yummyAppearMotion(scaleFrom = 1f)
                    else Modifier.dialogNavigation(onDismissRequest).yummyDialogMotion(),
                ),
            shape = ShelfPanelShape,
            shadowElevation = if (modeless) 16.dp else 0.dp,
            border = ShelfPanelBorder,
            color = ShelfPanelColor,
            contentColor = colors.onSurface,
        ) {
            Column(Modifier.padding(if (edgeToEdge) YummySpacing.xs else layout.inset), content = content)
        }
    }
}

private fun KeyEvent.dialogScrollDistance(viewport: Int): Float? {
    if (!unmodified()) return null
    return when (key) {
        Key.DirectionDown -> viewport * .6f
        Key.DirectionUp -> -viewport * .6f
        else -> pageScrollDistance(key, viewport)
    }
}

@Composable
internal fun Modifier.dialogBodyScroll(returnFocus: FocusRequester?): Modifier {
    val scroll = rememberScrollState()
    // Interactive forms already have their own focus targets. A plain message only needs one when clipped.
    if (returnFocus == null || scroll.viewportSize == 0 || scroll.maxValue == 0) return dialogVerticalScroll(scroll)
    val scope = rememberCoroutineScope()
    return focusRing(YummyRadii.mediumShape)
        .navigationKeyPolicy { event ->
            val distance = event.dialogScrollDistance(scroll.viewportSize) ?: return@navigationKeyPolicy false
            if (event.type == KeyEventType.KeyDown) {
                if (event.key == Key.DirectionDown && !scroll.canScrollForward) returnFocus.requestFocusSafely()
                else scope.launch { scroll.scrollBy(distance) }
            }
            true
        }
        .focusable()
        .padding(YummySpacing.xs)
        .dialogVerticalScroll(scroll)
}
