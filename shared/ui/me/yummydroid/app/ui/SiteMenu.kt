package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

private val SiteMenuAction.icon: ImageVector
    get() = when (this) {
        SiteMenuAction.Home -> Icons.Default.Home
        SiteMenuAction.Recommendations -> Icons.Default.AutoAwesome
        SiteMenuAction.Ongoing -> Icons.Default.LiveTv
        SiteMenuAction.Announcements -> Icons.Default.Movie
        SiteMenuAction.Top -> Icons.Default.Star
        SiteMenuAction.Random -> Icons.Default.Shuffle
        SiteMenuAction.About -> Icons.AutoMirrored.Filled.OpenInNew
        SiteMenuAction.Videos -> Icons.Default.VideoLibrary
        SiteMenuAction.Users -> Icons.Default.Groups
        SiteMenuAction.News -> Icons.Default.Newspaper
        SiteMenuAction.Reviews -> Icons.Default.RateReview
        SiteMenuAction.Collections -> Icons.Default.CollectionsBookmark
    }

internal fun SiteMenuAction.labelResource() = when (this) {
    SiteMenuAction.Home -> R.string.site_menu_home
    SiteMenuAction.Recommendations -> R.string.home_recommendations
    SiteMenuAction.Ongoing -> R.string.site_menu_ongoing
    SiteMenuAction.Announcements -> R.string.ui_announcements
    SiteMenuAction.Top -> R.string.site_menu_top
    SiteMenuAction.Random -> R.string.site_menu_random
    SiteMenuAction.About -> R.string.site_menu_about
    SiteMenuAction.Videos -> R.string.site_menu_videos
    SiteMenuAction.Users -> R.string.site_menu_users
    SiteMenuAction.News -> R.string.reading_news
    SiteMenuAction.Reviews -> R.string.reading_reviews
    SiteMenuAction.Collections -> R.string.community_collections
}

@Composable
internal fun HomeShelfMenu(
    onSelect: (SiteMenuAction) -> Unit,
    dismiss: () -> Unit,
    preferred: SiteMenuAction = SiteMenuAction.entries.first(),
    scroll: ScrollState = rememberScrollState(),
    browserFailed: Boolean = false,
    refreshCatalog: (() -> Unit)? = null,
    catalogLoading: Boolean = false,
) {
    ShelfDialog(
        maxPanelWidth = 520.dp,
        onDismissRequest = dismiss,
        paneTitle = uiText(R.string.home_shortcuts),
        confirmButton = null,
        text = {
            Column(Modifier.fillMaxWidth().navigationVerticalScroll(scroll)) {
                SiteMenuContent(onSelect, preferred)
                if (browserFailed) {
                    Text(uiText(R.string.ui_could_not_open_the_site), color = MaterialTheme.colorScheme.error)
                }
                if (refreshCatalog != null) {
                    DialogMenuDivider()
                    DialogMenuRow(
                        Icons.Default.Refresh, uiText(R.string.site_menu_refresh_catalog),
                        enabled = !catalogLoading, onClick = refreshCatalog,
                    )
                }
            }
        },
    )
}

@Composable
private fun SiteMenuContent(
    onSelect: (SiteMenuAction) -> Unit,
    preferred: SiteMenuAction,
) {
    @Composable
    fun Group(community: Boolean, modifier: Modifier) {
        Column(modifier) {
            Text(
                uiText(if (community) R.string.home_community else R.string.ui_browse_catalog),
                Modifier.padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xs).semantics { heading() },
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall,
            )
            for (action in SiteMenuAction.entries) {
                if (action.community != community) continue
                DialogMenuRow(action.icon, uiText(action.labelResource()), preferred = preferred == action) { onSelect(action) }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 416.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
                Group(false, Modifier.weight(1f))
                Group(true, Modifier.weight(1f))
            }
        } else {
            Column {
                Group(false, Modifier.fillMaxWidth())
                DialogMenuDivider()
                Group(true, Modifier.fillMaxWidth())
            }
        }
    }
}
