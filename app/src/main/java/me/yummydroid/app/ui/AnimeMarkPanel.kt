package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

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

private val FavoriteMarkColor = Color(0xFFC94DDB)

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
            AnimeMarkIcon(Icons.Default.Favorite, uiText(UiStringKey.Favorites), FavoriteMarkColor, vertical)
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
    val shape = RoundedCornerShape(8.dp)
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
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .visualFocusGridItem(state = effectiveFocusGridState, index = effectiveFocusIndexOffset,
                    horizontal = true, vertical = focusBlockKey != null, blockKey = focusBlockKey,
                    blockEntryIndex = effectiveFocusIndexOffset)
                .background(yummyActionSurfaceColor(), shape)
                .dpadClickable(shape) { choosing = true }.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(mark.list?.localizedTitle() ?: uiText(R.string.ux_no_status), Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ExpandMore, uiText(R.string.ux_choose_status))
        }
        Box(Modifier.size(48.dp).background(yummyActionSurfaceColor(), shape)) {
            AnimeMarkSegment(
                icon = Icons.Default.Favorite, title = uiText(UiStringKey.Favorites), color = FavoriteMarkColor,
                selected = mark.isFavorite, onClick = onToggleFavorite, index = totalMarks - 1, total = totalMarks,
                focusIndex = effectiveFocusIndexOffset + totalMarks - 1, focusGridState = effectiveFocusGridState,
                focusBlockKey = focusBlockKey, focusBlockEntryIndex = effectiveFocusIndexOffset,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun AnimeMarkSegment(
    icon: ImageVector,
    title: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int = -1,
    total: Int = 0,
    focusIndex: Int = index,
    focusGridState: VisualFocusGridState? = null,
    focusBlockKey: Any? = null,
    focusBlockEntryIndex: Int = focusIndex,
) {
    val shape = RoundedCornerShape(6.dp)
    val focusModifier = if (focusGridState != null && index in 0 until total && focusIndex >= 0) {
        Modifier.visualFocusGridItem(
            state = focusGridState,
            index = focusIndex,
            horizontal = true,
            vertical = focusBlockKey != null,
            blockKey = focusBlockKey,
            blockEntryIndex = focusBlockEntryIndex,
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .then(focusModifier)
            .semantics { this.selected = selected }
            .background(if (selected) color else Color.Transparent)
            .dpadClickable(shape, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (selected) Color.White else color,
            modifier = Modifier.size(23.dp),
        )
    }
}

@Composable
internal fun MarkDivider() {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(1.dp)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
    )
}
