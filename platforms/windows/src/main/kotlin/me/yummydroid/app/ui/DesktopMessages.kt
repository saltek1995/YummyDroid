package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.getPublicProfile
import me.yummydroid.app.data.searchPeople

@Composable
internal fun DesktopChatPage(
    api: YummyAnimeApi,
    token: String,
    viewerId: Long,
    page: ClientAccountPage.Chat,
    navigation: ClientAccountNavigation,
    visible: Boolean,
    onRead: () -> Unit,
    dismiss: () -> Unit,
) {
    val session = remember(api, token, viewerId) {
        if (token.isBlank() || viewerId <= 0) null else MessageSession(api, viewerId, token)
    }
    ClientChatPage(
        page, navigation, session, visible,
        canPoll = { LocalWindowInfo.current.isWindowFocused },
        onRead = { onRead() },
        loadName = { id -> withContext(Dispatchers.IO) { api.getPublicProfile(id).nickname } },
        search = { nickname, offset -> withContext(Dispatchers.IO) { api.searchPeople(nickname, offset) } },
        dismiss = dismiss,
    )
}
