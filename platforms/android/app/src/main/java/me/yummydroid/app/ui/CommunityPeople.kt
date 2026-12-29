package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.friendship
import me.yummydroid.app.data.getFriends
import me.yummydroid.app.data.getPublicProfile
import me.yummydroid.app.data.getUserWatchStats
import me.yummydroid.app.data.publicTitleLists
import me.yummydroid.app.data.searchPeople
import me.yummydroid.app.data.updateFriendship

@Composable
internal fun CommunityPeople(
    repository: YummyAnimeRepository,
    viewerId: Long?,
    initialUserId: Long?,
    friends: Boolean,
    onDismiss: () -> Unit,
) {
    val initial = remember(repository, viewerId, initialUserId, friends) {
        ClientAccountPage.Person(initialUserId, directory = initialUserId == null && !friends)
    }
    AndroidCommunityVisit(repository, viewerId, initial, onDismiss)
}

@Composable
internal fun AndroidPersonPage(
    repository: YummyAnimeRepository,
    viewerId: Long?,
    page: ClientAccountPage.Person,
    navigation: ClientAccountNavigation,
    dismiss: () -> Unit,
) {
    val source = remember(repository, viewerId) {
        PeopleSource(
            viewer = viewerId,
            search = repository::searchPeople,
            friends = { owner, group -> repository.getFriends(owner, viewerId, group) },
            profile = repository::getPublicProfile,
            stats = { owner, group -> repository.getUserWatchStats(owner, viewerId, group) },
            friendship = repository::friendship,
            updateFriendship = repository::updateFriendship,
        )
    }
    val lists = if (LocalCatalogNavigation.current != null) {
        remember(repository, viewerId) { repository.publicTitleLists(viewerId) }
    } else null
    ClientPersonPage(page, source, lists, LocalOpenCommunityAnime.current, navigation, dismiss)
}
