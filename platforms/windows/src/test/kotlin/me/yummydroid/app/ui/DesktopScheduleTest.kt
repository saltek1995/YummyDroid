package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.viewerWeeklyEpisodes
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopScheduleTest {
    private val language = me.yummydroid.app.data.ContentLanguage.Russian
    private val scheduleLocale = language.locale
    private val scheduleTime = scheduleTimeFormatter(scheduleLocale)

    @get:Rule val temporary = TemporaryFolder()
    private val zone = ZoneId.of("Europe/Moscow")
    private val midnight = Instant.parse("2026-12-31T21:00:00Z").epochSecond
    private val jan1 = LocalDate.of(2027, 1, 1)

    @Test
    fun localMidnightSplitsDaysAndEqualTimesAreSortedByTitle() {
        val days = ScheduleDays(listOf(
            row(3, midnight + 60), row(2, midnight), row(1, midnight), row(2, midnight),
            row(4, midnight - 60), row(5, 0), row(6, Long.MAX_VALUE),
        ), zone).groups
        assertEquals(listOf(jan1.minusDays(1), jan1), days.map { it.date })
        assertEquals("23:59", days.first().items.single().time.format(scheduleTime))
        assertEquals(listOf(1L, 2L, 3L), days.last().items.map { it.anime.id })
        assertEquals(listOf("00:00", "00:00", "00:01"), days.last().items.map { it.time.format(scheduleTime) })
        assertEquals("Серия 4", days.last().items.first().testLabel())
    }

    @Test
    fun completedTitleUsesTheLastAiringAndUnknownCountsDoNotInventAPremiere() {
        val entries = ScheduleDays(listOf(
            row(1, midnight + 86_400).copy(airedEpisodes = 12, previousEpisodeAtSeconds = midnight),
            row(2, midnight + 60).copy(airedEpisodes = 0, totalEpisodes = 0),
            row(3, midnight + 120).copy(airedEpisodes = 0),
            row(4, midnight + 180).copy(airedEpisodes = 0, previousEpisodeAtSeconds = midnight),
            row(5, midnight + 240).copy(airedEpisodes = null),
        ), zone).groups.single().items
        assertEquals(listOf("Серия 12 уже вышла", "Эфир", "Серия 1", "Эфир", "Эфир"), entries.map { it.testLabel() })
        assertEquals("00:00", entries.first().time.format(scheduleTime))
    }

    @Test
    fun libraryUsesBothSiteMarksAndFavoritesAndSkipsEmptyDays() {
        val rows = listOf(row(1, midnight - 60), row(2, midnight), row(3, midnight + 86_400))
        val days = ScheduleDays(rows, zone).forScope(ScheduleScope.Library, mapOf(
            1L to UserAnimeMark(isFavorite = true), 2L to UserAnimeMark(),
            3L to UserAnimeMark(list = UserAnimeListMark.Postponed),
        )) { error("Library does not need history") }
        assertEquals(listOf(1L, 3L), days.map { it.items.single().anime.id })
        assertEquals(jan1.plusDays(1), days.preferredScheduleDay(null, jan1)?.date)
        assertEquals(jan1.minusDays(1), days.preferredScheduleDay(jan1.minusDays(1), jan1)?.date)
        assertEquals(jan1.plusDays(1), days.preferredScheduleDay(null, jan1.plusDays(3))?.date)
        assertNull(ScheduleDays(rows, zone).groups.fromLibrary(emptyMap()).preferredScheduleDay(null, jan1))
    }

    @Test
    fun weekUsesHistoryButSkipsStartedEpisodesAndDroppedTitles() {
        val rows = (1L..4L).map { row(it, midnight + 3600).copy(previousEpisodeAtSeconds = midnight) }
        val started = DesktopProgress(rows.first().anime, 13, "3", "Voice", 10, 100, 1)
        val marks = mapOf(3L to UserAnimeMark(list = UserAnimeListMark.Dropped))
        val entries = ScheduleDays(rows, zone).forScope(ScheduleScope.MyWeek, marks) {
            viewerWeeklyEpisodes(
                rows, jan1, zone, mapOf(1L to started.asProgress()), emptyMap(), marks, setOf(1L, 2L, 3L),
            )
        }.single().items
        assertEquals(listOf(2L, 1L, 2L), entries.map { it.anime.id })
        assertEquals(listOf("00:00", "01:00", "01:00"), entries.map { it.time.format(scheduleTime) })
        assertEquals(listOf("Серия 3", "Серия 4", "Серия 4"), entries.map { it.testLabel() })
        assertEquals(entries.size, entries.map { it.key }.distinct().size)
    }

    @Test
    fun titleIncludesDateAndDisambiguatesTheNewYear() {
        fun title(today: LocalDate, day: LocalDate = jan1) =
            day.scheduleDayTitle(today, scheduleLocale, desktopText(language, R.string.ux_today), desktopText(language, R.string.schedule_tomorrow))
        assertEquals("Сегодня, 1 января", title(jan1))
        assertEquals("Завтра, 1 января 2027", title(jan1.minusDays(1)))
        assertEquals("Вс, 3 января", title(jan1, jan1.plusDays(2)))
    }

    @Test
    fun revisitRefreshesInPlaceAfterAMinuteAndRetainsDayAndGrid() = runBlocking {
        var now = 0L
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val first = LocalDate.now().plusDays(3)
        val second = first.plusDays(1)
        fun at(day: LocalDate) = day.atTime(14, 30).atZone(ZoneId.systemDefault()).toEpochSecond()
        val api = offlineCommunityApi { request ->
            when (request.url.encodedPath) {
                "/anime" -> "[]"
                "/anime/schedule" -> {
                    val id = requests.incrementAndGet() + 1
                    """[{"anime_id":1,"title":"First","episodes":{"aired":1,"next_date":${at(first)}}},
                        {"anime_id":$id,"title":"Second","episodes":{"aired":2,"next_date":${at(second)}}}]"""
                }
                else -> error("Unexpected endpoint")
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
            monotonicClockMs = { now },
        )
        suspend fun visit(tab: BrowseSection) {
            state.select(tab)
            withTimeout(5_000) { while (state.loading) delay(5) }
            assertNull(state.error)
        }
        state.start()
        visit(BrowseSection.Schedule)
        val grid = state.grid
        state.selectScheduleDay(second)
        visit(BrowseSection.Catalog)
        now = 59_999
        visit(BrowseSection.Schedule)
        assertSame(grid, state.grid)
        assertEquals(2L, state.items.single().id)
        assertEquals(1, requests.get())
        visit(BrowseSection.Catalog)
        now++
        state.select(BrowseSection.Schedule)
        assertFalse(state.loading)
        assertEquals(2L, state.items.single().id)
        withTimeout(5_000) { while (state.items.singleOrNull()?.id != 3L) delay(5) }
        assertSame(grid, state.grid)
        assertEquals(second, state.scheduleDay?.date)
        assertEquals(2, requests.get())
    }

    @Test
    fun manualRefreshRetainsTheSelectedDayAndRowsDuringFailureAndRetry() = runBlocking {
        val date = LocalDate.now().plusDays(2)
        val at = date.atTime(14, 30).atZone(ZoneId.systemDefault()).toEpochSecond()
        var calls = 0
        val api = offlineCommunityApi { request ->
            when (request.url.encodedPath) {
                "/anime" -> "[]"
                "/anime/schedule" -> {
                    if (++calls == 2) throw IOException("offline")
                    """[{"anime_id":$calls,"title":"Title","episodes":{"aired":1,"next_date":$at}}]"""
                }
                else -> error("Unexpected endpoint")
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        suspend fun settle() = withTimeout(5_000) { while (state.loading) delay(5) }
        state.start()
        state.select(BrowseSection.Schedule)
        settle()
        val grid = state.grid
        val rows = state.items
        val day = state.scheduleDay
        assertEquals(1L, rows.single().id)
        state.reload()
        assertTrue(state.loading)
        assertSame(rows, state.items)
        assertSame(day, state.scheduleDay)
        settle()
        assertNotNull(state.error)
        assertSame(grid, state.grid)
        assertSame(rows, state.items)
        assertSame(day, state.scheduleDay)
        state.retry()
        assertTrue(state.loading)
        assertNull(state.error)
        assertSame(rows, state.items)
        settle()
        assertNull(state.error)
        assertSame(grid, state.grid)
        assertEquals(date, state.scheduleDay?.date)
        assertEquals(3L, state.items.single().id)
        assertEquals(3, calls)
    }

    @Test
    fun dayChangesAreLocalAndRefreshPreservesTheDayAndReloadsOnlyTheCurrentAccountsMarks() = runBlocking {
        val first = LocalDate.now().plusDays(5)
        val second = first.plusDays(2)
        fun at(day: LocalDate) = day.atTime(14, 30).atZone(ZoneId.systemDefault()).toEpochSecond()
        var requests = 0
        var markRequests = 0
        var lists: String? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/anime", "/video/watch-history" -> "[]"
                "/anime/schedule" -> {
                    requests++
                    assertNull(request.header("Authorization"))
                    """[{"anime_id":1,"title":"First","episodes":{"aired":1,"next_date":${at(first)}}},
                        {"anime_id":2,"title":"Second","episodes":{"aired":2,"next_date":${at(second)}}},
                        {"anime_id":3,"title":"Third","episodes":{"aired":3,"next_date":${at(second)}}}]"""
                }
                "/users/42/lists" -> {
                    markRequests++
                    assertEquals("Bearer test-session", request.header("Authorization"))
                    lists ?: throw IOException("private-value")
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$body}""".toResponseBody()).build()
        }.build()
        val state = DesktopState(
            this, DesktopCatalog(YummyAnimeApi(client)), DesktopShelf(temporary.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        suspend fun settle() {
            withTimeout(5_000) { while (state.loading) delay(5) }
            assertNull(state.error)
        }
        state.start()
        state.login(UserProfile(42, "Viewer", ""), "test-session", remember = false)
        state.select(BrowseSection.Schedule)
        settle()
        val grid = state.grid
        assertEquals(1L, state.items.single().id)
        val outgoing = checkNotNull(state.schedulePage)
        state.selectScheduleDay(second)
        assertEquals(1L, outgoing.titles.single().id)
        assertEquals(outgoing.selectedGroup, outgoing.posters?.day)
        assertSame(grid, state.grid)
        assertEquals(1, requests)
        assertEquals(listOf(2L, 3L), state.items.map { it.id })
        assertEquals("14:30", state.scheduleDay?.items?.first()?.time?.format(scheduleTime))
        assertEquals("Серия 3", state.scheduleDay?.items?.first()?.testLabel())

        state.reload()
        settle()
        assertNull(state.scheduleMarks)
        assertSame(checkNotNull(state.schedulePage).titles, state.items)
        assertFalse(ScheduleScope.Library in state.scheduleAccess.options)
        state.selectScheduleScope(ScheduleScope.Library)
        assertEquals(ScheduleScope.All, state.scheduleScope)
        state.selectScheduleScope(ScheduleScope.MyWeek)
        assertNotNull(state.scheduleAccess.notice)
        lists = """[{"anime_id":3,"user":{"list":{"is_fav":true}}}]"""
        state.reload()
        settle()
        assertNull(state.scheduleAccess.notice)
        assertTrue(ScheduleScope.Library in state.scheduleAccess.options)
        state.selectScheduleScope(ScheduleScope.Library)
        settle()
        assertEquals(ScheduleScope.Library, state.scheduleScope)
        assertEquals(3L, state.items.single().id)
        val loaded = markRequests
        state.select(BrowseSection.Catalog)
        settle()
        state.select(BrowseSection.Schedule)
        settle()
        assertSame(grid, state.grid)
        assertEquals(second, state.scheduleDay?.date)
        assertEquals(ScheduleScope.Library, state.scheduleScope)
        assertEquals(3L, state.items.single().id)
        assertEquals(3, requests)
        assertEquals(loaded, markRequests)
        state.selectScheduleScope(ScheduleScope.MyWeek)
        state.selectScheduleScope(ScheduleScope.All)
        state.selectScheduleScope(ScheduleScope.Library)
        assertEquals(loaded, markRequests)
        assertEquals(3L, state.items.single().id)
        assertEquals(3, requests)
        lists = """[{"anime_id":1,"user":{"list":{"is_fav":true}}},{"anime_id":2,"user":{"list":{"is_fav":true}}}]"""
        state.reload()
        settle()
        assertEquals(second, state.scheduleDay?.date)
        assertEquals(2L, state.items.single().id)
        assertEquals(4, requests)
        lists = "[]"
        state.reload()
        settle()
        assertEquals(ScheduleScope.Library, state.scheduleScope)
        assertTrue(state.items.isEmpty())
        state.selectScheduleScope(ScheduleScope.All)
        assertEquals(ScheduleScope.All, state.scheduleScope)
        assertEquals(second, state.scheduleDay?.date)
        assertEquals(listOf(2L, 3L), state.items.map { it.id })
        state.logout()
        settle()
        assertNull(state.scheduleMarks)
        assertEquals(BrowseSection.Schedule, state.section)
        assertEquals(first, state.scheduleDay?.date)
        assertEquals(ScheduleScope.All, state.scheduleScope)
        assertTrue(state.viewerMarks.isEmpty())
        state.select(BrowseSection.Schedule)
        settle()
        assertEquals(ScheduleScope.All, state.scheduleScope)
        assertNull(state.scheduleMarks)
    }

    private fun ScheduleBroadcast.testLabel() = number?.let { desktopText(language, labelResource, it) } ?: desktopText(language, labelResource)

    private fun row(id: Long, at: Long) = ScheduleAnime(
        Anime(id, "Title $id", "", "", "", null, null, views = 0, status = "", type = "",
            genres = emptyList(), blockedIn = emptyList()),
        airedEpisodes = 3, totalEpisodes = 12, previousEpisodeAtSeconds = 0, nextEpisodeAtSeconds = at,
    )
}
