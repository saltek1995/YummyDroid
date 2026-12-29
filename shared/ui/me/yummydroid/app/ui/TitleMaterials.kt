package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R

internal enum class TitleCommunityArea(val icon: ImageVector) {
    Trailers(Icons.Default.Movie),
    Collections(Icons.Default.CollectionsBookmark),
    Reviews(Icons.Default.RateReview),
    News(Icons.Default.Newspaper),
    Discussion(Icons.Default.Forum),
    Lists(Icons.Default.BarChart),
    Bloggers(Icons.Default.VideoLibrary),
}

private fun TitleCommunityArea.labelResource() = when (this) {
    TitleCommunityArea.Trailers -> R.string.anime_trailers
    TitleCommunityArea.Collections -> R.string.community_collections
    TitleCommunityArea.Reviews -> R.string.reading_reviews
    TitleCommunityArea.News -> R.string.reading_news
    TitleCommunityArea.Discussion -> R.string.social_discuss
    TitleCommunityArea.Lists -> R.string.anime_list_statistics
    TitleCommunityArea.Bloggers -> R.string.title_blogger_videos
}

@Composable
internal fun TitleMaterialsDialog(
    preferred: TitleCommunityArea?,
    scroll: ScrollState,
    onDismiss: () -> Unit,
    onSelect: (TitleCommunityArea) -> Unit,
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    ShelfDialog(
        paneTitle = uiText(R.string.title_community_directory),
        maxPanelWidth = 420.dp,
        confirmButton = null,
        onDismissRequest = onDismiss,
        text = {
            Column(Modifier.fillMaxWidth().navigationVerticalScroll(scroll)) {
                for (area in TitleCommunityArea.entries) {
                    DialogMenuRow(area.icon, uiText(area.labelResource()), preferred = area == preferred) {
                        onSelect(area)
                    }
                }
                footer()
            }
        },
    )
}
