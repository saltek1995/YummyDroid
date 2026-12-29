package me.yummydroid.app

/** Launcher-only work must yield to navigation even if reading a viewer preference suspends. */
data class ClientStartup(
    val section: BrowseSection,
    val viewer: Long?,
    val interrupted: Boolean,
    val offline: Boolean,
    val authFailed: Boolean,
    val restoring: Boolean = false,
    val choosing: Boolean = false,
    val focused: Boolean = true,
) {
    val blocked get() = interrupted || offline || authFailed

    enum class Feed { Wait, Skip, Open }

    /** Check the destination at the point of navigation, after any suspending session commit. */
    class FeedLaunch internal constructor(private val result: Feed, private val stillActive: () -> Boolean) {
        private var consumed = false

        fun finish(): Feed {
            if (consumed) return Feed.Skip
            consumed = true
            return if (result == Feed.Open && !stillActive()) Feed.Skip else result
        }
    }

    suspend fun prepareFeed(enabled: suspend (Long?) -> Boolean, stillActive: () -> Boolean): FeedLaunch {
        val result = when {
            blocked || section != BrowseSection.Catalog -> Feed.Skip
            restoring || choosing || !focused -> Feed.Wait
            stillActive() && enabled(viewer) -> Feed.Open
            else -> Feed.Skip
        }
        return FeedLaunch(result, stillActive)
    }
}
