package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeCollectionSummary

// A collection shares presentation with a title, never its ratings, watch history or id space.
@Composable
internal fun CatalogCollectionCard(
    item: AnimeCollectionSummary,
    count: Int?,
    posterWidthPx: Int?,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val keyboardFocus = focused && showsKeyboardFocus()
    val active = hovered || keyboardFocus
    val cover = item.posterUrl.ifBlank { item.animes.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl.orEmpty() }
    Box(modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
        .catalogCardFrame(keyboardFocus)) {
        CatalogPoster(item.id, cover, posterWidthPx)
        Column(Modifier.fillMaxSize()) {
            CollectionStats(item, Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp))
            CatalogPosterCaption(
                item.title.ifBlank { uiText(R.string.collection_untitled) },
                item.ownerName, active, Modifier.fillMaxWidth().weight(1f),
                count?.let { uiText(R.string.collection_size, it) },
            )
        }
    }
}

@Composable
private fun CollectionStats(item: AnimeCollectionSummary, modifier: Modifier) {
    val likes = item.likes?.takeIf { it > 0 }
    if (likes == null && item.views <= 0 && item.isPublic != false) return
    FlowRow(
        modifier.background(Color(0xDA111217), RoundedCornerShape(8.dp)).padding(horizontal = 5.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (item.isPublic == false) Icon(Icons.Default.Lock, uiText(R.string.collection_private), Modifier.size(14.dp), Color(0xFFFFC465))
        if (likes != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(Icons.Default.ThumbUp, uiText(R.string.collection_likes), Modifier.size(14.dp), Color(0xFFFFC465))
            Text(localizedViews(likes), color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.views > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(Icons.Default.Visibility, uiText(R.string.ui_sort_views), Modifier.size(14.dp), Color.White)
            Text(localizedViews(item.views), color = Color.White, fontSize = 11.sp,
                lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
