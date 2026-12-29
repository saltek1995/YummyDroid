package me.yummydroid.app.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.PublicTitleLists
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.friendship
import me.yummydroid.app.data.getFriends
import me.yummydroid.app.data.getPublicProfile
import me.yummydroid.app.data.getUserWatchStats
import me.yummydroid.app.data.searchPeople
import me.yummydroid.app.data.updateFriendship

internal typealias DesktopPeopleNavigation = PeopleNavigation

@Composable
internal fun DesktopPersonPage(
    api: YummyAnimeApi,
    token: String?,
    viewerId: Long?,
    page: ClientAccountPage.Person,
    navigation: ClientAccountNavigation,
    openAnime: (Long) -> Unit,
    dismiss: () -> Unit,
) = key(api, viewerId, token) {
    val viewer = viewerId?.takeIf { it > 0 && !token.isNullOrBlank() }
    val session = token.takeIf { viewer != null }
    val source = remember {
        PeopleSource(
            viewer = viewer,
            search = { nickname, offset -> withContext(Dispatchers.IO) { api.searchPeople(nickname, offset) } },
            friends = { owner, group -> withContext(Dispatchers.IO) { api.getFriends(owner, viewer, group, session) } },
            profile = { withContext(Dispatchers.IO) { api.getPublicProfile(it) } },
            stats = { owner, group -> withContext(Dispatchers.IO) { api.getUserWatchStats(owner, group, session) } },
            friendship = { profile, id -> withContext(Dispatchers.IO) { api.friendship(profile, id, checkNotNull(session)) } },
            updateFriendship = { profile, id, add ->
                withContext(Dispatchers.IO) { api.updateFriendship(profile, id, add, checkNotNull(session)) }
            },
        )
    }
    val lists = remember { PublicTitleLists(api, session) }
    ClientPersonPage(page, source, lists, openAnime, navigation, dismiss)
}

@Composable
internal fun DesktopUserTitles(
    api: YummyAnimeApi, token: String?, viewerId: Long?, page: PeopleRoute.Titles, onAnime: (Long) -> Unit,
) = key(api, viewerId, token, page) {
    val session = token.takeIf { viewerId != null && viewerId > 0 && !it.isNullOrBlank() }
    PeopleLibrary(remember { PublicTitleLists(api, session) }, onAnime) { grid ->
            VerticalScrollbar(
                rememberScrollbarAdapter(grid), Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                style = desktopScrollbarStyle(),
            )
    }.Titles(page)
}
