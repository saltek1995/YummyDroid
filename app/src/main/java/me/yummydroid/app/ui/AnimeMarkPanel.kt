package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.readyDataOrNull

private data class AnimeListMarkVisual(
    val icon: ImageVector,
    val color: Color,
)

private fun UserAnimeListMark.visual(): AnimeListMarkVisual = when (this) {
    UserAnimeListMark.Watching -> AnimeListMarkVisual(Icons.Default.RemoveRedEye, Color(0xFFFF5E66))
    UserAnimeListMark.Planned -> AnimeListMarkVisual(Icons.Default.Cloud, Color(0xFFB66DFF))
    UserAnimeListMark.Watched -> AnimeListMarkVisual(Icons.Default.Flag, Color(0xFF35D47A))
    UserAnimeListMark.Postponed -> AnimeListMarkVisual(Icons.Default.Schedule, Color(0xFFFFB71B))
    UserAnimeListMark.Dropped -> AnimeListMarkVisual(Icons.Default.VisibilityOff, Color(0xFF9EA3AA))
}

internal val LocalAnimeCardMarks = compositionLocalOf<Map<Long, UserAnimeMark>> { emptyMap() }

@Composable
internal fun AnimeMarkIcons(animeId: Long, modifier: Modifier = Modifier, vertical: Boolean = false) {
    val mark = LocalAnimeCardMarks.current[animeId] ?: return
    if (mark.list == null && !mark.isFavorite) return
    val icons: @Composable () -> Unit = {
        mark.list?.let { list ->
            val visual = list.visual()
            AnimeMarkIcon(visual.icon, list.localizedTitle(), visual.color, vertical)
        }
        if (mark.isFavorite) {
            AnimeMarkIcon(Icons.Default.Favorite, uiText(UiStringKey.Favorites), MaterialTheme.colorScheme.primary, vertical)
        }
    }
    if (vertical) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { icons() }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { icons() }
    }
}

@Composable
private fun AnimeMarkIcon(icon: ImageVector, title: String, color: Color, vertical: Boolean) {
    Box(
        modifier = Modifier.size(if (vertical) AnimeCardBadgeHeight else 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun AnimeMarkPanelModern(
    auth: AuthUiState,
    animeMark: LoadState<UserAnimeMark?>,
    onOpenLogin: () -> Unit,
    onSelectListMark: (UserAnimeListMark) -> Unit,
    onToggleFavorite: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
    maxWidth: Dp = 392.dp,
) {
    val mark = animeMark.readyDataOrNull() ?: UserAnimeMark()
    val selectListMark: (UserAnimeListMark) -> Unit = if (auth.profile == null) {
        { if (!auth.loading) onOpenLogin() }
    } else {
        onSelectListMark
    }
    val toggleFavorite: () -> Unit = if (auth.profile == null) {
        { if (!auth.loading) onOpenLogin() }
    } else {
        onToggleFavorite
    }

    Column(
        modifier = modifier.widthIn(max = maxWidth),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimeMarkSegmentedControl(
            mark = mark,
            onSelectListMark = selectListMark,
            onToggleFavorite = toggleFavorite,
            focusGridState = focusGridState,
            focusIndexOffset = focusIndexOffset,
            focusBlockKey = focusBlockKey,
            maxWidth = maxWidth,
            modifier = Modifier.fillMaxWidth(),
        )
        if (animeMark is LoadState.Error) {
            InlineErrorMessage(message = animeMark.message)
            val retryFocusModifier = if (focusGridState != null) {
                Modifier.visualFocusGridItem(
                    state = focusGridState,
                    index = focusIndexOffset + UserAnimeListMark.displayOrder.size + 1,
                    horizontal = true,
                    vertical = true,
                    blockKey = focusBlockKey,
                    blockEntryIndex = focusIndexOffset,
                )
            } else {
                Modifier
            }
            DialogActionButton(
                text = uiText(UiStringKey.Retry),
                primary = true,
                onClick = onRetry,
                modifier = retryFocusModifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
internal fun AnimeMarkSegmentedControl(
    mark: UserAnimeMark,
    onSelectListMark: (UserAnimeListMark) -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
    maxWidth: Dp = 392.dp,
) {
    val listMarks = UserAnimeListMark.displayOrder
    val totalMarks = listMarks.size + 1
    val internalFocusGridState = rememberVisualFocusGridState(size = totalMarks)
    val effectiveFocusGridState = focusGridState ?: internalFocusGridState
    val effectiveFocusIndexOffset = if (focusGridState == null) 0 else focusIndexOffset
    var choosing by remember { mutableStateOf(false) }
    if (choosing) {
        SettingsPickerDialog(
            title = uiText(R.string.ux_choose_status),
            options = listOf(null) + listMarks,
            selected = mark.list,
            optionTitle = { it?.localizedTitle() ?: uiText(R.string.ux_no_status) },
            optionIcon = { StatusIcon(it, size = 20.dp) },
            compact = true,
            onSelected = { choice ->
                // The repository toggles a selected mark off on a repeated selection.
                if (choice != mark.list) (choice ?: mark.list)?.let(onSelectListMark)
            },
            onDismiss = { choosing = false },
        )
    }
    Row(
        modifier = modifier.widthIn(max = maxWidth),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val chooseStatus = uiText(R.string.ux_choose_status)
        ShelfActionSurface(
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .visualFocusGridItem(
                    state = effectiveFocusGridState,
                    index = effectiveFocusIndexOffset,
                    horizontal = true,
                    vertical = focusBlockKey != null,
                    blockKey = focusBlockKey,
                    blockEntryIndex = effectiveFocusIndexOffset,
                )
                .semantics { contentDescription = chooseStatus },
            primary = false,
            enabled = true,
            loading = false,
            onClick = { choosing = true },
        ) { _, focused -> StatusButtonContent(mark.list, focused) }
        DialogActionIconButton(
            icon = if (mark.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            label = uiText(UiStringKey.Favorites),
            primary = mark.isFavorite,
            onClick = onToggleFavorite,
            modifier = Modifier.visualFocusGridItem(
                state = effectiveFocusGridState,
                index = effectiveFocusIndexOffset + totalMarks - 1,
                horizontal = true,
                vertical = focusBlockKey != null,
                blockKey = focusBlockKey,
                blockEntryIndex = effectiveFocusIndexOffset,
            ).semantics { selected = mark.isFavorite },
        )
    }
}

@Composable
private fun StatusIcon(status: UserAnimeListMark?, size: Dp = 22.dp, focused: Boolean = false) {
    val visual = status?.visual()
    Icon(
        imageVector = visual?.icon ?: Icons.Default.RemoveCircleOutline,
        contentDescription = null,
        tint = if (focused) LocalContentColor.current else visual?.color ?: LocalContentColor.current,
        modifier = Modifier.size(size),
    )
}

@Composable
private fun StatusButtonContent(status: UserAnimeListMark?, focused: Boolean) {
    BoxWithConstraints(contentAlignment = Alignment.CenterStart) {
        // Keep the status visible even in the narrow poster column and at larger font scales.
        val scale = LocalDensity.current.fontScale
        val compact = maxWidth < 66.dp + 94.dp * scale
        val showArrow = maxWidth >= 52.dp + 80.dp * scale
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (compact) 6.dp else 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusIcon(status, size = if (compact) 18.dp else 22.dp, focused = focused)
            Text(
                text = status?.localizedTitle() ?: uiText(R.string.ux_no_status),
                modifier = Modifier.weight(1f).padding(start = if (compact) 4.dp else 6.dp),
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            )
            if (showArrow) Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}
