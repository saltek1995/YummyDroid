package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

internal fun visualGridPageSize(columns: Int, rows: Int): Int {
    val safeColumns = columns.coerceAtLeast(1).toLong()
    val safeRows = rows.coerceAtLeast(1).toLong()
    return (safeColumns * safeRows)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
}

internal fun visualGridPageCount(total: Int, pageSize: Int): Int {
    if (total <= 0) return 1
    val safePageSize = pageSize.coerceAtLeast(1)
    return ((total - 1) / safePageSize + 1).coerceAtLeast(1)
}

internal fun visualGridPageStart(page: Int, pageSize: Int, total: Int): Int {
    if (total <= 0) return 0
    val safePageSize = pageSize.coerceAtLeast(1)
    val lastPage = visualGridPageCount(total, safePageSize) - 1
    return page.coerceIn(0, lastPage) * safePageSize
}

internal fun episodePageControlFocusSlot(
    preferredSlot: Int,
    targetPage: Int,
    pageCount: Int,
): Int? {
    if (targetPage !in 0 until pageCount) return null
    if (preferredSlot == EpisodePreviousPageFocusSlot && targetPage > 0) return preferredSlot
    if (preferredSlot == EpisodeNextPageFocusSlot && targetPage < pageCount - 1) return preferredSlot
    return when {
        targetPage > 0 -> EpisodePreviousPageFocusSlot
        targetPage < pageCount - 1 -> EpisodeNextPageFocusSlot
        else -> null
    }
}

// VideoPickerGridLayout
internal val EpisodeGridHorizontalPadding = YummySpacing.lg
internal val EpisodeGridGap = YummySpacing.sm
internal val EpisodeCardDefaultHeight = 58.dp
internal val EpisodeCardCompactHeight = 56.dp

private val EpisodeCardMinWidth = 148.dp
private const val EpisodeGridCollapsedRows = 4
private const val EpisodeGridMaxColumns = 5
// Keep these slots adjacent and in visual order for horizontal D-pad navigation.
internal const val EpisodePreviousPageFocusSlot = EpisodeGridMaxColumns * EpisodeGridCollapsedRows
internal const val EpisodeJumpFocusSlot = EpisodePreviousPageFocusSlot + 1
internal const val EpisodeNextPageFocusSlot = EpisodeJumpFocusSlot + 1
internal const val EpisodeGridFocusCapacity = EpisodeNextPageFocusSlot + 1

internal data class EpisodeGridLayout(
    val columns: Int,
    val compactCards: Boolean,
    val cardHeight: Dp,
    val pageSize: Int,
    val pageCount: Int,
    val normalizedPage: Int,
    val pageStart: Int,
    val pageEnd: Int,
) {
    val activeColumns: Int get() = balancedEpisodeColumns(pageEnd - pageStart, columns)
    val pageContentHeight: Dp get() = heightFor(pageEnd - pageStart)

    fun heightFor(count: Int): Dp {
        val rows = ((count + columns - 1) / columns).coerceAtLeast(1)
        return cardHeight * rows + EpisodeGridGap * (rows - 1)
    }

    fun itemCount(page: Int, total: Int): Int {
        val start = visualGridPageStart(page, pageSize, total)
        return (total - start).coerceIn(0, pageSize)
    }
}
@Composable
internal fun episodeTextScale(): Float =
    androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)

internal fun episodeCardHeight(compact: Boolean, fontScale: Float): Dp =
    (if (compact) EpisodeCardCompactHeight else EpisodeCardDefaultHeight) + 38.dp * (fontScale - 1f)

internal fun episodeLayoutAtAnchor(
    width: Dp,
    itemCount: Int,
    anchor: Int,
    fontScale: Float,
    columns: Int = episodeGridColumns(width, EpisodeCardMinWidth * fontScale),
): EpisodeGridLayout {
    val pageSize = visualGridPageSize(columns, EpisodeGridCollapsedRows)
    return episodeGridLayout(width, itemCount, anchor / pageSize, fontScale, columns)
}

internal fun episodeGridLayout(
    width: Dp,
    itemCount: Int,
    requestedPage: Int,
    fontScale: Float = 1f,
    capacity: Int = episodeGridColumns(width, EpisodeCardMinWidth * fontScale),
): EpisodeGridLayout {
    // Keep page boundaries stable. Only the arrangement within a short page changes.
    val columns = if (itemCount <= capacity * EpisodeGridCollapsedRows) {
        balancedEpisodeColumns(itemCount, capacity)
    } else capacity
    val estimatedCardWidth = (width - EpisodeGridGap * (columns - 1).coerceAtLeast(0).toFloat()) /
        columns.toFloat()
    val compactCards = estimatedCardWidth < 190.dp
    val cardHeight = episodeCardHeight(compactCards, fontScale)
    val pageSize = visualGridPageSize(columns, EpisodeGridCollapsedRows)
    val pageCount = visualGridPageCount(itemCount, pageSize)
    val normalizedPage = requestedPage.coerceIn(0, pageCount - 1)
    val pageStart = visualGridPageStart(normalizedPage, pageSize, itemCount)
    val pageEnd = (pageStart + pageSize).coerceAtMost(itemCount)

    return EpisodeGridLayout(
        columns = columns,
        compactCards = compactCards,
        cardHeight = cardHeight,
        pageSize = pageSize,
        pageCount = pageCount,
        normalizedPage = normalizedPage,
        pageStart = pageStart,
        pageEnd = pageEnd,
    )
}

internal fun balancedEpisodeColumns(count: Int, capacity: Int): Int {
    if (count == 0) return capacity
    val rows = (count + capacity - 1) / capacity
    return (count + rows - 1) / rows
}

internal fun episodeGridColumns(width: Dp, minWidth: Dp = EpisodeCardMinWidth): Int {
    val columns = ((width.value + EpisodeGridGap.value) / (minWidth.value + EpisodeGridGap.value))
        .toInt()
    return columns.coerceIn(1, EpisodeGridMaxColumns)
}

@Composable
internal fun EpisodeGridRows(
    page: Int,
    displayVideos: List<VideoVariant>,
    layout: EpisodeGridLayout,
    card: @Composable (VideoVariant, Int, Modifier) -> Unit,
) {
    val pageStart = visualGridPageStart(page, layout.pageSize, displayVideos.size)
    val pageEnd = (pageStart + layout.pageSize).coerceAtMost(displayVideos.size)
    val pageVideos = displayVideos.subList(pageStart, pageEnd)
    val columns = balancedEpisodeColumns(pageVideos.size, layout.columns)
    val pageRows = remember(pageVideos, columns) { pageVideos.chunked(columns) }
    val activePage = page == layout.normalizedPage

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusProperties { canFocus = activePage }
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(EpisodeGridGap),
    ) {
        pageRows.forEachIndexed { rowIndex, rowVideos ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(EpisodeGridGap),
            ) {
                rowVideos.forEachIndexed { columnIndex, video ->
                    val localIndex = rowIndex * columns + columnIndex
                    key("episode-grid:$page:$rowIndex:$columnIndex:${video.id}:${video.groupKey}:${video.episode}") {
                        card(video, localIndex, Modifier.weight(1f))
                    }
                }
                repeat(columns - rowVideos.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
        // Every page has the same measured height, including during a swipe.
        // Measure each vacant row separately for the same pixel rounding as the cards.
        if (layout.pageCount > 1) {
            repeat(EpisodeGridCollapsedRows - pageRows.size) {
                Spacer(Modifier.height(layout.cardHeight))
            }
        }
    }
}

@Composable
internal fun ColumnScope.EpisodePagerControls(
    layout: EpisodeGridLayout,
    videos: List<VideoVariant>,
    onJump: () -> Unit,
    focusModifier: (Int) -> Modifier,
    onPageSelected: (page: Int, focusSlot: Int?) -> Unit,
) {
    val page = layout.normalizedPage
    val pageCount = layout.pageCount
    val total = videos.size
    val numbers = remember(videos, layout.pageStart, layout.pageEnd) {
        videos.episodePageNumbers(layout.pageStart, layout.pageEnd)
    }
    val sequential = remember(videos) {
        videos.indices.all { videos.episodeKeyAt(it) == (it + 1).toString() }
    }
    val jumpLabel = uiText(R.string.ux_jump_episode)
    val ofLabel = uiText(R.string.ui_of)
    Row(
        modifier = Modifier.align(Alignment.CenterHorizontally)
            .background(MaterialTheme.colorScheme.secondaryContainer, YummyRadii.actionShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodePagerControlButton(
            enabled = page > 0,
            text = uiText(R.string.ui_previous),
            focusSlot = EpisodePreviousPageFocusSlot,
            targetPage = page - 1,
            pageCount = pageCount,
            focusModifier = focusModifier,
            onPageSelected = onPageSelected,
        )
        val divider = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
        // Size the control using the total, not the changing range string.
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val rangeWidth = (152.dp + 16.dp * (total.toString().length - 3).coerceAtLeast(0)) * scale
        VerticalDivider(Modifier.height(20.dp), color = divider)
        ShelfActionSurface(
            modifier = Modifier.weight(1f, fill = false)
                .width(rangeWidth)
                .heightIn(min = YummySizes.actionSize)
                .then(focusModifier(EpisodeJumpFocusSlot))
                .semantics {
                    role = Role.Button
                    contentDescription = jumpLabel
                },
            primary = false,
            enabled = true,
            loading = false,
            onClick = onJump,
        ) { _, focused ->
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (sequential) "$numbers $ofLabel $total" else numbers,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    autoSize = TextAutoSize.StepBased(10.sp, MaterialTheme.typography.labelLarge.fontSize),
                    maxLines = 2,
                )
                Icon(
                    Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp),
                    tint = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                )
            }
        }
        VerticalDivider(Modifier.height(20.dp), color = divider)
        EpisodePagerControlButton(
            enabled = page < pageCount - 1,
            text = uiText(R.string.ui_next_6ff11d),
            focusSlot = EpisodeNextPageFocusSlot,
            targetPage = page + 1,
            pageCount = pageCount,
            focusModifier = focusModifier,
            onPageSelected = onPageSelected,
        )
    }
}

@Composable
private fun EpisodePagerControlButton(
    enabled: Boolean,
    text: String,
    focusSlot: Int,
    targetPage: Int,
    pageCount: Int,
    focusModifier: (Int) -> Modifier,
    onPageSelected: (page: Int, focusSlot: Int?) -> Unit,
) {
    DialogActionIconButton(
        enabled = enabled,
        icon = if (focusSlot == EpisodePreviousPageFocusSlot) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
        label = text,
        onClick = {
            onPageSelected(
                targetPage,
                episodePageControlFocusSlot(
                    preferredSlot = focusSlot,
                    targetPage = targetPage,
                    pageCount = pageCount,
                ),
            )
        },
        modifier = if (enabled) focusModifier(focusSlot) else Modifier,
    )
}
