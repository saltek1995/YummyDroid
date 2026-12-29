package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Movie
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.FriendList
import me.yummydroid.app.data.PeoplePage
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.data.WatchStatGroup
import me.yummydroid.app.ui.theme.YummySpacing

internal class PeopleSource(
    val viewer: Long?,
    val search: suspend (String, Int) -> PeoplePage,
    val friends: suspend (Long, FriendList) -> List<CommunityUser>,
    val profile: suspend (Long) -> CommunityUser,
    val stats: suspend (Long, WatchStatGroup) -> List<UserWatchStat>?,
    val friendship: suspend (Long, Long) -> FriendList?,
    val updateFriendship: suspend (Long, Long, Boolean) -> Unit,
) {
    // Retained directories must never present the previous session's private lists.
    val sessionKey = Any()
}

@Composable
internal fun PeopleDialog(
    source: PeopleSource,
    navigation: PeopleNavigation,
    onDismiss: () -> Unit,
    onMessage: (CommunityUser) -> Unit,
    work: @Composable (Long, Boolean) -> UserWorkActions,
    library: PeopleLibrary? = null,
) {
    val current = navigation.page
    // A nested statistics modal leaves the originating profile, its scroll and focus in place.
    val page = navigation.profileBelowStats ?: current
    val back = { navigation.back(onDismiss) }
    val parent = back.takeIf { page === current && navigation.hasParent }
    key(source, page) {
        if (page is PeopleRoute.Friends) page.bind(source.sessionKey, source.viewer)
        when (page) {
            is PeopleRoute.Directory -> PeopleDirectory(
                page, source.viewer, source.search, source.friends, parent, back,
            ) { navigation.open(PeopleRoute.Profile(it.id)) }
            is PeopleRoute.Profile -> ShelfDialog(
                maxPanelWidth = 520.dp,
                onDismissRequest = back,
                scrollBody = true,
                confirmButton = null,
                paneTitle = uiText(R.string.ui_profile_eb0b9b),
                text = {
                    PeopleResult({ source.profile(page.id) }, parent) { user ->
                        PublicProfile(source, user, parent, navigation, onMessage, work, library != null)
                    }
                },
            )
            is PeopleRoute.Stats -> Unit // Render the statistics modal after its optional parent.
            is PeopleRoute.Lists -> ShelfDialog(uiText(R.string.people_anime_lists), back) {
                checkNotNull(library).Lists(page.id, source.viewer, navigation, parent)
            }
        }
    }
    if (current is PeopleRoute.Stats) key(source, current) {
        PeopleStats(current.id, source.stats, back)
    }
}

@Composable
private fun PublicProfile(
    source: PeopleSource,
    user: CommunityUser,
    parent: (() -> Unit)?,
    navigation: PeopleNavigation,
    onMessage: (CommunityUser) -> Unit,
    work: @Composable (Long, Boolean) -> UserWorkActions,
    hasLists: Boolean,
) {
    val viewer = source.viewer
    val ownPage = viewer == user.id
    val preferLists = hasLists && (navigation.page as? PeopleRoute.Profile)?.preferLists == true
    PeopleProfileContent(user, parent) {
        UserProfileActivity(
            user, ownPage,
            onMessage = viewer?.let { { onMessage(user) } },
            onFriends = { navigation.open(PeopleRoute.Friends(user.id, user.nickname)) },
            onStats = { navigation.open(PeopleRoute.Stats(user.id)) },
            work = work(user.id, ownPage),
            preferLists = preferLists,
            lists = {
                if (hasLists) DialogMenuRow(Icons.Default.Movie, uiText(R.string.people_anime_lists), preferred = preferLists) {
                    navigation.open(PeopleRoute.Lists(user.id))
                }
            },
        ) {
            if (viewer != null && !ownPage) {
                FriendshipActions(
                    user, load = { source.friendship(viewer, user.id) },
                    update = { add ->
                        source.updateFriendship(viewer, user.id, add)
                        navigation.invalidateFriends()
                    },
                )
            }
        }
    }
}

// Linked previews can display the profile without a nested account navigation stack.
@Composable
internal fun PeopleProfileContent(
    user: CommunityUser, parent: (() -> Unit)? = null, activity: (@Composable () -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
        if (activity != null) {
            PeopleRow(parent, focusBack = false) {
                ProfileIdentity(user.id, user.nickname, user.avatarUrl, lastOnline = user.lastOnlineLabel())
            }
            if (user.banned) Text(uiText(R.string.ui_the_account_is_blocked_on_the_site), color = MaterialTheme.colorScheme.error)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
                if (user.avatarUrl.isNotBlank()) PosterImage(user.avatarUrl, null, Modifier.size(72.dp), cornerRadius = 36.dp)
                Column {
                    Text(user.nickname, style = MaterialTheme.typography.titleLarge)
                    val status = if (user.banned) " · " + uiText(R.string.people_blocked_status) else ""
                    CommunityCaption("ID ${user.id}$status")
                }
            }
        }
        user.profileStatistics().Rows { label, value -> CommunityCaption("$label · $value") }
        if (activity != null) activity() else UserActivityCharts(user)
        if (user.about.isNotBlank()) ProfileProperty(uiText(R.string.people_about), user.about)
        if (activity == null) user.lastOnlineLabel()?.let { CommunityCaption(it) }
    }
}

@Composable
internal fun PeopleRow(
    back: (() -> Unit)?,
    focusBack: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        if (back != null) DialogHeaderAction(
            Icons.AutoMirrored.Filled.ArrowBack, uiText(R.string.ui_back), back, Modifier.navigationEntryFocus(focusBack),
        )
        content()
    }
}

@Composable
internal fun <T> PeopleResult(
    load: suspend () -> T, back: (() -> Unit)? = null, content: @Composable (T) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    val current = rememberPeopleResult(attempt, load)
    when {
        current == null -> PeopleRow(back) { PeopleLoading() }
        current.isFailure -> PeopleRow(back) { PeopleRetry(current.exceptionOrNull()) { attempt++ } }
        else -> content(current.getOrThrow())
    }
}

@Composable
internal fun <T> rememberPeopleResult(attempt: Int, load: suspend () -> T): Result<T>? {
    var result by remember(attempt) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(attempt) {
        result = try {
            Result.success(load())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    return result
}

@Composable
internal fun PeopleLoading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        LoadingIndicator()
    }
}

@Composable
internal fun PeopleRetry(error: Throwable? = null, retry: () -> Unit) {
    val code = (error as? ApiHttpException)?.statusCode
    if (code == 401 || code == 403) Text(uiText(R.string.people_section_unavailable))
    else ProfileListRetry(uiText(R.string.people_load_failed), retry)
}
