package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.FriendList
import me.yummydroid.app.data.UserWatchDay
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.data.WatchStatGroup

class FriendshipPresentationTest {
    @Test
    fun directoryLabelsFollowTheFiveRelationshipLists() {
        assertEquals(
            listOf(
                R.string.people_friends, R.string.people_requests, R.string.people_sent_requests,
                R.string.people_followers, R.string.people_following,
            ),
            FriendList.entries.map { it.labelResource() },
        )
    }

    @Test
    fun eachRelationshipDefinesItsAvailableActionsAndStatus() {
        val stranger = friendActions(null, banned = false)
        assertEquals(R.string.people_add, stranger.add)
        assertNull(stranger.remove)
        assertNull(stranger.status)

        val incoming = friendActions(FriendList.Requests, banned = false)
        assertEquals(R.string.people_accept, incoming.add)
        assertEquals(R.string.people_decline, incoming.remove)
        assertEquals(R.string.people_incoming, incoming.status)

        val outgoing = friendActions(FriendList.SentRequests, banned = false)
        assertNull(outgoing.add)
        assertEquals(R.string.people_cancel_request, outgoing.remove)
        assertEquals(R.string.people_outgoing, outgoing.status)

        val friends = friendActions(FriendList.Friends, banned = false)
        assertNull(friends.add)
        assertEquals(R.string.people_remove, friends.remove)
        assertEquals(R.string.people_already_friends, friends.status)

        val follower = friendActions(FriendList.Followers, banned = false)
        assertEquals(R.string.people_add, follower.add)
        assertNull(follower.remove)
        assertEquals(R.string.people_follows_you, follower.status)

        val following = friendActions(FriendList.Following, banned = false)
        assertNull(following.add)
        assertEquals(R.string.people_unfollow, following.remove)
        assertEquals(R.string.people_you_follow, following.status)
    }

    @Test
    fun blockingPreventsRequestsAndAcceptanceButPreservesStatusAndRemoval() {
        for (relation in FriendList.entries + listOf(null)) {
            val normal = friendActions(relation, banned = false)
            val blocked = friendActions(relation, banned = true)
            assertNull(blocked.add)
            assertEquals(normal.remove, blocked.remove)
            assertEquals(normal.status, blocked.status)
        }
    }

    @Test
    fun profileAndChartDurationsShareUnitsWithoutEmptyHoursAndMinutes() {
        val units = WatchTimeUnits("ч", "мин", "с")
        assertEquals(listOf(WatchStatGroup.Formats, WatchStatGroup.ListTimes), WatchStatGroup.entries.filter { it.isDuration })
        assertEquals("35 с", units.duration(35))
        assertEquals("1 мин", units.duration(60))
        assertEquals("1 ч", units.duration(3600))
        assertEquals("2 ч 1 мин", units.duration(7265))
        assertEquals("2\u00A0ч 1\u00A0мин", units.duration(7265, keepUnits = true))
        assertEquals("2278 ч 41 мин", units.duration(8_203_297))
        assertEquals("1193046 ч 28 мин", units.duration(4_294_967_305))
    }

    @Test
    fun onlyTotalsShownInChartsAreHiddenFromProfileProperties() {
        val user = CommunityUser(
            id = 7, nickname = "Alice", avatarUrl = "", about = "", banned = false,
            lastOnline = 0, registered = 1_600_000_000, daysOnline = 0, watchSeconds = 35, recentEpisodes = 2,
        )
        val totals = ProfileStatistics(user.registered, 0, 35, 2)
        val byFormat = listOf(UserWatchStat("TV", 35))
        val days = listOf(UserWatchDay(1_700_000_000, 2, 35))
        assertEquals(totals, user.profileStatistics())
        assertEquals(totals, user.copy(watchDays = listOf(UserWatchDay(0, 0, 0))).profileStatistics())
        assertEquals(totals.copy(daysOnline = null), user.copy(watchDays = days).profileStatistics())
        assertEquals(totals.copy(watchSeconds = null), user.copy(watchByFormat = byFormat).profileStatistics())
        assertEquals(
            totals.copy(daysOnline = null, watchSeconds = null),
            user.copy(watchDays = days, watchByFormat = byFormat).profileStatistics(),
        )
    }
}
