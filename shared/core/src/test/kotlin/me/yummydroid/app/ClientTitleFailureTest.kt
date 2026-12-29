package me.yummydroid.app

import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.BrowseFilters

class ClientTitleFailureTest {
    private val home = NavigationEntry(AppRoute.Home, BrowseSection.History, BrowseFilters(), "query", null)
    private val first = ClientScreenPath(home).openTitle(4)
    private val nested = first.openTitle(8)

    @Test
    fun lostConnectionRestoresTheExactParentVisitAndLeavesTheRemainingPathIntact() {
        for (cause in listOf(UnknownHostException(), SocketException(), IOException(SocketTimeoutException()))) {
            val restore = assertIs<TitleLoadFailure.RestorePrevious>(nested.titleLoadFailure(8, cause))
            assertSame(first.current, restore.entry)
            assertSame(home, restore.remainingBackStack.single())
        }
    }

    @Test
    fun rootLinksCanRetryAndLateOfflineResponsesCannotPopTheCurrentVisit() {
        val root = ClientScreenPath(home).openTitle(0, remember = false)
        assertEquals(TitleLoadFailure.Retry(true), root.titleLoadFailure(0, IOException(), offline = true))
        assertEquals(TitleLoadFailure.Ignore, nested.titleLoadFailure(4, SocketException()))
        assertEquals(TitleLoadFailure.Ignore, ClientScreenPath(home).titleLoadFailure(4, SocketException()))
    }

    @Test
    fun siteAndContentErrorsKeepTheFailedTitleOpenForRetry() {
        for (cause in listOf(ApiHttpException(403, "access"), IOException("invalid payload"))) {
            assertEquals(TitleLoadFailure.Retry(false), nested.titleLoadFailure(8, cause))
        }
    }
}
