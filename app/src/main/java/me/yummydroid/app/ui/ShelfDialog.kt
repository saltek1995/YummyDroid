package me.yummydroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import me.yummydroid.app.InputAction
import me.yummydroid.app.NavigationKeys
import me.yummydroid.app.isTvBack

internal val ShelfPanelColor = Color(0xFF191B23)
internal val ShelfPanelBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
internal val ShelfPanelShape = RoundedCornerShape(22.dp)

// Dialog has its own Android window. Its keys never pass through MainActivity.
internal fun Modifier.dialogNavigation(onDismiss: () -> Unit): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val view = LocalView.current
    val keys = remember(view) { NavigationKeys() }
    DisposableEffect(controller, view) {
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { if (!it) keys.cancelPending() }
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
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints {
            val compact = confirmButton == null && dismissButton == null
            val short = maxHeight < 400.dp || compact
            val margin = when {
                short -> 8.dp
                maxWidth < 600.dp -> 14.dp
                else -> 24.dp
            }
            val width = minOf(maxPanelWidth, (maxWidth - margin * 2).coerceAtLeast(1.dp))
            val height = (maxHeight - margin * 2).coerceAtLeast(1.dp)
            val inset = when {
                width < 330.dp -> 12.dp
                width < 480.dp -> 16.dp
                else -> 20.dp
            }
            val vertical = if (short) 8.dp else 14.dp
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
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = inset + 8.dp, end = 4.dp, top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.weight(1f).semantics { heading() }) {
                                ProvideTextStyle(MaterialTheme.typography.titleMedium, title)
                            }
                            androidx.compose.material3.IconButton(onClick = onDismissRequest, modifier = Modifier.navigationFocusTarget()) {
                                Icon(Icons.Default.Close, uiText(UiStringKey.Close), modifier = Modifier.size(20.dp))
                            }
                        }
                    } else Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = inset, vertical = vertical)
                            .semantics { heading() },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(if (short) 32.dp else 38.dp)
                                .background(colors.primary.copy(alpha = 0.13f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(21.dp))
                        }
                        val style = if (short) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
                        ProvideTextStyle(style.copy(fontWeight = FontWeight.Bold), title)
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
                            .padding(horizontal = inset, vertical = if (short) 6.dp else 12.dp),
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
