package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.ClientStartup.Feed

class ClientStartupTest {
    private val launch = ClientStartup(BrowseSection.Catalog, 7L, false, false, false)

    @Test fun noPreferenceReadBeforeViewerSelectionOrWhenTheUserHasNavigated() = runBlocking {
        suspend fun check(expected: Feed, vararg starts: ClientStartup) {
            for (start in starts) {
                assertEquals(expected, start.prepareFeed({ error("Wrong viewer") }) { true }.finish())
            }
        }
        check(Feed.Wait, launch.copy(choosing = true), launch.copy(restoring = true), launch.copy(focused = false))
        check(Feed.Skip, launch.copy(section = BrowseSection.History), launch.copy(interrupted = true),
            launch.copy(offline = true), launch.copy(authFailed = true))
    }

    @Test fun preferenceIsReadForTheFinalViewerAndCannotOverrideAnIncomingLink() = runBlocking {
        val guest = launch.copy(viewer = null)
        assertEquals(Feed.Open, guest.prepareFeed({ it == null }) { true }.finish())
        assertEquals(Feed.Open, launch.prepareFeed({ it == 7L }) { true }.finish())
        assertEquals(Feed.Skip, launch.prepareFeed({ false }) { true }.finish())
        var active = true
        assertEquals(Feed.Skip, launch.prepareFeed({ active = false; true }) { active }.finish())
    }

    @Test fun delayedCommitCannotReplaceANewDestinationOrOpenTwice() = runBlocking {
        var active = true
        val delayed = launch.prepareFeed({ true }) { active }
        active = false
        assertEquals(Feed.Skip, delayed.finish())
        active = true
        assertEquals(Feed.Skip, delayed.finish())

        val ready = launch.prepareFeed({ true }) { active }
        assertEquals(Feed.Open, ready.finish())
        assertEquals(Feed.Skip, ready.finish())
    }
}
