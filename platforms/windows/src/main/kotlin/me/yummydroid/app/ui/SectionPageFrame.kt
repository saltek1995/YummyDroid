package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

internal class DesktopSectionHeader {
    var title by mutableStateOf<String?>(null)
    var tools by mutableStateOf<ShelfPageTools?>(null)
    var back: (() -> Unit)? = null
}

internal val LocalDesktopSectionHeader = staticCompositionLocalOf<DesktopSectionHeader?> { null }
internal val LocalSectionWindow = staticCompositionLocalOf<DesktopFrame?> { null }

@Composable
internal fun SectionPageFrame(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val header = LocalDesktopSectionHeader.current
    if (header != null) {
        val current by rememberUpdatedState(onBack)
        DisposableEffect(header, title) {
            header.title = title
            header.back = { current() }
            onDispose {
                header.title = null
                header.back = null
            }
        }
        Box(Modifier.fillMaxSize().articlePaging()) { content() }
    } else {
        val frame = LocalSectionWindow.current
        StandaloneSectionPage(
            title, onBack, Modifier.dialogNavigation(onBack), dragArea = { frame?.dragArea?.invoke(it) },
            windowControls = { if (frame != null) DesktopWindowActions(frame, it) }, content = content,
        )
    }
}
