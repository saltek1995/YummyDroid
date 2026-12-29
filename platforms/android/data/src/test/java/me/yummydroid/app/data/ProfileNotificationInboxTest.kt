package me.yummydroid.app.data

import java.io.IOException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ProfileNotificationInboxTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = UserProfile(42, "first", "")
    private val second = UserProfile(71, "second", "")
    private val auth = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("first-token", first) }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val notice = SiteNotification(5, "title", "Private text", "https://example.test/", "news", "", 4, 10, true)

    private fun repository(onGet: (Request) -> Unit): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            onGet(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":[{"id":7,"title_html":"test"},{"id":0},{"id":6}]}""".toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
    }

    @Test
    fun sendsOffsetAndRetainsRawPageLengthWhenRowsAreSkipped() = runBlocking {
        val repository = repository { request ->
            assertEquals("GET", request.method)
            assertEquals("/profile/notifications", request.url.encodedPath)
            assertEquals("80", request.url.queryParameter("offset"))
            assertEquals("80", request.url.queryParameter("limit"))
            assertEquals("Bearer first-token", request.header("Authorization"))
        }
        val page = repository.getProfileNotificationPage(42, 80, 80)
        assertEquals(3, page.received)
        assertEquals(listOf(7L, 6L), page.notifications.map { it.id })
    }

    @Test
    fun switchedSessionRejectsAnInFlightPageAndFurtherRequestsForThatViewer() = runBlocking {
        var requests = 0
        val repository = repository { requests++; auth.saveSession("other-token", second) }
        repeat(2) { assertFailsWith<IOException> { repository.getProfileNotificationPage(42, 80, 80) } }
        assertFailsWith<IOException> { repository.markProfileNotificationReadForViewer(42, 7) }
        assertFailsWith<IOException> { repository.markAllProfileNotificationsReadForViewer(42) }
        assertEquals(1, requests)
    }

    @Test
    fun cacheRequiresTheActiveOwnerAndStoresOnlyBoundedReadOnlyContent() = runBlocking {
        val cache = ProfileNotificationCache(folder.root, auth, AuthTokenCipher { key }) { 123L }
        cache.save(42, (1L..350).map { notice.copy(id = it) })
        val file = folder.root.listFiles()!!.single()
        assertFalse(file.readText().contains(notice.text))
        val saved = checkNotNull(cache.read(42))
        assertEquals(123L, saved.savedAtMs)
        assertEquals(320, saved.notifications.size)
        assertEquals(notice.copy(clickUrl = "", objectId = 0), saved.notifications[4])
        auth.saveSession("second-token", second)
        assertNull(cache.read(42))
        assertNull(cache.read(71))
        file.copyTo(folder.root.resolve("71.inbox"))
        assertNull(cache.read(71))
        cache.save(71, listOf(notice.copy(title = "Other")))
        assertEquals("Other", cache.read(71)?.notifications?.single()?.title)
        auth.clear()
        assertNull(cache.read(71))
        assertNull(cache.read(0))
    }

    @Test
    fun partialRefreshReplacesCoveredRowsAndKeepsOlderPagesWithinTheLimit() = runBlocking {
        val cache = ProfileNotificationCache(folder.root, auth, AuthTokenCipher { key })
        fun rows(from: Long, to: Long) = (from downTo to).map { notice.copy(id = it, dateSeconds = it) }
        cache.save(42, rows(160, 1))
        val refreshed = rows(160, 81).map { it.copy(title = "Updated") }
        cache.save(42, refreshed, ProfileNotificationUpdate.Partial)
        val reopened = checkNotNull(cache.read(42)).notifications
        assertEquals((160L downTo 1L).toList(), reopened.map { it.id })
        assertEquals("Updated", reopened.first().title)
        assertEquals(notice.title, reopened.last().title)

        // A deletion on another device shifted the page boundary. Drop the missing row.
        cache.save(42, rows(160, 80).filterNot { it.id == 120L }, ProfileNotificationUpdate.Partial)
        assertEquals((160L downTo 1L).filterNot { it == 120L }, cache.read(42)?.notifications?.map { it.id })
        cache.save(42, rows(320, 1))
        cache.save(42, rows(400, 321), ProfileNotificationUpdate.Partial)
        assertEquals((400L downTo 81L).toList(), cache.read(42)?.notifications?.map { it.id })
        cache.save(42, rows(400, 398), ProfileNotificationUpdate.Complete)
        assertEquals(listOf(400L, 399L, 398L), cache.read(42)?.notifications?.map { it.id })
        cache.save(42, emptyList(), ProfileNotificationUpdate.Complete)
        assertEquals(emptyList(), cache.read(42)?.notifications)
    }

    @Test
    fun editsPreserveUnloadedPagesAndNeverReinsertDeletedIdsFromAStaleList() = runBlocking {
        val cache = ProfileNotificationCache(folder.root, auth, AuthTokenCipher { key })
        val original = (160L downTo 1L).map { notice.copy(id = it, viewed = false) }
        val firstPage = original.take(80)
        cache.save(42, original)
        cache.save(42, firstPage, ProfileNotificationUpdate.Partial)
        cache.save(42, firstPage.drop(1), ProfileNotificationUpdate.Delete(setOf(160L)))
        cache.save(42, firstPage, ProfileNotificationUpdate.Delete(setOf(158L, 157L)))
        cache.save(42, firstPage, ProfileNotificationUpdate.MarkRead(159L))
        val remaining = checkNotNull(cache.read(42)).notifications
        assertEquals((160L downTo 1L).filterNot { it in setOf(160L, 158L, 157L) }, remaining.map { it.id })
        assertEquals(listOf(159L), remaining.filter { it.viewed }.map { it.id })
        cache.save(42, firstPage, ProfileNotificationUpdate.MarkAllRead)
        val read = checkNotNull(cache.read(42)).notifications
        assertTrue(read.all { it.viewed })
        assertEquals(remaining.map { it.id }, read.map { it.id })
    }

    @Test
    fun partialRefreshNeverMergesAnotherProfilesCopy() = runBlocking {
        val cache = ProfileNotificationCache(folder.root, auth, AuthTokenCipher { key })
        cache.save(42, listOf(notice))
        auth.saveSession("second-token", second)
        folder.root.resolve("42.inbox").copyTo(folder.root.resolve("71.inbox"))
        cache.save(71, listOf(notice.copy(id = 6, title = "Other")), ProfileNotificationUpdate.Partial)
        assertEquals("Other", cache.read(71)?.notifications?.single()?.title)
        auth.saveSession("first-token", first)
        assertEquals(notice.title, cache.read(42)?.notifications?.single()?.title)
    }

    @Test
    fun accountReplacementWhileEncryptingCannotPublishAndDamageIsIgnored() = runBlocking {
        val cache = ProfileNotificationCache(folder.root, auth, AuthTokenCipher { key })
        cache.save(42, listOf(notice))
        val stale = ProfileNotificationCache(folder.root, auth, AuthTokenCipher {
            auth.saveSession("new-token", first)
            key
        })
        stale.save(42, listOf(notice.copy(title = "Stale")))
        assertEquals(notice.title, cache.read(42)?.notifications?.single()?.title)
        folder.root.listFiles()!!.single().writeText("broken")
        assertNull(cache.read(42))
    }
}
