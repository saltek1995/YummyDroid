package me.yummydroid.app.ui

import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection

// Headings link to existing lists. The two main tabs also remember the tab under the feed.
fun FeedSection.destination(owner: Long?, viewer: Long?, current: BrowseSection): CatalogEntry? {
    val primary = when (this) {
        FeedSection.History -> BrowseSection.History
        FeedSection.Schedule -> BrowseSection.Schedule
        else -> null
    }
    val target = when (this) {
        FeedSection.History, FeedSection.Schedule -> CatalogTarget.All
        FeedSection.Recommendations -> CatalogTarget.Recommendations
        FeedSection.Upcoming -> CatalogTarget.Announcements
        FeedSection.Collections -> CatalogTarget.Collections
        FeedSection.Latest -> CatalogTarget.Latest
        FeedSection.Library -> if (viewer == null) return null else CatalogTarget.Library
    }
    return CatalogEntry(owner, target, primarySection = primary, returnSection = current.takeIf { primary != null })
}
