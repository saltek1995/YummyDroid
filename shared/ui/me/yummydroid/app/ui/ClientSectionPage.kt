package me.yummydroid.app.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Lists and articles always share the main viewport. The host supplies the surrounding navigation. */
@Composable
internal fun ClientSectionPage(
    title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    SectionPageFrame(title, onBack) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = shelfHorizontalPadding(maxWidth))
                    .padding(bottom = 8.dp).focusGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = content,
            )
        }
    }
}

/** Settings and direct entries that have no surrounding catalog toolbar. */
@Composable
internal fun StandaloneSectionPage(
    title: String, modifier: Modifier = Modifier,
    camera: TopCutout? = null,
    dragArea: @Composable (Modifier) -> Unit = {},
    windowControls: @Composable (Modifier) -> Unit = {},
    content: @Composable () -> Unit,
) {
    Surface(modifier.fillMaxSize().navigationFocusBoundary(enabled = LocalUiControlEffectsEnabled.current), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val pitch = windowControlPitch(maxWidth)
            val edge = toolbarEdgePadding(shelfHorizontalPadding(maxWidth), pitch)
            val split = camera?.splitToolbar(maxWidth, edge, tools = 0, withCaption = true)
                ?.takeIf { (it.captionWidth ?: 0.dp) >= ToolbarCaptionMinWidth }
            val top = if (split == null) camera?.bottom ?: 0.dp else 0.dp
            val slot = Modifier.width(pitch).wrapContentWidth().width(ToolbarTarget)
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = edge, vertical = 6.dp).padding(top = top),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = if (split?.captionAtEnd == true) Alignment.CenterEnd else Alignment.CenterStart) {
                        ShelfToolbarCaption(title, split?.captionWidth?.let { Modifier.width(it) } ?: Modifier.fillMaxWidth())
                        dragArea(Modifier.matchParentSize())
                    }
                    windowControls(slot)
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        }
    }
}
