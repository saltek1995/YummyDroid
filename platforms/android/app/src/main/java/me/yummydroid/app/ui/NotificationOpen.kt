package me.yummydroid.app.ui

import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification

internal fun SiteNotification.openFromInbox(
    viewerId: Long,
    openAnime: (AnimeOpenTarget) -> Unit,
    openCollection: ((Long) -> Unit)?,
    openSite: (url: String, excludeApp: Boolean) -> Boolean,
    openDialog: (Long) -> Unit,
    navigation: ClientAccountNavigation? = null,
) {
    val opened = openClientNotification(
        viewerId = viewerId,
        onUser = { navigation?.person(it) ?: openDialog(id) },
        onMessage = { navigation?.chat(it, "", viewerId) ?: openDialog(id) },
        onAnime = { openAnime(AnimeOpenTarget(it.id, it.alias)) },
        onCollection = openCollection,
        onSite = { url, target ->
            // Only exclude our activity where its app-link filters could match.
            val excludeApp = target !is NotificationLink.Post && target !is NotificationLink.Review &&
                target !is NotificationLink.Collection
            openSite(url, excludeApp)
        },
    )
    if (!opened) openDialog(id)
}
