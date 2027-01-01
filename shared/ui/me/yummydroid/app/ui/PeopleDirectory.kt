package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.FriendList
import me.yummydroid.app.data.PeoplePage
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun PeopleSearchDialog(
    screen: PeopleRoute.Search,
    title: String,
    search: suspend (String, Int) -> PeoplePage,
    onDismiss: () -> Unit,
    onSelect: (CommunityUser) -> Unit,
) = PeopleDirectory(
    screen, null, search, null, onDismiss, title, onSelect,
)

@Composable
internal fun PeopleDirectory(
    screen: PeopleRoute.Directory,
    viewer: Long?,
    search: suspend (String, Int) -> PeoplePage,
    friends: (suspend (Long, FriendList) -> List<CommunityUser>)?,
    dismiss: () -> Unit,
    title: String? = null,
    onSelect: (CommunityUser) -> Unit,
) {
    val directory = screen as? PeopleRoute.Search
    val contacts = screen as? PeopleRoute.Friends
    val nickname = directory?.nickname?.trim().orEmpty()
    val idle = directory != null && nickname.isBlank()
    val request = rememberDirectoryRequest(screen, nickname, contacts?.list, idle, search, friends)
    val own = contacts != null && viewer == contacts.ownerId
    val pane = title ?: directoryTitle(directory, contacts)
    ShelfDialog(pane, dismiss, maxPanelWidth = 540.dp) {
        if (directory != null) SearchField(directory, request::refresh) {
            request.submit(directory)
        } else ContactsHeader(checkNotNull(contacts), own, request::refresh)
        DirectoryResults(screen, request, idle, own, onSelect)
    }
}

@Composable
private fun rememberDirectoryRequest(
    screen: PeopleRoute.Directory,
    nickname: String,
    group: FriendList?,
    idle: Boolean,
    search: suspend (String, Int) -> PeoplePage,
    friends: (suspend (Long, FriendList) -> List<CommunityUser>)?,
): DirectoryRequest {
    val waitingForInput = remember(screen, nickname) {
        mutableStateOf(screen is PeopleRoute.Search && screen.page == null && !idle)
    }
    val request = remember(screen, nickname, group) {
        DirectoryRequest(screen.page == null && !idle, waitingForInput)
    }
    val offset = request.pending
    LaunchedEffect(screen, nickname, group, offset, request.waitingForInput) {
        if (offset == null || idle) return@LaunchedEffect
        // Enter and the timer release the same request. Neither can restart a search already in flight.
        if (request.waitingForInput) {
            delay(350)
            request.waitingForInput = false
            return@LaunchedEffect
        }
        request.load(screen, offset, nickname, group, search, friends)
    }
    return request
}

@Composable
private fun DirectoryResults(
    screen: PeopleRoute.Directory,
    request: DirectoryRequest,
    idle: Boolean,
    own: Boolean,
    onSelect: (CommunityUser) -> Unit,
) {
    val page = screen.page
    // Keep a restored lazy list's scroll anchor intact until its first page is available.
    if (page == null) {
        when {
            idle -> ProfileListMessage(uiText(R.string.people_search_hint))
            request.pending != null -> PeopleLoading(Modifier.height(YummySizes.actionSize))
            else -> PeopleRetry(request.failure?.second, retry = request::refresh)
        }
        return
    }
    val entry = screen.selectedId ?: if (screen is PeopleRoute.Friends && !own) page.users.firstOrNull()?.id else null
    ClientList(screen.scroll, Modifier.heightIn(max = 480.dp)) {
        items(page.users, key = CommunityUser::id) { user ->
            PersonSummary(user, Modifier.navigationEntryFocus(entry == user.id)) { onSelect(user) }
        }
        item { DirectoryFooter(page, request, screen is PeopleRoute.Search) }
    }
}

private class DirectoryRequest(start: Boolean, waiting: MutableState<Boolean>) {
    var waitingForInput by waiting
    var pending by mutableStateOf(if (start) 0 else null)
    var failure by mutableStateOf<Pair<Int, Exception>?>(null)
        private set

    fun submit(directory: PeopleRoute.Search) {
        waitingForInput = false
        if (directory.page == null) refresh()
    }

    fun refresh() {
        if (pending == null) pending = 0
    }

    suspend fun load(
        screen: PeopleRoute.Directory,
        offset: Int,
        nickname: String,
        group: FriendList?,
        search: suspend (String, Int) -> PeoplePage,
        friends: (suspend (Long, FriendList) -> List<CommunityUser>)?,
    ) {
        val directory = screen as? PeopleRoute.Search
        val contacts = screen as? PeopleRoute.Friends
        failure = null
        try {
            val next = if (contacts != null) {
                PeoplePage(checkNotNull(friends)(contacts.ownerId, checkNotNull(group)), null)
            } else {
                search(nickname, offset)
            }
            currentCoroutineContext().ensureActive()
            if (directory?.nickname?.trim().orEmpty() != nickname || contacts?.list != group) return
            screen.acceptPage(offset, next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = offset to error
        }
        pending = null
    }
}

private fun PeopleRoute.Directory.acceptPage(offset: Int, next: PeoplePage) {
    if (offset == 0) {
        if (next.users.none { it.id == selectedId }) selectedId = null
        page = next
    } else {
        val previous = page?.users.orEmpty()
        val users = (previous + next.users).distinctBy { it.id }
        // The first new row replaces the focused "Show more" button.
        selectedId = users.getOrNull(previous.size)?.id
        page = next.copy(users = users)
    }
}

@Composable
private fun directoryTitle(directory: PeopleRoute.Search?, contacts: PeopleRoute.Friends?) = when {
    directory != null -> uiText(R.string.people_search)
    contacts?.name != null -> uiText(R.string.people_friends_of, contacts.name)
    else -> uiText(R.string.people_friends)
}

@Composable
private fun DirectoryFooter(page: PeoplePage, request: DirectoryRequest, searching: Boolean) {
    val failed = request.failure
    when {
        request.pending != null -> PeopleLoading(Modifier.height(YummySizes.actionSize))
        failed != null -> PeopleRetry(failed.second) { request.pending = failed.first }
        page.nextOffset != null -> CenteredListAction(
            uiText(R.string.people_more), { request.pending = page.nextOffset },
        )
        page.users.isEmpty() && searching -> ProfileListMessage(
            uiText(R.string.people_none_found), icon = Icons.Default.Search,
        )
        page.users.isEmpty() -> ProfileListMessage(uiText(R.string.people_empty), icon = Icons.Default.Groups)
    }
}

@Composable
private fun SearchField(screen: PeopleRoute.Search, refresh: () -> Unit, submit: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val enabled = screen.nickname.isNotBlank()
    val search: () -> Unit = {
        if (screen.nickname.isNotBlank()) submit()
        keyboard?.hide()
    }
    OutlinedTextField(
        colors = shelfFieldColors(),
        value = screen.nickname,
        onValueChange = {
            if (it.trim() != screen.nickname.trim()) screen.reset()
            screen.nickname = it
        },
        modifier = Modifier.fillMaxWidth().navigationEntryFocus(screen.selectedId == null)
            .navigationFocusTarget(textInput = true).submitOnEnter(submit = search),
        label = { Text(uiText(R.string.people_nickname)) },
        trailingIcon = {
            if (screen.page != null) FieldAction(Icons.Default.Refresh, uiText(R.string.ui_refresh), refresh)
            else FieldAction(Icons.Default.Search, uiText(R.string.people_find), search, enabled = enabled)
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }),
        shape = YummyRadii.actionShape,
    )
}

@Composable
private fun ContactsHeader(
    screen: PeopleRoute.Friends, own: Boolean, refresh: () -> Unit,
) {
    val name = screen.name
    if (own && name != null) {
        Text(uiText(R.string.people_friends_of, name), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        when {
            own -> Box(Modifier.weight(1f)) { FriendListSelector(screen) }
            name != null -> Text(
                uiText(R.string.people_friends_of, name), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        DialogHeaderAction(
            Icons.Default.Refresh, uiText(R.string.ui_refresh), refresh,
            Modifier.navigationEntryFocus(!own && screen.page?.users.isNullOrEmpty()),
        )
    }
}

@Composable
private fun FriendListSelector(screen: PeopleRoute.Friends) {
    var expanded by remember { mutableStateOf(false) }
    val label = uiText(screen.list.labelResource())
    val choose = uiText(R.string.people_choose_list)
    val dismiss = { expanded = false }
    val select: (FriendList) -> Unit = { group ->
        if (group != screen.list) {
            screen.reset()
            screen.list = group
        }
    }
    DialogListSelector(
        label, { expanded = true },
        Modifier.navigationEntryFocus(!expanded && screen.selectedId == null, screen.list)
            .semantics { contentDescription = choose; stateDescription = label },
    )
    if (expanded) SettingsPickerDialog(
        title = uiText(R.string.people_friends),
        options = FriendList.entries, selected = screen.list,
        optionTitle = { uiText(it.labelResource()) },
        onSelected = select, onDismiss = dismiss, compact = true,
    )
}

@Composable
private fun PersonSummary(user: CommunityUser, modifier: Modifier, onClick: () -> Unit) {
    val status = if (user.banned) " · " + uiText(R.string.people_blocked_status) else ""
    CommunitySummary(
        image = user.avatarUrl, title = user.nickname, metadata = "ID ${user.id}$status",
        preview = user.lastOnlineLabel() ?: user.about,
        avatar = true, modifier = modifier, compact = true, onClick = onClick,
    )
}
