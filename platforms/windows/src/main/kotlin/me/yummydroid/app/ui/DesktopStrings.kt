package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage

internal class DesktopString(
    private val default: String,
    private val english: String?,
    private val ukrainian: String?,
) {
    fun value(language: ContentLanguage): String = when (language) {
        ContentLanguage.Russian -> default
        ContentLanguage.English -> english ?: default
        ContentLanguage.Ukrainian -> ukrainian ?: default
    }
}

internal fun desktopText(language: ContentLanguage, resId: Int, vararg formatArgs: Any): String {
    val text = R.texts.getValue(resId).value(language)
    return if (formatArgs.isEmpty()) text else String.format(language.locale, text, *formatArgs)
}

@Composable
internal fun uiText(resId: Int, vararg formatArgs: Any): String =
    desktopText(LocalUiLanguage.current, resId, *formatArgs)
