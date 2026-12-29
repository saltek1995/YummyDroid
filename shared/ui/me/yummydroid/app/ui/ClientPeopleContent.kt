package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.PeoplePage
import me.yummydroid.app.data.PublicTitleLists

@Composable
internal fun ClientPersonPage(
    page: ClientAccountPage.Person,
    source: PeopleSource,
    lists: PublicTitleLists?,
    openAnime: ((Long) -> Unit)?,
    navigation: ClientAccountNavigation,
    dismiss: () -> Unit,
) {
    // Keep an existing page's loaded directories when the saveable host reattaches.
    val routes = rememberSaveable(page, source.viewer, saver = Saver<PeopleNavigation, Any>(
        save = { with(PeopleNavigation.PathSaver) { save(it) } },
        restore = { page.routes(source.viewer, PeopleNavigation.PathSaver.restore(it)) },
    )) { page.routes(source.viewer) }
    val current = routes.page
    SideEffect { page.currentUser = (current as? PeopleRoute.Profile)?.id }
    PeopleDialog(
        source, routes, dismiss,
        onMessage = { navigation.chat(it.id, it.nickname, source.viewer) },
        work = { owner, own ->
            UserWorkActions(
                collections = if (own || openAnime == null) null else ({ navigation.userWork(owner, UserWork.Collections) }),
                reviews = { navigation.userWork(owner, UserWork.Reviews) },
                posts = { navigation.userWork(owner, UserWork.News) },
            )
        },
        library = if (lists != null && openAnime != null) {
            PeopleLibrary(lists, openAnime, navigation::openTitles, navigation::openLibrary)
        } else null,
    )
}

@Composable
internal fun ClientChatPage(
    page: ClientAccountPage.Chat,
    navigation: ClientAccountNavigation,
    session: MessageSession?,
    visible: Boolean,
    canPoll: @Composable () -> Boolean,
    onRead: (Int) -> Unit,
    loadName: suspend (Long) -> String,
    search: suspend (String, Int) -> PeoplePage,
    dismiss: () -> Unit,
) {
    ChatScreen(
        session = session,
        initialUserId = page.id,
        initialName = page.name,
        visible = visible,
        canPoll = canPoll,
        onRead = onRead,
        onUser = navigation::person,
        onPeerChanged = { page.currentPeer = it },
        loadName = loadName,
        search = search,
        onDismiss = dismiss,
    )
}
