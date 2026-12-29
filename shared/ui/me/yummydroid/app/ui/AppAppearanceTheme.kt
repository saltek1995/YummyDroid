package me.yummydroid.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.ui.theme.withAppearance

@Composable
internal fun AppAppearanceTheme(appearance: AppAppearance, content: @Composable () -> Unit) {
    ShelfTheme {
        val classic = MaterialTheme.colorScheme
        val systemDark = appearance == AppAppearance.System && isSystemInDarkTheme()
        val scheme = remember(classic, appearance, systemDark) { classic.withAppearance(appearance, systemDark) }
        MaterialTheme(colorScheme = scheme) {
            val contentColor = if (isLightAppearance()) scheme.onBackground else LocalContentColor.current
            CompositionLocalProvider(LocalContentColor provides contentColor, content = content)
        }
    }
}

@Composable
internal fun isLightAppearance(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f
