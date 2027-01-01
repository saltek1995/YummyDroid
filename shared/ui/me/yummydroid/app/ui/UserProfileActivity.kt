package me.yummydroid.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.runtime.Composable
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser

internal class UserWorkActions(
    val collections: (() -> Unit)?,
    val reviews: () -> Unit,
    val posts: () -> Unit,
)

@Composable
internal fun UserProfileActivity(
    user: CommunityUser,
    ownPage: Boolean,
    onMessage: (() -> Unit)?,
    onFriends: () -> Unit,
    onStats: () -> Unit,
    work: UserWorkActions,
    preferLists: Boolean = false,
    lists: @Composable () -> Unit = {},
    additionalActions: @Composable () -> Unit,
) {
    ProfileMenuGrid(ProfileMenuLayout.UserActions) {
        val contact = onMessage?.takeIf { !ownPage && !user.banned }
        if (contact != null) {
            DialogMenuRow(Icons.Default.Forum, uiText(R.string.people_message), preferred = !preferLists,
                onClick = contact)
        }
        if (!ownPage) {
            DialogMenuRow(Icons.Default.Groups, uiText(R.string.people_friends), preferred = contact == null && !preferLists,
                onClick = onFriends)
        }
        DialogMenuRow(Icons.Default.Insights, uiText(R.string.people_stats), preferred = ownPage && !preferLists,
            onClick = onStats)
        lists()
        UserWorkRows(work, ownPage)
        additionalActions()
    }
    UserActivityCharts(user)
}

@Composable
private fun UserWorkRows(work: UserWorkActions, ownPage: Boolean) {
    if (!ownPage && work.collections != null) {
        DialogMenuRow(Icons.Default.CollectionsBookmark, uiText(R.string.community_collections),
            onClick = work.collections)
    }
    DialogMenuRow(Icons.Default.RateReview,
        uiText(if (ownPage) R.string.profile_my_reviews else R.string.reading_reviews),
        onClick = work.reviews)
    DialogMenuRow(Icons.Default.Newspaper,
        uiText(if (ownPage) R.string.profile_my_posts else R.string.profile_posts),
        onClick = work.posts)
}
