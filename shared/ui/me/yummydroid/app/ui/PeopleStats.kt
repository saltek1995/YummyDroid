package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.data.WatchStatGroup
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun PeopleStats(
    ownerId: Long,
    load: suspend (Long, WatchStatGroup) -> List<UserWatchStat>?,
    onDismiss: () -> Unit,
) {
    var group by remember { mutableStateOf(WatchStatGroup.Genres) }
    val motion = rememberTabMotion(index = group.ordinal, count = WatchStatGroup.entries.size)
    var attempt by remember { mutableIntStateOf(0) }
    val list = key(group) { rememberLazyListState() }
    val pages = remember(ownerId) {
        mutableStateMapOf<WatchStatGroup, Result<List<UserWatchStat>?>>()
    }
    var enterRows by remember { mutableStateOf(false) }
    fun select(option: WatchStatGroup, fromRows: Boolean) {
        enterRows = fromRows
        group = option
    }
    fun stepTab(step: Int): Boolean {
        val next = WatchStatGroup.entries.getOrNull(group.ordinal + step) ?: return false
        select(next, fromRows = true)
        return true
    }
    val selectedGroup = group
    val result = pages[selectedGroup] ?: key(ownerId, selectedGroup) {
        rememberPeopleResult(attempt) {
            load(ownerId, selectedGroup).also {
                pages[selectedGroup] = Result.success(it)
            }
        }
    }
    val rows = result?.getOrNull()
    val focusRows = enterRows && !rows.isNullOrEmpty()
    @Composable
    fun Tab(option: WatchStatGroup, modifier: Modifier) {
        val active = option == group
        CatalogListTab(
            text = uiText(option.labelResource()),
            selected = active,
            onClick = { select(option, fromRows = false) },
            modifier = modifier.navigationEntryFocus(active && !focusRows)
                .tabEdge { delta ->
                    val next = WatchStatGroup.entries.getOrNull(option.ordinal + delta) ?: return@tabEdge false
                    select(next, fromRows = false)
                    true
                },
            motion = motion,
            index = option.ordinal,
            compact = true,
            wrapLabel = true,
        )
    }
    @Composable
    fun Tabs() {
        Column(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs),
        ) {
            WatchStatGroup.entries.chunked(2).forEach { pair ->
                Row(
                    Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                ) {
                    pair.forEach { Tab(it, Modifier.weight(1f).fillMaxHeight()) }
                }
            }
        }
    }
    val heading = uiText(R.string.people_stats)
    ShelfDialog(
        maxPanelWidth = 540.dp,
        paneTitle = heading,
        onDismissRequest = onDismiss,
        confirmButton = null,
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).tabSwipe(motion = motion, onStep = ::stepTab),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                PeopleSectionHeader(heading, onDismiss)
                // In a low window the controls and results need to share the same scroll range.
                val scrollTabs = currentWindowSizeDp().height < 300.dp * LocalDensity.current.fontScale
                if (!scrollTabs) Tabs()
                Box(Modifier.fillMaxWidth().weight(1f, fill = false).tabPage(motion)) {
                    key(selectedGroup) {
                        LazyColumn(
                            state = list,
                            modifier = Modifier.fillMaxWidth().navigationScrollRegion(list),
                            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
                        ) {
                            if (scrollTabs) item { Tabs() }
                            when {
                                result == null -> item { PeopleLoading() }
                                result.isFailure -> item {
                                    Box(Modifier.tabEdge(onStep = ::stepTab)) {
                                        PeopleRetry(result.exceptionOrNull()) { attempt++ }
                                    }
                                }
                                rows == null -> item { Text(uiText(R.string.people_stats_unavailable), Modifier.fillMaxWidth()) }
                                rows.isEmpty() -> item { Text(uiText(R.string.people_stats_empty), Modifier.fillMaxWidth()) }
                                else -> {
                                    val maximum = rows.maxOf { it.value }
                                    itemsIndexed(rows) { index, row ->
                                        val rowFocus = Modifier.navigationEntryFocus(focusRows && index == 0, group)
                                            .tabEdge(onStep = ::stepTab)
                                        WatchStatRow(
                                            row, maximum, modifier = rowFocus,
                                            showTime = selectedGroup.isDuration,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
