package me.yummydroid.app.data

import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class NotificationCategory { Episodes, Comments, Messages, News, Other }

fun SiteNotification.notificationCategory(): NotificationCategory = when (type.trim().lowercase()) {
    "anime_episode", "episode" -> NotificationCategory.Episodes
    "comment", "anime_comment", "comment_reply", "collection_comment", "news_comment", "post_comment", "review_comment" ->
        NotificationCategory.Comments
    "message", "private_message", "user_message" -> NotificationCategory.Messages
    "news", "anime_news", "announcement" -> NotificationCategory.News
    "", "anime", "user", "profile", "site" -> when (subType.trim().lowercase()) {
        "new_episode" -> NotificationCategory.Episodes
        "new_comment", "comment_reply", "reply_to_comment" -> NotificationCategory.Comments
        "new_message", "private_message" -> NotificationCategory.Messages
        "news", "anime_news" -> NotificationCategory.News
        else -> NotificationCategory.Other
    }
    else -> NotificationCategory.Other
}

sealed interface NotificationLink {
    /** A full alias may need resolving even if an episode notification supplies a provisional ID. */
    data class Anime(val id: Long, val alias: String? = null, val commentId: Long? = null) : NotificationLink
    data class User(val id: Long) : NotificationLink
    data class Message(val peerId: Long) : NotificationLink
    data class Post(val id: Long, val commentId: Long? = null) : NotificationLink
    data class Review(val id: Long, val commentId: Long? = null) : NotificationLink
    data class Collection(val id: Long, val commentId: Long? = null) : NotificationLink
}

fun SiteNotification.notificationLink(viewerId: Long?): NotificationLink? =
    if (clickUrl.isBlank()) objectLink() else parseSiteLink(viewerId)?.target

/** Website fallback for hosts that cannot display a valid notification target directly. */
fun SiteNotification.safeSiteLink(viewerId: Long? = null): String? = parseSiteLink(viewerId)?.url

// A message's object ID can identify the message itself. Comment and news IDs are also
// unrelated to the anime, even when the website points to an anime discussion.
private fun SiteNotification.objectLink(): NotificationLink? {
    if (objectId <= 0) return null
    if (notificationCategory() == NotificationCategory.Episodes) return NotificationLink.Anime(objectId)
    if (subType.isNotBlank()) return null
    return when (type.trim().lowercase()) {
        "anime" -> NotificationLink.Anime(objectId)
        "profile", "user" -> NotificationLink.User(objectId)
        else -> null
    }
}

private data class SiteLink(val url: String?, val target: NotificationLink?)

private val siteHosts = KNOWN_YUMMY_SITE_DOMAINS.mapTo(hashSetOf()) { URI(it).host }
private val sitePath = Regex("""/[\p{L}\p{M}\p{N}._~/-]*""")
private val positiveId = Regex("[1-9][0-9]{0,18}")
private val commentFragment = Regex("comment[-=](.*)")

private fun String.siteId(): Long? = takeIf(positiveId::matches)?.toLongOrNull()

private fun SiteNotification.parseSiteLink(viewerId: Long?): SiteLink? {
    if (clickUrl.isBlank() || clickUrl.length > 4096 || clickUrl.startsWith("//")) return null
    val absolute = if (clickUrl.startsWith('/')) DEFAULT_SITE_BASE_URL.trimEnd('/') + clickUrl else clickUrl
    val uri = runCatching { URI(absolute) }.getOrNull() ?: return null
    if (!uri.hasSiteAuthority()) return null
    val route = uri.siteRoute() ?: return null
    val url = absolute.toHttpUrlOrNull() ?: return null
    return resolveSiteLink(url, route, viewerId)
}

private fun URI.hasSiteAuthority(): Boolean {
    val site = host?.lowercase() ?: return false
    val defaultPort = when (scheme?.lowercase()) {
        "https" -> 443
        "http" -> 80
        else -> return false
    }
    return site in siteHosts && (rawAuthority.equals(site, true) || rawAuthority.equals("$site:$defaultPort", true))
}

private fun URI.siteRoute(): String? {
    // Validate before HttpUrl canonicalizes dot segments or escaped separators.
    val path = this.path ?: return null
    if (!sitePath.matches(path) || rawPath.contains("%2f", ignoreCase = true)) return null
    if ("//" in path || path.split('/').any { it == "." || it == ".." }) return null
    return path.removeSuffix("/")
}

private class SiteAnchor(val commentId: Long?, val unknown: Boolean)

private fun HttpUrl.siteAnchor(): SiteAnchor? {
    val comments = queryParameterValues("comment")
    val queryId = comments.singleOrNull()?.siteId()
    if (comments.isNotEmpty() && queryId == null) return null
    val fragment = this.fragment.orEmpty()
    val anchorId = commentFragment.matchEntire(fragment)?.let { it.groupValues[1].siteId() ?: return null }
    if (anchorId != null && queryId != null && anchorId != queryId) return null
    return SiteAnchor(anchorId ?: queryId, unknown = fragment.isNotEmpty() && anchorId == null)
}

private fun SiteNotification.resolveSiteLink(url: HttpUrl, route: String, viewerId: Long?): SiteLink? {
    val anchor = url.siteAnchor() ?: return null
    if (route == "/profile/notifications") {
        return SiteLink(null, objectLink().takeIf { anchor.commentId == null && !anchor.unknown })
    }
    val target = routeTarget(route, anchor.commentId) ?: return null
    if (target is NotificationLink.Message) {
        if (viewerId == null || viewerId <= 0 || target.peerId == viewerId) return null
    }
    val secureUrl = url.newBuilder().scheme("https").port(443).build().toString()
    return SiteLink(secureUrl, anchor.nativeTarget(target))
}

// Unknown anchors belong to the website and must not silently open the top of a native page.
private fun SiteAnchor.nativeTarget(target: NotificationLink): NotificationLink? = when {
    unknown -> null
    commentId != null && (target is NotificationLink.User || target is NotificationLink.Message) -> null
    else -> target
}

private fun SiteNotification.routeTarget(route: String, commentId: Long?): NotificationLink? {
    val reference = route.substringAfterLast('/')
    return when (route.substringBeforeLast('/')) {
        "/catalog/item" -> animeTarget(reference, commentId)
        "/posts" -> NotificationLink.Post(reference.siteId() ?: return null, commentId)
        "/reviews" -> NotificationLink.Review(reference.siteId() ?: return null, commentId)
        "/catalog/collection" -> NotificationLink.Collection(reference.siteId() ?: return null, commentId)
        "/users" -> {
            if (!reference.startsWith("id")) return null
            val id = reference.removePrefix("id").siteId() ?: return null
            if (notificationCategory() == NotificationCategory.Messages) NotificationLink.Message(id)
            else NotificationLink.User(id)
        }
        "/dialogs", "/messages", "/profile/dialogs", "/profile/messages" -> {
            NotificationLink.Message(reference.removePrefix("id").siteId() ?: return null)
        }
        else -> null
    }
}

private fun SiteNotification.animeTarget(reference: String, commentId: Long?): NotificationLink.Anime? {
    val id = reference.siteId()
    if (id != null) return NotificationLink.Anime(id, commentId = commentId)
    if (reference.none(Char::isLetter)) return null
    val provisional = (objectLink() as? NotificationLink.Anime)?.id ?: 0L
    return NotificationLink.Anime(provisional, reference, commentId)
}
