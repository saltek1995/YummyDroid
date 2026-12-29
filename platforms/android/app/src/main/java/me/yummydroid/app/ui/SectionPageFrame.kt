package me.yummydroid.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.yummydroid.app.FullscreenBackHandler

@Composable
internal fun SectionPageFrame(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    if (hasCatalogFrame()) {
        CatalogPage(title, onBack) { Box(Modifier.fillMaxSize().articlePaging()) { content() } }
    } else {
        FullscreenBackHandler(LocalActivity.current?.window, enabled = LocalUiControlEffectsEnabled.current, onBack = onBack)
        StandaloneSectionPage(title, onBack, Modifier.windowInsetsPadding(WindowInsets.displayCutout).imePadding().articlePaging(), content = content)
    }
}
