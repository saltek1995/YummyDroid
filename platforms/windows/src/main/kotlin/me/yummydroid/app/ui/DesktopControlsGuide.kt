package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image as SkiaImage

@Composable
internal fun DesktopControlsGuide(seekSeconds: Int, updates: ClientAboutUpdates, onDismiss: () -> Unit) {
    val logo = remember {
        DesktopFrame::class.java.getResourceAsStream("/app_logo_foreground.png")?.use {
            BitmapPainter(SkiaImage.makeFromEncoded(it.readBytes()).toComposeImageBitmap())
        }
    }
    val build = remember {
        ClientBuildInfo(version = System.getProperty("jpackage.app-version"), system = desktopPlatform.displayName)
    }
    ClientAboutDialog(build = build, onDismiss = onDismiss, icon = logo, updates = updates, keyboardSeekSeconds = seekSeconds)
}
