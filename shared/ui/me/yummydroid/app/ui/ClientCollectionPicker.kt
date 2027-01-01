package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ColumnScope.ClientCollectionPicker(
    state: ClientCollectionListState, title: String, onCreate: (() -> Unit)?,
) {
    Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
    val query = state.query
    val feed = state.feed
    val matches = remember(feed?.rows, query) { feed?.rows.orEmpty().matchingCollections(query) }
    Row(
        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        OutlinedTextField(
            query, state::search, Modifier.weight(1f).navigationFocusTarget(textInput = true), singleLine = true,
            colors = shelfFieldColors(),
            shape = YummyRadii.actionShape,
            label = { Text(uiText(R.string.collection_pages_filter), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) FieldAction(Icons.Default.Close, uiText(R.string.list_tools_clear_search), { state.search("") })
            },
        )
        if (onCreate != null) {
            // Match the space reserved for the input's floating label.
            DialogActionButton(uiText(R.string.collection_pages_create), onCreate, Modifier.padding(top = YummySpacing.sm), primary = true, compact = true)
        }
    }
    if (feed == null) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingIndicator() }
        return
    }
    val returnId = remember(state) { state.lastOpened }
    val entry = remember(state) { FocusRequester() }
    LaunchedEffect(state, returnId) {
        val index = matches.indexOfFirst { it.id == returnId }
        if (index < 0) return@LaunchedEffect
        withFrameNanos { }
        if (state.pickerScroll.layoutInfo.visibleItemsInfo.none { it.key == returnId }) state.pickerScroll.scrollToItem(index)
        repeat(4) {
            withFrameNanos { }
            if (runCatching { entry.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    CollectionCount(feed, query, matches.size)
    LazyColumn(
        Modifier.fillMaxWidth().weight(1f, fill = false), state = state.pickerScroll,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        items(matches, key = AnimeCollectionSummary::id) { item ->
            val modifier = if (item.id == returnId) Modifier.focusRequester(entry) else Modifier
            CollectionPickerRow(item, state.countFor(item), modifier) { state.open(item.id) }
        }
        item { CollectionFooter(feed, query, matches.isEmpty()) }
    }
}

@Composable
private fun CollectionPickerRow(item: AnimeCollectionSummary, count: Int?, modifier: Modifier, onClick: () -> Unit) {
    DialogContentRow(modifier, onClick) {
        if (item.posterUrl.isNotBlank()) {
            PosterImage(item.posterUrl, null, Modifier.size(54.dp, 76.dp), cornerRadius = YummyRadii.small)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
            Text(
                item.title.ifBlank { uiText(R.string.collection_untitled) }, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            CollectionPickerDetails(item, count)
            if (item.description.isNotBlank()) {
                Text(item.description, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun CollectionPickerDetails(item: AnimeCollectionSummary, count: Int?) {
    val hasDetails = count != null || item.ownerName.isNotBlank()
    if (item.isPublic != false && !hasDetails) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        if (item.isPublic == false) PrivateCollectionLabel(hasDetails)
        if (count != null) CommunityCaption(uiText(R.string.collection_size, count))
        if (item.ownerName.isNotBlank()) {
            Text(
                if (count == null) item.ownerName else "· ${item.ownerName}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PrivateCollectionLabel(hasDetails: Boolean) {
    Icon(Icons.Default.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
    CommunityCaption(uiText(R.string.collection_private))
    if (hasDetails) VerticalDivider(Modifier.padding(horizontal = YummySpacing.xs).height(12.dp))
}
