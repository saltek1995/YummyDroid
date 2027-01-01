package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.data.profileDisplayKey
import me.yummydroid.app.data.profilePlayerTitle
import me.yummydroid.app.data.profileVoiceTitle
import me.yummydroid.app.ui.theme.YummySpacing

internal enum class SubscriptionTrack { All, Dub, Subtitles }

private val SubscriptionTrack.label
    get() = when (this) {
        SubscriptionTrack.All -> R.string.ui_all
        SubscriptionTrack.Dub -> R.string.ui_voice
        SubscriptionTrack.Subtitles -> R.string.ui_subtitles
    }

internal fun VideoSubscription.profileSubscriptionMetaText(): String =
    listOf(profileVoiceTitle, profilePlayerTitle).filter(String::isNotBlank).joinToString(" • ")

internal fun List<VideoSubscription>.profileSubscriptionsForManagement(): List<VideoSubscription> =
    distinctBy(VideoSubscription::profileDisplayKey)
        .sortedWith(compareBy<VideoSubscription> { it.title.lowercase() }.thenBy { it.profileVoiceTitle.lowercase() })

private fun String.subscriptionSearchText() = lowercase().replace('ё', 'е')

internal fun List<VideoSubscription>.subscriptionGroups(
    query: String,
    track: SubscriptionTrack,
): List<List<VideoSubscription>> {
    val terms = query.subscriptionSearchText().split(' ').filter(String::isNotBlank)
    return filter { row ->
        val voice = row.matchingVoiceKey
        val matches = when (track) {
            SubscriptionTrack.All -> true
            SubscriptionTrack.Dub -> voice.isNotBlank() && !voice.startsWith("subtitles:")
            SubscriptionTrack.Subtitles -> voice.startsWith("subtitles:")
        }
        val text = "${row.title} ${row.profileSubscriptionMetaText()}".subscriptionSearchText()
        matches && terms.all(text::contains)
    }.profileSubscriptionsForManagement().groupBy(VideoSubscription::animeId).values.toList()
}

internal class SubscriptionBrowser {
    private val grids = SubscriptionTrack.entries.associateWith { LazyGridState() }
    val scroll get() = grids.getValue(track)
    var track by mutableStateOf(SubscriptionTrack.All)
    var lastOpenedAnime: Long? = null
    val searchField = ListSearch {
        lastOpenedAnime = null
        grids.values.forEach { it.requestScrollToItem(0) }
    }

    companion object {
        val Saver = listSaver<SubscriptionBrowser, Any>(
            save = { browser ->
                buildList {
                    add(browser.track.name)
                    add(browser.searchField.query)
                    add(browser.searchField.visible)
                    add(browser.lastOpenedAnime ?: 0L)
                    for (grid in browser.grids.values) {
                        add(grid.firstVisibleItemIndex)
                        add(grid.firstVisibleItemScrollOffset)
                    }
                }
            },
            restore = { values ->
                val saved = values.iterator()
                SubscriptionBrowser().apply {
                    track = SubscriptionTrack.valueOf(saved.next() as String)
                    searchField.search(saved.next() as String)
                    if (saved.next() as Boolean && !searchField.visible) searchField.toggle()
                    lastOpenedAnime = (saved.next() as Long).takeIf { it > 0L }
                    for (grid in grids.values) grid.requestScrollToItem(saved.next() as Int, saved.next() as Int)
                }
            },
        )
    }
}

@Composable
internal fun SubscriptionsScreen(
    browser: SubscriptionBrowser,
    pageWidth: Dp,
    state: SubscriptionInboxState,
    busy: Boolean = state.busy,
    feedback: String? = state.error,
    onOpenAnime: (Long) -> Unit,
    onUnsubscribe: (VideoSubscription) -> Unit,
    onRefresh: () -> Unit,
) {
    val rows = state.rows
    val track = browser.track
    val query = browser.searchField.query
    val groups = remember(rows, query, track) { rows.orEmpty().subscriptionGroups(query, track) }
    val titles = remember(groups) { groups.map { it.first().profileAnimeCardData("") } }
    val scroll = browser.scroll
    val motion = rememberTabMotion(index = track.ordinal, count = SubscriptionTrack.entries.size)
    val gridTabs = remember(browser, query) { GridTabFocus() }
    val gridTab = remember(gridTabs, track) { GridTabPage(gridTabs, track.ordinal) }
    val inset = Modifier.padding(horizontal = shelfHorizontalPadding(pageWidth))
    var pending by remember { mutableStateOf<VideoSubscription?>(null) }
    var removing by remember(track, query) { mutableStateOf<Pair<VideoSubscription, Int>?>(null) }
    val restored = remember(browser, query, track) { browser.lastOpenedAnime }
    val focusId = subscriptionFocus(rows, titles, restored, removing)
    val focus = rememberShelfGridFocus(scroll, titles, focusId, gridTab)
    val navigation = SubscriptionNavigation(
        browser, track, scroll, motion, gridTab,
        tabs = remember { SubscriptionTrack.entries.map { FocusRequester() } },
        search = remember { FocusRequester() },
        hasDialog = { pending != null },
    )
    ShelfOverlay(Modifier.fillMaxSize().cancelGridTabEntryOnInput(gridTabs), header = {
        navigation.Header(rows, groups.isNotEmpty(), focusId, busy, feedback, inset, onRefresh)
    }) {
        if (rows == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (feedback == null || busy) LoadingIndicator()
                else DialogActionButton(uiText(R.string.ui_retry), onRefresh, Modifier.navigationEntryFocus(true))
            }
        } else if (rows.isNotEmpty()) {
            navigation.Results(groups, titles, focus, busy, inset, onOpenAnime) { pending = it }
        }
    }
    val row = pending
    if (row != null) ConfirmActionDialog(
        title = uiText(R.string.ux_unsubscribe),
        message = uiText(R.string.ux_unsubscribe_body, row.title.ifBlank { uiText(R.string.reading_anime_id, row.animeId) }, row.trackLabel()),
        confirmText = uiText(R.string.ux_unsubscribe),
        dismiss = { pending = null },
        confirm = {
            removing = row to groups.indexOfFirst { row in it }
            onUnsubscribe(row)
        },
    )
}

// Capture the displayed track and scroll state together. A rapid second
// gesture still steps from the latest selection on the browser.
private class SubscriptionNavigation(
    val browser: SubscriptionBrowser, val track: SubscriptionTrack, val scroll: LazyGridState,
    val motion: TabMotion, val gridTab: GridTabPage,
    val tabs: List<FocusRequester>, val search: FocusRequester,
    private val hasDialog: () -> Boolean,
) {
    val above = if (browser.searchField.visible) search else tabs[track.ordinal]

    fun choose(next: SubscriptionTrack) {
        browser.lastOpenedAnime = null
        browser.track = next
        // A second gesture or tap can arrive before recomposition observes the first one.
        motion.select(next.ordinal)
    }

    fun step(direction: Int): Boolean {
        if (hasDialog()) return false
        val next = SubscriptionTrack.entries.getOrNull(browser.track.ordinal + direction) ?: return false
        choose(next)
        return true
    }
}

private fun subscriptionFocus(
    rows: List<VideoSubscription>?, titles: List<Anime>, restored: Long?, removing: Pair<VideoSubscription, Int>?,
): Long? {
    // Move the remote only after the data source confirms that the selected track is gone.
    val removedIndex = removing?.takeIf { (row, _) -> rows != null && row !in rows }?.second
    return if (removedIndex == null) restored?.takeIf { id -> titles.any { it.id == id } }
        else titles.getOrNull(removedIndex.coerceAtMost(titles.lastIndex))?.id
}

@Composable
private fun SubscriptionNavigation.Header(
    rows: List<VideoSubscription>?, hasResults: Boolean, focusId: Long?, busy: Boolean,
    feedback: String?, modifier: Modifier, onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        if (rows != null) ListTools(
            browser.searchField.takeIf { rows.isNotEmpty() },
            uiText(R.string.subscriptions_search), uiText(R.string.subscriptions_search_hint), modifier,
            fieldModifier = Modifier.focusRequester(search).navigationFocusTarget(textInput = true)
                .downToGridResults(hasResults),
            start = {
                if (rows.isEmpty()) Text(uiText(R.string.ui_no_subscriptions))
                else SubscriptionTabs(track, tabs, motion, ::step, ::choose)
            },
            end = {
                if (busy) LoadingIndicator()
                else CatalogListAction(
                    Icons.Default.Refresh, uiText(R.string.ui_refresh), {
                        browser.lastOpenedAnime = null
                        onRefresh()
                    },
                    Modifier.navigationEntryFocus(focusId == null && !browser.searchField.visible),
                )
            },
        )
        if (feedback != null) Text(
            feedback, modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SubscriptionNavigation.Results(
    groups: List<List<VideoSubscription>>, titles: List<Anime>, focus: ShelfGridFocus,
    busy: Boolean, modifier: Modifier, onOpenAnime: (Long) -> Unit, onRemove: (VideoSubscription) -> Unit,
) {
    Box(Modifier.fillMaxSize().tabSwipe(motion = motion, onStep = ::step).tabPage(motion)) {
        if (groups.isEmpty()) Text(
            uiText(R.string.subscriptions_no_results),
            modifier.tabEdge(onStep = ::step).navigationEntryFocus(gridTab.entry != null).focusable(),
        ) else ShelfGrid(scroll, Modifier.fillMaxSize()) { grid, posterWidth ->
            itemsIndexed(groups, key = { _, group -> group.first().animeId }) { index, group ->
                val title = titles[index]
                SubscriptionGroup(
                    title = title,
                    group = group,
                    posterWidth = posterWidth,
                    enabled = !busy,
                    modifier = Modifier.tabEdge(
                        left = index % grid.columns == 0,
                        right = (index + 1) % grid.columns == 0 || index == groups.lastIndex,
                        onStep = { delta ->
                            gridTab.step(scroll, index, delta, ::step)
                            true
                        },
                    ),
                    requester = focus.requester(index),
                    above = if (index >= grid.columns) null else above,
                    onAnime = {
                        browser.lastOpenedAnime = title.id
                        onOpenAnime(title.id)
                    },
                    onRemove = onRemove,
                )
            }
        }
    }
}

@Composable
private fun SubscriptionTabs(
    track: SubscriptionTrack,
    focus: List<FocusRequester>,
    motion: TabMotion,
    step: (Int) -> Boolean,
    choose: (SubscriptionTrack) -> Unit,
) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).tabSwipe(motion = motion, onStep = step)
            .tabEdge { direction ->
                if (!step(direction)) return@tabEdge false
                focus[motion.index].requestFocusSafely()
                true
            },
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        for (tab in SubscriptionTrack.entries) CatalogListTab(
            uiText(tab.label), track == tab, { choose(tab) },
            Modifier.focusRequester(focus[tab.ordinal]), motion, tab.ordinal, compact = true,
        )
    }
}

@Composable
private fun VideoSubscription.trackLabel() =
    profileSubscriptionMetaText().ifBlank { uiText(R.string.voice_subscriptions_player, playerId) }

@Composable
private fun SubscriptionGroup(
    title: Anime,
    group: List<VideoSubscription>,
    posterWidth: Int,
    enabled: Boolean,
    modifier: Modifier,
    requester: FocusRequester,
    above: FocusRequester?,
    onAnime: () -> Unit,
    onRemove: (VideoSubscription) -> Unit,
) {
    val first = group.first()
    val single = group.size == 1
    val action = remember { FocusRequester() }
    val unsubscribe = uiText(R.string.ux_unsubscribe)
    val poster = if (title.title.isBlank()) title.copy(title = uiText(R.string.reading_anime_id, first.animeId)) else title
    Column(modifier, verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
        AnimeCard(
            anime = poster,
            posterWidthPx = posterWidth,
            metaText = if (single) first.trackLabel() else null,
            modifier = Modifier.focusRequester(requester)
                .focusProperties {
                    if (enabled) down = action
                    if (above != null) up = above
                },
            onClick = onAnime,
        )
        val firstAction = Modifier.focusRequester(action).focusProperties { up = requester }
        if (single) {
            DialogActionButton(
                unsubscribe, { onRemove(first) },
                Modifier.fillMaxWidth().then(firstAction),
                enabled = enabled, compact = true,
            )
        } else for (row in group) key(row.profileDisplayKey) {
            val label = row.trackLabel()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DialogActionIconButton(
                    Icons.Default.NotificationsOff, "$unsubscribe · $label", { onRemove(row) },
                    if (row === first) firstAction else Modifier,
                    enabled = enabled,
                )
            }
        }
    }
}
