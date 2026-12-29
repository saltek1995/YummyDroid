package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeListStatistics
import me.yummydroid.app.data.AnimeTrailer
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun TitleTrailersDialog(
    animeId: Long,
    load: suspend (Long) -> List<AnimeTrailer>,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    TitleMaterialDialog(
        animeId, load, onDismiss,
        width = 540.dp,
        title = uiText(R.string.anime_trailers),
        error = uiText(R.string.trailers_load_error),
        empty = uiText(R.string.trailers_empty),
        isEmpty = { it.isEmpty() },
        scrollBody = false,
    ) { TrailerList(it, onOpen) }
}

@Composable
internal fun TitleListStatisticsDialog(
    animeId: Long,
    load: suspend (Long) -> AnimeListStatistics,
    onDismiss: () -> Unit,
) {
    TitleMaterialDialog(
        animeId, load, onDismiss,
        width = 440.dp,
        title = uiText(R.string.anime_list_statistics),
        error = uiText(R.string.anime_list_statistics_error),
        empty = uiText(R.string.anime_list_statistics_empty),
        isEmpty = AnimeListStatistics::isEmpty,
        scrollBody = true,
    ) { ListStatisticsChart(it) }
}

@Composable
private fun <T : Any> TitleMaterialDialog(
    animeId: Long,
    load: suspend (Long) -> T,
    onDismiss: () -> Unit,
    width: Dp,
    title: String,
    error: String,
    empty: String,
    isEmpty: (T) -> Boolean,
    scrollBody: Boolean,
    content: @Composable (T) -> Unit,
) = key(animeId, load) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(attempt) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(attempt) {
        result = try {
            Result.success(load(animeId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    val response = result
    val data = response?.getOrNull()
    ShelfDialog(
        maxPanelWidth = width,
        onDismissRequest = onDismiss,
        paneTitle = title,
        scrollBody = scrollBody && data != null,
        confirmButton = null,
        text = {
            val pane = Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize)
            when {
                response == null -> Box(pane, contentAlignment = Alignment.Center) { LoadingIndicator() }
                data == null -> Column(
                    pane,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.md, Alignment.CenterVertically),
                ) {
                    Text(
                        error,
                        Modifier.weight(1f, fill = false).fillMaxWidth().navigationVerticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    DialogActionButton(
                        uiText(R.string.ui_retry), { attempt++ }, Modifier.navigationEntryFocus(true), primary = true,
                    )
                }
                isEmpty(data) -> Box(pane, contentAlignment = Alignment.Center) {
                    Text(empty, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> content(data)
            }
        },
    )
}

@Composable
private fun TrailerList(trailers: List<AnimeTrailer>, onOpen: (String) -> Unit) {
    val list = rememberLazyListState()
    val entry = remember { list.firstVisibleItemIndex }
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    LazyColumn(
        state = list,
        modifier = Modifier.navigationScrollRegion(list).fillMaxWidth().heightIn(max = 460.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(trailers, key = { _, trailer -> trailer.watchUrl }) { index, trailer ->
            Row(
                modifier = Modifier.navigationEntryFocus(index == entry)
                    .fillMaxWidth().background(colors.surface, shape)
                    .dpadClickable(shape) { onOpen(trailer.watchUrl) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = colors.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val number = trailer.number.ifBlank { (index + 1).toString() }
                    val title = if (number.toIntOrNull() != null) uiText(R.string.trailer_number, number) else number
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(trailer.service, trailer.dubbing).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp), colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ListStatisticsChart(statistics: AnimeListStatistics) {
    val rows = buildList {
        statistics.statuses.forEach { (mark, count) -> add(UserWatchStat(mark.localizedTitle(), count)) }
        statistics.favorites?.let { add(UserWatchStat(uiText(R.string.ui_favorites), it)) }
        statistics.subscriptions?.let { add(UserWatchStat(uiText(R.string.ui_subscriptions), it)) }
    }
    val maximum = rows.maxOf { it.value }
    Column {
        rows.forEachIndexed { index, row ->
            if (index > 0 && index == statistics.statuses.size) HorizontalDivider()
            WatchStatRow(row, maximum, modifier = Modifier.navigationEntryFocus(index == 0))
        }
    }
}
