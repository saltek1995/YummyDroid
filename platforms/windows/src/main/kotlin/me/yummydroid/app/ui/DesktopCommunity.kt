package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import kotlin.enums.enumEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.*
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal suspend fun YummyAnimeApi.publicCollection(id: Long): AnimeCollectionSummary =
    getCollection(id).also { check(it.id == id && it.isPublic != false) }

internal inline fun <reified T : Enum<T>> T.stepCommunityTab(direction: Int, select: (T) -> Unit): Boolean {
    if (direction != -1 && direction != 1) return false
    val next = enumEntries<T>().getOrNull(ordinal + direction) ?: return false
    select(next)
    return true
}

// Keep the centered dialog still across loading, short and scrolling pages.
// The parent constrains this preferred height to the space left below the tabs.
internal fun Modifier.desktopTabViewport(): Modifier = fillMaxWidth().height(CommunityDialogHeight)

internal fun Modifier.communityTabEdge(onStep: ((Int) -> Boolean)?): Modifier =
    if (onStep == null) this else tabEdge(onStep = onStep)

internal fun Modifier.communityTabPlaceholder(enabled: Boolean): Modifier =
    if (enabled) fillMaxWidth().focusRing(YummyRadii.actionShape).focusable().padding(YummySpacing.sm) else this

internal typealias DesktopCommunityState = ClientCollectionsState

@Composable
internal fun DesktopCommunity(
    api: YummyAnimeApi,
    animeId: Long?,
    token: String?,
    onAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
    viewerId: Long? = null,
    onUser: ((Long) -> Unit)? = null,
    browser: DesktopCommunityState? = null,
) {
    key(api, animeId, token, viewerId, browser) {
        if (animeId != null) {
            AnimeDiscussion(api, animeId, token?.takeIf { it.isNotBlank() }, viewerId, onUser, onDismiss)
        } else {
            val state = browser ?: remember { DesktopCommunityState() }
            var member by remember { mutableStateOf<Long?>(null) }
            val owner = member
            if (owner != null) DesktopDialog(uiText(R.string.ui_profile), { member = null }) { ProfileDetails(api, owner) }
            else ClientCollections(
                state, desktopCollectionSource(api, token, viewerId), onAnime, onDismiss,
                onOwner = onUser ?: { member = it },
            )
        }
    }
}

internal fun caption(vararg parts: String) = parts.filter { it.isNotBlank() }.joinToString(" · ")

@Composable
internal fun Modifier.desktopPageInset() = padding(horizontal = shelfHorizontalPadding(currentWindowSizeDp().width))

@Composable
internal fun DesktopListHeader(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm), content = content)
}

@Composable
internal fun <T> CommunityTabs(
    values: List<T>, current: T, label: (T) -> String,
    modifier: Modifier = Modifier, motion: TabMotion? = null, focusCurrent: Boolean = false,
    onStep: ((Int) -> Boolean)? = null, compact: Boolean = false, onSelect: (T) -> Unit,
) {
    val index = values.indexOf(current)
    val indicator = motion ?: rememberTabMotion(index, values.size)
    val focus = remember(values) { List(values.size) { FocusRequester() } }
    // Local sort strips have no page to slide. They still use the same keyboard,
    // drag and indicator as the main sections, without moving the parent page.
    val step: (Int) -> Boolean = onStep ?: { direction ->
        val target = index + direction
        if (target in values.indices) onSelect(values[target])
        target in values.indices
    }
    val tabs = Modifier.tabSwipe(motion = indicator, onStep = step).tabEdge { direction ->
        if (!step(direction)) return@tabEdge false
        focus.getOrNull(index + direction)?.requestFocus()
        true
    }
    Row(modifier.then(tabs).then(if (compact) Modifier else Modifier.fillMaxWidth()),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        values.forEachIndexed { slot, value ->
            val active = current == value
            val tabModifier = (if (compact) Modifier else Modifier.weight(1f))
                .then(if (focusCurrent && active) Modifier.navigationEntryFocus(true) else Modifier)
                .focusRequester(focus[slot])
            CatalogListTab(
                label(value), active, { onSelect(value) }, tabModifier, indicator, slot,
                compact = !compact && values.size > 2,
            )
        }
    }
}

@Composable
internal fun <T> CommunityList(
    feed: CommunityFeed<T>, empty: String, modifier: Modifier = Modifier, row: @Composable (T) -> Unit,
) {
    if (feed.loading) LaunchedEffect(feed) { feed.load() }
    ClientList(feed.scroll, modifier) {
        items(feed.rows, key = { feed.id(it) }) { row(it) }
        item {
            when {
                feed.loading -> LoadingIndicator()
                feed.failed -> RetryCommunityLoad { feed.loading = true }
                feed.nextOffset != null -> DialogActionButton(uiText(R.string.people_more), { feed.loading = true }, Modifier.fillMaxWidth())
                feed.rows.isEmpty() -> Text(empty)
            }
        }
    }
}

@Composable
internal fun RetryCommunityLoad(retry: () -> Unit) {
    DialogMenuRow(
        Icons.Default.Refresh,
        uiText(R.string.ui_retry),
        subtitle = uiText(R.string.desktop_community_load_failed),
        onClick = retry,
    )
}

@Composable
internal fun <T : Any> CommunityDetails(
    load: suspend () -> T,
    footer: (@Composable (T) -> Unit)? = null,
    cached: MutableState<T?> = remember { mutableStateOf(null) },
    content: LazyListScope.(T) -> Unit,
) {
    var data by cached
    var loading by remember { mutableStateOf(data == null) }
    if (loading) LaunchedEffect(Unit) {
        try {
            data = withContext(Dispatchers.IO) { load() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            data = null
        }
        loading = false
    }
    val result = data
    val article = LocalArticleScroll.current as? LazyListState
    val viewport = if (article == null) Modifier.desktopTabViewport()
        else Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 620.dp)
    Column(viewport, verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        when {
            loading -> LoadingIndicator()
            result == null -> RetryCommunityLoad { loading = true }
            else -> {
                val scroll = article ?: remember { LazyListState() }
                ClientList(scroll, Modifier.weight(1f, fill = article == null).padding(top = YummySpacing.sm)) {
                    content(result)
                }
                footer?.invoke(result)
            }
        }
    }
}

@Composable
internal fun ProfileDetails(api: YummyAnimeApi, id: Long) {
    CommunityDetails({ api.getPublicProfile(id) }) { user ->
        item { PeopleProfileContent(user) }
    }
}
