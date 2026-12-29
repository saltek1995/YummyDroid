package me.yummydroid.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.yummydroid.app.FullscreenBackHandler

@Composable
internal fun SectionPageFrame(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    if (hasCatalogFrame()) {
        CatalogPage(title, onBack) { Box(Modifier.fillMaxSize().articlePaging()) { content() } }
    } else {
        FullscreenBackHandler(LocalActivity.current?.window, enabled = LocalUiControlEffectsEnabled.current, onBack = onBack)
        ShelfWindow(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Bottom))
                .imePadding().articlePaging(),
        ) { start, end, obstacles ->
            val camera = obstacles.forRow(6.dp, 6.dp + ToolbarTarget)
            StandaloneSectionPage(
                title, onBack, Modifier.padding(start = start, end = end),
                camera = camera?.copy(left = camera.left - start, right = camera.right - start), content = content,
            )
        }
    }
}
