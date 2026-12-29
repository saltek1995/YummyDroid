package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

fun YummyAnimeRepository.accountRequests(
    profileId: Long? = null,
    saved: SavedAccounts? = null,
    transfer: SessionTransfer? = null,
    onSessionEnded: (Long) -> Unit = {},
) = ClientAccountRequests(api) {
    val storage = authStorage ?: return@ClientAccountRequests null
    val current = withContext(Dispatchers.IO) { storage.readSession() }
        ?.takeIf { it.profile.id == profileId } ?: return@ClientAccountRequests null
    ClientPasswordSession(
        token = current.token,
        replace = { replacement ->
            withContext(Dispatchers.IO + NonCancellable) {
                var refreshed = false
                storage.withSession(current) {
                    refreshed = storage.refreshToken(current.token, replacement)
                    if (refreshed) saved?.replaceIfMatching(current, replacement)
                }
                refreshed
            }
        },
        end = {
            withContext(NonCancellable) {
                val checked = RejectedSession(current.profile.id, current.token)
                var ended = false
                withContext(Dispatchers.IO) {
                    rejectSession(current, checked) {
                        ended = true
                        saved?.forgetRejected(it)
                    }
                }
                if (ended) {
                    onSessionEnded(checked.profileId)
                    transfer?.forgetRejected(checked)
                }
            }
        },
    )
}
