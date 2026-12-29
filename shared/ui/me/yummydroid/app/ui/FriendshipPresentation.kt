package me.yummydroid.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.FriendList

internal fun FriendList.labelResource() = when (this) {
    FriendList.Friends -> R.string.people_friends
    FriendList.Requests -> R.string.people_requests
    FriendList.SentRequests -> R.string.people_sent_requests
    FriendList.Followers -> R.string.people_followers
    FriendList.Following -> R.string.people_following
}

// Android uses resource IDs, desktop generates strings from the same resources.
internal data class FriendActions<T>(val add: T?, val remove: T?, val status: T?)

internal fun friendActions(status: FriendList?, banned: Boolean) = when (status) {
    null -> FriendActions(R.string.people_add, null, null)
    FriendList.Friends -> FriendActions(null, R.string.people_remove, R.string.people_already_friends)
    FriendList.Requests -> FriendActions(R.string.people_accept, R.string.people_decline, R.string.people_incoming)
    FriendList.SentRequests -> FriendActions(null, R.string.people_cancel_request, R.string.people_outgoing)
    FriendList.Followers -> FriendActions(R.string.people_add, null, R.string.people_follows_you)
    FriendList.Following -> FriendActions(null, R.string.people_unfollow, R.string.people_you_follow)
}.let { if (banned) it.copy(add = null) else it }

@Composable
internal fun FriendshipActions(
    user: CommunityUser,
    load: suspend () -> FriendList?,
    update: suspend (add: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    fun submit(add: Boolean) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                update(add)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                saving = false
            }
            // Re-read even after a lost response. Retrying a write could undo a later change.
            revision++
        }
    }
    if (failed) Text(uiText(R.string.people_update_failed), color = MaterialTheme.colorScheme.error)
    key(revision) {
        PeopleResult(load) { status ->
            val actions = friendActions(status, user.banned)
            val relation = actions.status?.let { uiText(it) }
            actions.add?.let { add ->
                DialogMenuRow(Icons.Default.PersonAdd, uiText(add), subtitle = relation, loading = saving) {
                    submit(true)
                }
            }
            if (actions.remove != null && status != null) {
                val label = uiText(actions.remove)
                var confirming by remember { mutableStateOf(false) }
                DialogMenuRow(
                    Icons.Default.PersonRemove, label,
                    subtitle = relation.takeIf { actions.add == null }, loading = saving,
                ) { confirming = true }
                if (confirming) ConfirmFriendshipChange(user.nickname, status, label, { confirming = false }) {
                    submit(false)
                }
            }
            if (actions.add == null && actions.remove == null && relation != null) {
                Text(relation, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ConfirmFriendshipChange(
    nickname: String, status: FriendList, label: String, dismiss: () -> Unit, confirm: () -> Unit,
) {
    val message = when (status) {
        FriendList.Friends -> uiText(R.string.people_remove_prompt, nickname)
        FriendList.Requests -> uiText(R.string.people_decline_prompt, nickname)
        FriendList.SentRequests -> uiText(R.string.people_cancel_request_prompt, nickname)
        FriendList.Following -> uiText(R.string.people_unfollow_prompt, nickname)
        FriendList.Followers -> nickname
    }
    ConfirmActionDialog(label, message, label, dismiss, confirm)
}
