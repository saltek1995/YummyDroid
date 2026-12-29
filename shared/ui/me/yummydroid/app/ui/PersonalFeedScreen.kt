package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import java.util.Locale
import me.yummydroid.app.FeedSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PersonalFeedStore
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.PersonalFeedSource
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun PersonalFeedScreen(
    session: PersonalFeedSession,
    source: PersonalFeedSource,
    storage: PersonalFeedStore,
    locale: Locale,
    cachedSchedule: List<ScheduleAnime>?,
    history: LoadState<List<Anime>>,
    progress: Map<Long, PlaybackProgress>,
    loadHistory: (Boolean) -> Unit,
    onOpenAnime: (Long) -> Unit,
    onOpenCollection: (AnimeCollectionSummary) -> Unit,
    onOpenSection: (FeedSection) -> Unit,
) {
    val viewer = source.viewer
    var preferences by remember(storage, viewer) { mutableStateOf(storage.load(viewer)) }
    val grid = session.grid
    val visible = preferences.visible
    val content = personalFeedContent(session, source, cachedSchedule, history, progress, loadHistory)
    // Keep the grid anchored while refreshing an already visible section.
    LaunchedEffect(session, content) {
        content.forEach { (section, page) -> if (page is LoadState.Ready) session.retained[section] = page.data }
    }
    val date = remember(locale) { DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm", locale) }
    fun cardsFor(section: FeedSection) = content[section]?.readyDataOrNull() ?: session.retained[section].orEmpty()
    val restore = session.opened?.takeIf { (section, id) -> cardsFor(section).any { it.id == id } }
    with(session) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val layout = adaptiveGrid(maxWidth)
            val density = LocalDensity.current
            val posterWidth = layout.posterWidthPx()
            ShelfScrollViewport(Modifier.fillMaxSize()) { insets ->
                // A heading behind the controls must not start a request for an unseen section.
                LaunchedEffect(grid, visible, insets, density) {
                    val top = with(density) { insets.calculateTopPadding().roundToPx() }
                    val bottom = with(density) { insets.calculateBottomPadding().roundToPx() }
                    snapshotFlow {
                        val info = grid.layoutInfo
                        info.visibleItemsInfo.mapNotNull { item ->
                            val section = item.key as? FeedSection ?: return@mapNotNull null
                            section.takeIf {
                                item.offset.y < info.viewportEndOffset - bottom &&
                                    item.offset.y + item.size.height > info.viewportStartOffset + top
                            }
                        }
                    }.collect { rows -> requested = requested + rows.filter { it in visible } }
                }
                ClientGridLayout(
                    state = grid,
                    grid = layout,
                    // Posters carry the normal row gap below them. A heading sits directly above its cards.
                    rowGap = 0.dp,
                    padding = insets.shelfGridPadding(layout.padding, top = 0.dp,
                        bottom = BrowseFocusedCardBottomGap - BrowseGridVerticalGap),
                ) {
                    for (section in visible) {
                        val page = content[section]
                        item(key = section, span = { GridItemSpan(maxLineSpan) }) {
                            FeedHeading(
                                section, page, viewer == null, restore = openedSection == section,
                                onOpen = {
                                    opened = null
                                    openedSection = section
                                    onOpenSection(section)
                                },
                                onRetry = session::refresh,
                            )
                        }
                        items(cardsFor(section), key = { "$section:${it.id}" }) { card ->
                            FeedItem(
                                card, counts, date, posterWidth,
                                modifier = Modifier.padding(bottom = BrowseGridVerticalGap)
                                    .navigationEntryFocus(restore?.first == section && restore.second == card.id),
                                onClick = {
                                    openedSection = null
                                    opened = section to card.id
                                    when (card) {
                                        is FeedCard.Title -> onOpenAnime(card.id)
                                        is FeedCard.Collection -> onOpenCollection(card.summary)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    if (session.editing) PersonalFeedEditor(
        preferences,
        onApply = {
            if (preferences.visible != it.visible) {
                session.opened = null
                session.openedSection = null
                session.requested = emptySet()
                session.retained.clear()
                grid.requestScrollToItem(0)
            }
            storage.save(viewer, it)
            preferences = it
            session.editing = false
        },
        onDismiss = { session.editing = false },
    )
}

@Composable
private fun FeedHeading(
    section: FeedSection,
    page: LoadState<List<FeedCard>>?,
    guest: Boolean,
    restore: Boolean,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
) {
    Column {
        val signIn = section == FeedSection.Library && guest
        val interaction = remember { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        val pressed by interaction.collectIsPressedAsState()
        val colors = MaterialTheme.colorScheme
        val highlight = hovered || pressed
        Row(
            Modifier.fillMaxWidth().navigationEntryFocus(restore).focusRing(YummyRadii.actionShape)
                .clickable(interactionSource = interaction, indication = null, onClick = onOpen)
                .semantics(mergeDescendants = true) { heading() }
                .heightIn(min = ToolbarTarget).padding(vertical = YummySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    section.feedTitle(), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                )
                if (signIn) Text(
                    uiText(R.string.personal_feed_sign_in), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            val ink = if (highlight) colors.onPrimary else colors.primary
            Row(
                Modifier.background(if (highlight) colors.primary else colors.primary.copy(alpha = 0.12f), YummyRadii.pillShape)
                    .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(uiText(if (signIn) R.string.saved_accounts_sign_in else R.string.ui_all),
                    color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), tint = ink)
            }
        }
        if (!signIn) when (page) {
            null, LoadState.Loading -> Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            is LoadState.Error -> DialogMenuRow(
                Icons.Default.Refresh, uiText(R.string.ui_retry),
                subtitle = uiText(R.string.personal_feed_failed), onClick = onRetry,
            )
            is LoadState.Ready -> if (page.data.isEmpty()) {
                Text(
                    section.emptyFeedText(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FeedSection.emptyFeedText(): String = uiText(when (this) {
    FeedSection.Latest, FeedSection.Collections -> R.string.ui_nothing_found
    FeedSection.Recommendations -> R.string.home_recommendations_empty
    FeedSection.Upcoming -> R.string.ui_no_upcoming_releases_yet
    FeedSection.Schedule -> R.string.ui_schedule_is_empty
    FeedSection.Library -> R.string.library_empty
    FeedSection.History -> R.string.ui_history_is_empty
})

@Composable
private fun FeedItem(
    card: FeedCard,
    counts: Map<Long, Int>,
    date: DateTimeFormatter,
    posterWidthPx: Int,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    when (card) {
        is FeedCard.Title -> {
            val meta = card.airing?.let {
                val time = it.time.format(date)
                if (it.number == null) time else uiText(R.string.ux_history_position, it.number.toString(), time)
            } ?: card.progress?.let {
                val position = formatPlaybackTime(it.positionMs)
                if (it.episode.isBlank()) position else uiText(R.string.ux_history_position, it.episode, position)
            }
            AnimeCard(
                card.anime, onClick, modifier, meta,
                posterWidthPx = posterWidthPx,
            )
        }
        is FeedCard.Collection -> {
            val item = card.summary
            CatalogCollectionCard(item, counts[item.id] ?: item.animeCount, posterWidthPx, modifier, onClick)
        }
    }
}
