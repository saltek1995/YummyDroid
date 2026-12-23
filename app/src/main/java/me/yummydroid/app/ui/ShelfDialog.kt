package me.yummydroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import me.yummydroid.app.hideAppSystemBars
import me.yummydroid.app.InputAction
import me.yummydroid.app.NavigationKeys
import me.yummydroid.app.isTvBack
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

internal val ShelfPanelColor = Color(0xFF191B23)
internal val ShelfPanelBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
internal val ShelfPanelShape = RoundedCornerShape(22.dp)

// Dialog has its own Android window. Its keys never pass through MainActivity.
internal fun Modifier.dialogNavigation(onDismiss: () -> Unit): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val view = LocalView.current
    val keys = remember(view) { NavigationKeys() }
    DisposableEffect(controller, view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        window?.hideAppSystemBars()
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) window?.hideAppSystemBars() else keys.cancelPending()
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
            if (action == InputAction.Back) onDismiss()
            action == InputAction.Back
        } == true
    }
}

@Composable
internal fun DialogHeaderAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        shape = YummyRadii.actionShape,
        modifier = modifier.navigationFocusTarget().focusRing(YummyRadii.actionShape),
    ) {
        Icon(icon, label, modifier = Modifier.size(21.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfDialog(
    icon: ImageVector,
    maxPanelWidth: Dp,
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: (@Composable () -> Unit)?,
    dismissButton: (@Composable () -> Unit)? = null,
    scrollBody: Boolean = false,
    headerActions: (@Composable () -> Unit)? = null,
    focusClose: Boolean = false,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints {
            val compact = confirmButton == null && dismissButton == null
            val short = maxHeight < 400.dp
            val margin = when {
                short || maxWidth < 320.dp -> 8.dp
                maxWidth < 600.dp -> 14.dp
                else -> 24.dp
            }
            val width = minOf(maxPanelWidth, (maxWidth - margin * 2).coerceAtLeast(1.dp))
            val height = (maxHeight - margin * 2).coerceAtLeast(1.dp)
            val inset = when {
                width < 270.dp -> 8.dp
                width < 330.dp -> 12.dp
                width < 480.dp -> 16.dp
                else -> 20.dp
            }
            val vertical = if (short) 8.dp else 12.dp
            val colors = MaterialTheme.colorScheme
            Surface(
                modifier = Modifier.width(width).heightIn(max = height).dialogNavigation(onDismissRequest).yummyDialogMotion(),
                shape = ShelfPanelShape,
                color = ShelfPanelColor,
                border = ShelfPanelBorder,
                contentColor = colors.onSurface,
            ) {
                Column {
                    if (compact) {
                        Layout(
                            modifier = Modifier.fillMaxWidth().padding(start = inset, end = 4.dp, top = 4.dp),
                            content = {
                                Box(Modifier.semantics { heading() }) {
                                    ProvideTextStyle(MaterialTheme.typography.titleMedium, title)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    headerActions?.invoke()
                                    DialogHeaderAction(
                                        Icons.Default.Close, uiText(UiStringKey.Close), onDismissRequest,
                                        Modifier.navigationEntryFocus(focusClose),
                                    )
                                }
                            },
                        ) { (heading, buttons), constraints ->
                            val loose = constraints.copy(minWidth = 0, minHeight = 0)
                            val actions = buttons.measure(loose)
                            val room = constraints.maxWidth - actions.width
                            val stacked = headerActions != null && heading.minIntrinsicWidth(loose.maxHeight) > room
                            val label = heading.measure(if (stacked) loose else loose.copy(maxWidth = room))
                            val top = if (stacked) 6.dp.roundToPx() else 0
                            val h = if (stacked) top + label.height + actions.height else maxOf(label.height, actions.height)
                            layout(constraints.maxWidth, h) {
                                label.placeRelative(0, if (stacked) top else (h - label.height) / 2)
                                actions.placeRelative(room, if (stacked) h - actions.height else (h - actions.height) / 2)
                            }
                        }
                    } else Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = inset, vertical = vertical)
                            .semantics { heading() },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(21.dp))
                        ProvideTextStyle(MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), title)
                    }
                    // Lists and forms already own their scroll state. Only plain messages need a viewport.
                    Box(
                        Modifier.weight(1f, fill = false).fillMaxWidth()
                            .padding(start = inset, end = inset, bottom = vertical)
                            .then(if (scrollBody) Modifier.navigationVerticalScroll(rememberScrollState()) else Modifier),
                    ) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
                    }
                    if (compact) return@Column
                    HorizontalDivider(color = colors.onSurface.copy(alpha = 0.08f))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().heightIn(max = height * 0.45f)
                            .navigationVerticalScroll(rememberScrollState())
                            .padding(horizontal = inset, vertical = if (short) 6.dp else 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        dismissButton?.invoke()
                        confirmButton?.invoke()
                    }
                }
            }
        }
    }
}
