package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopTitleMediaTest {
    @Test
    fun episodeRowsOpenTheRightTitleWithMissingOrUnavailableArtwork() {
        val anime = Anime(
            42, "Маяк", "", "", "", null, null, views = 0, status = "", type = "",
            genres = emptyList(), blockedIn = emptyList(),
        )
        val missing = anime.copy(id = 43, title = "Море", posterUrl = "local/missing")
        val lookups = mutableSetOf<String>()
        val opened = mutableListOf<Long>()
        render({
            CompositionLocalProvider(LocalDesktopPoster provides { url: String ->
                lookups.add(url)
                null
            }) {
                Column {
                    NewEpisodesHeading("Сегодня")
                    NewEpisodeRow(anime, "Серия 3") { opened.add(it) }
                    NewEpisodeRow(missing, "") { opened.add(it) }
                }
            }
        }) {
            assertTrue(SemanticsProperties.Heading in checkNotNull(find("Сегодня")).config)
            val row = checkNotNull(find("Маяк", action = true))
            assertEquals(Role.Button, row.config[SemanticsProperties.Role])
            assertTrue(row.hasTestLabel("Серия 3"))
            assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke())
            click("Море")
            assertEquals(listOf(42L, 43L), opened)
            assertEquals(setOf("local/missing"), lookups)
        }
    }

    @Test
    fun publicTrailerOpensItsCanonicalWatchPageAndEscapeDismissesTheDialog() {
        val api = offlineCommunityApi { request ->
            assertEquals("/anime/42/trailers", request.url.encodedPath)
            assertNull(request.header("Authorization"))
            """[{"anime_id":42,"number":"2","iframe_url":"//youtube.com/embed/abc_123-xyz?autoplay=1"}]"""
        }
        var link: String? = null
        var dismissed = false
        render({ DesktopAnimeTrailers(api, 42, { link = it }, { dismissed = true }) }) {
            await("Трейлер 2", action = true)
            assertTrue(checkNotNull(find("Трейлер 2")).hasTestLabel("YouTube"))
            click("Трейлер 2")
            assertEquals("https://www.youtube.com/watch?v=abc_123-xyz", link)
            escape()
            assertTrue(dismissed)
        }
    }

    @Test
    fun changingFromAFilmToASeriesUpdatesDurationAndClearsUnrelatedRatings() {
        val api = offlineCommunityApi { """{"anime_id":42,"title":"Film","videos":[]}""" }
        val film = runBlocking { api.getAnimeWithVideos(42, null).first }.copy(
            durationSeconds = 7_440, episodeCount = 1, episodeAired = 1,
            ratingDetails = RatingDetails(kinopoisk = 8.2, shikimori = 7.5),
        )
        val title = androidx.compose.runtime.mutableStateOf(film)
        render({
            ClientTitleHeader(
                details = title.value, online = false,
                geometry = resolveDetailsHeroLayoutGeometry(800.dp, 540.dp),
                filters = null, episodeSummary = "", episodeAvailabilitySummary = null,
                rating = {}, posterModifier = { androidx.compose.ui.Modifier }, posterViewer = { _, _ -> }, actions = {},
            )
        }) {
            await("Кинопоиск 8.2")
            await("Shikimori 7.5")
            await("2 ч 4 мин")
            title.value = film.copy(id = 43, title = "Series", episodeCount = 3, ratingDetails = RatingDetails())
            await("Всего 2 ч 4 мин")
            assertNull(find("Кинопоиск 8.2"))
            assertNull(find("Shikimori 7.5"))
        }
    }

    @Test
    fun publicStatisticsDistinguishZeroFavoritesFromMissingSubscriptions() {
        val api = offlineCommunityApi { request ->
            assertEquals("/anime/43/lists", request.url.encodedPath)
            assertNull(request.header("Authorization"))
            """[{"list_id":4,"count":0}]"""
        }
        render({ DesktopAnimeListStatistics(api, 43) {} }) {
            await("Любимые")
            assertTrue(checkNotNull(find("Любимые")).hasTestLabel("0"))
            assertNull(find("Подписки"))
        }
    }

    private fun render(content: @Composable () -> Unit, check: suspend DesktopCommentScene.() -> Unit) =
        runBlocking(Dispatchers.Swing) {
            val scene = ImageComposeScene(800, 540, Density(1f), coroutineContext = coroutineContext) {
                YummyDroidTheme { ShelfTheme(content) }
            }
            try {
                with(DesktopCommentScene(scene)) {
                    settle()
                    check()
                }
            } finally {
                scene.close()
            }
        }
}
