package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.ReadingOrder
import me.yummydroid.app.data.ReadingSummary
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.getNewsPage
import me.yummydroid.app.data.searchPeople
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal data class CommunityBatch<T>(val rows: List<T>, val nextOffset: Int?)

internal class CommunityFeed<T>(
    val id: (T) -> Long,
    initial: List<T> = emptyList(),
    val scroll: LazyListState = LazyListState(),
    private val page: suspend (Int) -> CommunityBatch<T>,
) {
    var rows by mutableStateOf(initial)
        private set
    var nextOffset by mutableStateOf<Int?>(0)
        private set
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
        private set

    // A duplicate or entirely filtered page can have a valid continuation. Never spin on it.
    var manualLoad by mutableStateOf(false)
        private set

    fun upsert(row: T) {
        val index = rows.indexOfFirst { id(it) == id(row) }
        rows = if (index < 0) rows + row else rows.toMutableList().apply { set(index, row) }
    }

    suspend fun load() {
        val offset = nextOffset ?: return
        try {
            val batch = withContext(Dispatchers.IO) { page(offset) }
            // Replace an abbreviated POST result with the full comment without moving it.
            val merged = rows.associateByTo(linkedMapOf(), id)
            batch.rows.filter { id(it) > 0 }.associateByTo(merged, id)
            val grew = merged.size > rows.size
            rows = merged.values.toList()
            // Server offsets count hidden and duplicate rows, too.
            nextOffset = batch.nextOffset?.takeIf { it > offset }
            manualLoad = !grew && nextOffset != null
            failed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }
}

internal fun YummyAnimeApi.communityPeople(nickname: String) = CommunityFeed(CommunityUser::id) { offset ->
    val page = searchPeople(nickname, offset)
    CommunityBatch(page.users, page.nextOffset)
}

internal fun YummyAnimeApi.communityNews(
    animeId: Long? = null, ownerId: Long? = null, order: ReadingOrder = ReadingOrder.Newest, category: String? = null,
) = CommunityFeed(ReadingSummary::id) { offset ->
    val page = getNewsPage(offset, animeId, ownerId, order, category)
    CommunityBatch(page.entries, page.nextOffset)
}

@Composable
internal fun CommunitySummary(
    image: String,
    title: String,
    metadata: String,
    modifier: Modifier = Modifier,
    preview: String = "",
    avatar: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val body: @Composable RowScope.() -> Unit = {
        CommunityImage(image, avatar, compact)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (metadata.isNotBlank()) CommunityCaption(metadata)
            if (compact && preview.isNotBlank()) CommunityCaption(preview)
            else if (preview.isNotBlank()) {
                Text(preview, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (!compact) DialogContentRow(modifier, onClick, body)
    else Row(
        modifier = modifier.dpadClickable(YummyRadii.actionShape, onClick).padding(YummySpacing.sm).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        content = body,
    )
}

@Composable
private fun CommunityImage(image: String, avatar: Boolean, compact: Boolean) {
    val size = if (compact) 44.dp else 54.dp
    val imageBounds = Modifier.size(size, if (avatar) size else 76.dp)
    if (image.isNotBlank()) {
        val radius = if (compact) 8.dp else if (avatar) 27.dp else YummyRadii.small
        PosterImage(image, null, imageBounds, cornerRadius = radius)
    } else if (compact && avatar) {
        Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = imageBounds)
    }
}

@Composable
internal fun CommunityCaption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
