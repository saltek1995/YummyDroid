package me.yummydroid.app.ui

import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification

internal suspend fun SiteNotification.openLinkedObject(
    target: NotificationLink?,
    viewerId: Long,
    onUser: (Long) -> Unit,
    onMessage: (Long) -> Unit,
    onAnime: (Long) -> Unit,
    onCollection: (Long) -> Unit,
    openBrowser: (String) -> Unit = { Desktop.getDesktop().browse(URI(it)) },
): Boolean = openClientNotification(
    viewerId = viewerId,
    target = target,
    onUser = onUser,
    onMessage = onMessage,
    onAnime = { onAnime(it.id) },
    onCollection = onCollection,
    onSite = { url, _ ->
        withContext(Dispatchers.IO) { openBrowser(url) }
        true
    },
)
