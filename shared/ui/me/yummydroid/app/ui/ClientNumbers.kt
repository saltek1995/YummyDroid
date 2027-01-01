package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import me.yummydroid.app.ByteSizeUnits
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.formatByteSize
import me.yummydroid.app.formatCompactCount

internal val LocalUiLanguage = staticCompositionLocalOf { ContentLanguage.Russian }
internal val LocalContentLanguage = staticCompositionLocalOf { ContentLanguage.Russian }

internal fun <T> pluralWordKey(
    count: Long,
    language: ContentLanguage,
    one: T,
    few: T,
    many: T,
): T {
    if (language == ContentLanguage.English) return if (count == 1L || count == -1L) one else many
    val mod100 = kotlin.math.abs(count % 100)
    val mod10 = mod100 % 10
    return when {
        mod100 in 11..14 -> many
        mod10 == 1L -> one
        mod10 in 2L..4L -> few
        else -> many
    }
}

@Composable
internal fun localizedEpisodesWord(count: Int): String = uiText(
    pluralWordKey(
        count.toLong(), LocalUiLanguage.current,
        R.string.ui_episode_one, R.string.ui_episode_few, R.string.ui_episode_many,
    ),
)

@Composable
internal fun localizedViews(value: Long): String {
    val thousand = uiText(R.string.ui_number_thousand_suffix)
    val million = uiText(R.string.ui_number_million_suffix)
    return remember(value, thousand, million) { formatCompactCount(value, thousand, million) }
}

@Composable
internal fun rememberByteSizeFormatter(): (Long) -> String {
    val unit = uiText(R.string.ui_unit_byte)
    val kb = uiText(R.string.ui_unit_kilobyte)
    val mb = uiText(R.string.ui_unit_megabyte)
    val gb = uiText(R.string.ui_unit_gigabyte)
    return remember(unit, kb, mb, gb) {
        val units = ByteSizeUnits(unit, kb, mb, gb)
        return@remember { bytes -> formatByteSize(bytes, units) }
    }
}

@Composable
internal fun localizedByteSize(bytes: Long): String {
    val format = rememberByteSizeFormatter()
    return remember(bytes, format) { format(bytes) }
}
