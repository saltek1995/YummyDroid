package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getPublicProfile
import me.yummydroid.app.data.messages
import me.yummydroid.app.data.searchPeople

@Composable
internal fun CommunityMessages(
    repository: YummyAnimeRepository,
    profileId: Long,
    recipientId: Long?,
    recipientName: String,
    onDismiss: () -> Unit,
) {
    val initial = remember(repository, profileId, recipientId, recipientName) {
        ClientAccountPage.Chat(recipientId, recipientName)
    }
    AndroidCommunityVisit(repository, profileId, initial, onDismiss)
}

@Composable
internal fun AndroidChatPage(
    repository: YummyAnimeRepository,
    viewerId: Long,
    page: ClientAccountPage.Chat,
    navigation: ClientAccountNavigation,
    visible: Boolean,
    dismiss: () -> Unit,
) {
    val community = LocalCommunity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    ClientChatPage(
        page = page,
        navigation = navigation,
        session = remember(repository, viewerId) { viewerId.takeIf { it > 0 }?.let(repository::messages) },
        visible = visible,
        loadName = { repository.getPublicProfile(it).nickname },
        search = repository::searchPeople,
        canPoll = {
            val state by lifecycle.currentStateAsState()
            state.isAtLeast(Lifecycle.State.RESUMED)
        },
        onRead = { count -> community?.onMessagesRead?.invoke(viewerId, count) },
        dismiss = dismiss,
    )
}
