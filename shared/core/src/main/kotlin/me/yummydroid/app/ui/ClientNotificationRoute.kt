package me.yummydroid.app.ui

import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.notificationLink
import me.yummydroid.app.data.safeSiteLink

// An anchored discussion must keep its exact URL, including when the title has an alias.
val NotificationLink?.directAnime: NotificationLink.Anime?
    get() = (this as? NotificationLink.Anime)?.takeIf { it.commentId == null }

/** Resolve the URL alias before navigation when the title host only accepts numeric IDs. */
suspend fun SiteNotification.destination(
    viewerId: Long,
    resolveAlias: suspend (String) -> Long,
): NotificationLink? {
    val target = notificationLink(viewerId)
    val anime = target.directAnime ?: return target
    val alias = anime.alias ?: return target
    val id = resolveAlias(alias)
    check(id > 0)
    return anime.copy(id = id, alias = null)
}

/** Returns false when the inbox should display the notification text. */
inline fun SiteNotification.openClientNotification(
    viewerId: Long,
    target: NotificationLink? = notificationLink(viewerId),
    onUser: (Long) -> Unit,
    onMessage: (Long) -> Unit,
    onAnime: (NotificationLink.Anime) -> Unit,
    noinline onCollection: ((Long) -> Unit)?,
    onSite: (url: String, link: NotificationLink?) -> Boolean,
): Boolean {
    val anime = target.directAnime
    when {
        target is NotificationLink.User -> onUser(target.id)
        target is NotificationLink.Message -> onMessage(target.peerId)
        anime != null -> onAnime(anime)
        target is NotificationLink.Collection && target.commentId == null && onCollection != null ->
            onCollection(target.id)
        else -> {
            val url = safeSiteLink(viewerId) ?: return false
            return onSite(url, target)
        }
    }
    return true
}
