package me.yummydroid.app.ui

import me.yummydroid.app.ContentContext

import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.SiteHistoryMode
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.LocalImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.SuccessResult
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w390dp-h844dp-mdpi")
class MobileDetailsRenderingTest {
    @get:Rule val compose = createComposeRule()

    private fun control(label: String) = compose.onNodeWithContentDescription(label).assertHasClickAction()

    private fun assertTitleBesidePoster(title: String, poster: DpRect): DpRect {
        val heading = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        assertEquals(poster.top, heading.top)
        assertTrue(heading.left >= poster.right + 8.dp, "Poster $poster, heading $heading")
        return heading
    }

    private fun assertPlaybackRow(play: DpRect, episodes: DpRect, contentWidth: Int) {
        assertEquals(contentWidth.dp, episodes.right - play.left)
        assertEquals(8.dp, episodes.left - play.right)
        assertTrue(play.right - play.left > 120.dp)
        assertTrue(episodes.right - episodes.left >= 48.dp)
        assertTrue(play.bottom - play.top >= 48.dp && episodes.bottom - episodes.top >= 48.dp)
        assertTrue(abs((play.top + play.bottom - episodes.top - episodes.bottom).value) <= 1f)
    }

    private fun assertStripBelowPlayback(
        play: DpRect,
        strip: List<DpRect>,
        episodes: DpRect? = null,
        rows: Int = 1,
    ) {
        val playbackEnd = episodes ?: play
        val gap = strip.minOf { it.top } - maxOf(play.bottom, playbackEnd.bottom)
        assertEquals(8.dp, gap, "Tools $strip")
        val columns = strip.size / rows
        val groups = strip.chunked(columns)
        assertEquals(rows, groups.size)
        for (row in groups) {
            assertEquals(play.left, row.first().left)
            assertEquals(playbackEnd.right, row.last().right)
            row.forEach { assertTrue(it.right - it.left >= 48.dp && it.bottom - it.top >= 48.dp) }
            row.zipWithNext { left, right ->
                assertTrue(abs((left.top + left.bottom - right.top - right.bottom).value) <= 1f)
                assertEquals(1.dp, right.left - left.right)
                // A one-pixel divider can leave an odd number of pixels for equally weighted cells.
                assertTrue(abs((left.right - left.left - right.right + right.left).value) <= 1f)
            }
        }
        groups.zipWithNext { first, second ->
            assertEquals(1.dp, second.minOf { it.top } - first.maxOf { it.bottom })
        }
    }

    private fun assertFullLabel(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val result = layouts.single()
        assertEquals(1, result.lineCount, label)
        assertTrue(!result.isLineEllipsized(0) && !result.hasVisualOverflow, "Clipped label: $label")
    }

    @Test fun portraitCardRendersGalleryBackdropAndPoster() = captureGallery(AppAppearance.Classic)

    @Test fun lightCardKeepsThePosterAndFadesTowardLightPaper() = captureGallery(AppAppearance.Light)

    @Suppress("DEPRECATION") // Scope the fixture loader to this composition, leaving the app singleton alone.
    private fun captureGallery(appearance: AppAppearance) {
        val base = model(1, "Однажды на крыше старой обсерватории Мио замечает необычную звезду. " +
            "Каждую ночь она становится немного ближе. Вместе с друзьями Мио отправляется в горы, " +
            "чтобы найти следы экспедиции, пропавшей много лет назад.")
        val details = base.details.copy(
            title = "По ту сторону неба", otherTitles = listOf("Beyond the Sky"),
            posterUrl = "fixture:poster", screenshots = listOf("fixture:still", "fixture:dusk"),
            status = "Онгоинг", minAge = "12+", views = 154000, listsCount = 5200,
            genreTags = listOf("Приключения", "Фэнтези", "Драма").map { FilterOption(it, it) },
            studios = listOf(FilterOption("Horizon", "1")), creators = listOf(FilterOption("Мика Хоси", "2")),
            episodeCount = 12, episodeAired = 6, durationSeconds = 1440,
        )
        val card = base.copy(
            details = details, episodeSummary = "Вышло 6 из 12", apiEpisodeCount = 12,
            animeMark = LoadState.Ready(UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true)),
            downloadVideos = listOf(checkNotNull(base.watchVideo)), canDownload = true,
        )
        lateinit var root: View
        lateinit var more: String
        lateinit var episodes: String
        lateinit var watch: String
        lateinit var stripLabels: List<String>
        lateinit var firstStill: String
        val galleryWidth = mutableStateOf(390.dp)
        compose.setContent {
            root = LocalView.current
            val context = LocalContext.current
            val resources = LocalResources.current
            val loader = remember(context, resources) {
                val art = mapOf(
                    "fixture:poster" to landscape(180, 270, Color.rgb(122, 59, 145)),
                    "fixture:still" to landscape(640, 360, Color.rgb(39, 101, 200)),
                    "fixture:dusk" to landscape(640, 360, Color.rgb(164, 64, 99)),
                )
                ImageLoader.Builder(context).components {
                    add(object : Interceptor {
                        override suspend fun intercept(chain: Interceptor.Chain) = SuccessResult(
                            drawable = BitmapDrawable(resources, art.getValue(chain.request.data.toString())),
                            request = chain.request,
                            dataSource = DataSource.MEMORY_CACHE,
                        )
                    })
                }.build()
            }
            DisposableEffect(loader) { onDispose { loader.shutdown() } }
            CompositionLocalProvider(
                LocalImageLoader provides loader,
                LocalImageNetworkAllowed provides false,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                AppAppearanceTheme(appearance) {
                    more = uiText(R.string.mobile_synopsis_expand)
                    episodes = uiText(UiStringKey.Episodes)
                    watch = uiText(UiStringKey.Watch5af041)
                    stripLabels = listOf(
                        uiText(R.string.ux_choose_status), uiText(R.string.title_remove_favorite),
                        uiText(UiStringKey.Download), uiText(UiStringKey.ShareAnimeLink),
                    )
                    firstStill = uiText(R.string.ui_screenshot_position, 1, details.screenshots.size)
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            DetailsHeroModern(card, actions.copy(onJumpEpisodes = {}))
                            Column(Modifier.requiredWidth(galleryWidth.value)) {
                                DetailsScreenshotsSection(details.screenshots, interactive = true, onRegisterInputActionHandler = {})
                            }
                        }
                    }
                }
            }
        }
        fun capture() = compose.runOnIdle {
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        compose.mainClock.advanceTimeBy(500)
        val poster = compose.onNodeWithContentDescription(details.title).getUnclippedBoundsInRoot()
        val heading = assertTitleBesidePoster(details.title, poster)
        val play = compose.onNodeWithText(watch).assertHasClickAction().getUnclippedBoundsInRoot()
        val shortcut = control(episodes).getUnclippedBoundsInRoot()
        val strip = stripLabels.map { control(it).getUnclippedBoundsInRoot() }
        val ordered = listOf(episodes) + stripLabels
        val descriptions = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        assertEquals(ordered, descriptions.filter { it in ordered })
        val first = compose.onNodeWithContentDescription(firstStill).getUnclippedBoundsInRoot()
        val progress = compose.onNodeWithText(card.episodeSummary).getUnclippedBoundsInRoot()
        val duration = compose.onNodeWithText("24:00").getUnclippedBoundsInRoot()
        assertEquals(16.dp, poster.left)
        assertEquals(poster.left, play.left)
        assertTrue(progress.left >= heading.left && duration.left >= heading.left)
        assertTrue(minOf(play.top, shortcut.top) >= maxOf(poster.bottom, duration.bottom) + 8.dp)
        assertPlaybackRow(play, shortcut, 358)
        assertStripBelowPlayback(play, strip, shortcut)
        val credits = (details.studios + details.creators).map {
            compose.onNodeWithText(it.title).assertHasClickAction().getUnclippedBoundsInRoot()
        }
        val genres = details.genreTags.map {
            compose.onNodeWithText(it.title).assertHasClickAction().getUnclippedBoundsInRoot()
        }
        val body = compose.onNodeWithText(details.description, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val readMore = compose.onNodeWithText(more, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val preview = compose.onNodeWithText(more).assertHasClickAction().getUnclippedBoundsInRoot()
        assertTrue(credits.minOf { it.top } >= strip.maxOf { it.bottom })
        assertTrue(genres.first().top >= credits.maxOf { it.bottom })
        assertEquals(play.left, genres.first().left)
        assertTrue(body.top >= genres.last().bottom && readMore.top >= body.bottom)
        assertEquals(play.left, body.left)
        assertEquals(shortcut.right, body.right)
        assertEquals(play.left, preview.left)
        assertTrue(preview.bottom - body.bottom >= 48.dp)
        assertTrue(first.top >= preview.bottom)
        assertEquals(36.dp, first.left)
        assertEquals(320.dp, first.right - first.left)
        assertTrue(duration.top >= progress.bottom && duration.bottom < shortcut.top)
        val frame = capture()
        val light = appearance == AppAppearance.Light
        val filename = if (light) "phone-details-light" else "phone-details-gallery"
        val output = File("build/reports/gui-audit/$filename.png")
        checkNotNull(output.parentFile).mkdirs()
        output.outputStream().use { assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        assertTrue(poster.top >= 60.dp)
        // The left margin stays clear of the cover all the way down the fade.
        val sky = frame.getPixel(8, 8)
        val faded = frame.getPixel(8, 160)
        if (light) {
            assertTrue(Color.green(faded) > Color.green(sky) + 90)
            assertTrue(Color.red(faded) >= 210 && Color.green(faded) >= 210 && Color.blue(faded) >= 210)
        } else {
            assertTrue(maxOf(Color.blue(sky), Color.red(sky)) > maxOf(Color.blue(faded), Color.red(faded)) + 48)
        }
        val cover = frame.getPixel(poster.left.value.toInt() + 10, poster.top.value.toInt() + 10)
        assertTrue(Color.red(cover) > Color.green(cover) + 30)
        val still = compose.onNodeWithContentDescription(firstStill)
        for (width in listOf(360.dp, 320.dp)) {
            compose.runOnIdle { galleryWidth.value = width }
            val bounds = still.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals(first.left, bounds.left)
            assertTrue(bounds.right <= width - 16.dp, "Clipped screenshot at $width: $bounds")
            val expectedHeight = (bounds.right - bounds.left) * (9f / 16f)
            assertTrue(abs((bounds.bottom - bounds.top - expectedHeight).value) <= 0.5f)
        }
        val narrow = still.getUnclippedBoundsInRoot()
        still.performClick()
        compose.onNode(hasDialogTitle(firstStill)).assertIsDisplayed().performSemanticsAction(SemanticsActions.Dismiss)
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(narrow, still.assertIsDisplayed().getUnclippedBoundsInRoot())
        compose.onNodeWithText(more).performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(compose.onNodeWithText(details.description).getUnclippedBoundsInRoot().bottom > body.bottom)
        assertEquals(sky, capture().getPixel(8, 8))
    }

    @Test fun compactCardKeepsTheWholeRowForLabelledPlaybackWithOrWithoutAPoster() {
        val base = model(1, "Short")
        val posterUrl = mutableStateOf("")
        val card = base.copy(
            details = base.details.copy(episodeCount = 12, status = "ongoing"),
            showMarkPanel = false, episodeSummary = "Вышло 3 из 12", episodeAvailabilitySummary = "Доступно 1181",
            apiEpisodeCount = 12, downloadVideos = listOf(checkNotNull(base.watchVideo)), canDownload = true,
        )
        lateinit var labels: List<String>
        lateinit var status: String
        lateinit var count: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    labels = listOf(UiStringKey.Watch5af041, UiStringKey.Episodes, UiStringKey.Download,
                        UiStringKey.ShareAnimeLink).map { uiText(it) }
                    status = uiText(UiStringKey.Ongoing)
                    count = uiText(UiStringKey.EpisodeCount) + " 12"
                    Column(Modifier.requiredWidth(360.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card.copy(details = card.details.copy(posterUrl = posterUrl.value)),
                            actions = actions.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(360.dp, 800.dp),
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(card.details.title).assertDoesNotExist()
        compose.onNodeWithContentDescription(count).assertDoesNotExist()
        val progress = compose.onNodeWithText(checkNotNull(card.episodeAvailabilitySummary)).getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText(labels.first()).assertHasClickAction().getUnclippedBoundsInRoot()
        val (episodes, download, share) = labels.drop(1).map { control(it).getUnclippedBoundsInRoot() }
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val release = compose.onNodeWithText(status, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(play.left, compose.onNodeWithText(card.details.title).getUnclippedBoundsInRoot().left)
        assertTrue(year.top >= progress.bottom && release.bottom <= play.top)
        assertTrue(play.top >= year.bottom + 8.dp)
        assertEquals(year.left, play.left)
        assertPlaybackRow(play, episodes, 328)
        assertStripBelowPlayback(play, listOf(download, share), episodes)

        compose.runOnIdle { posterUrl.value = "fixture:poster" }
        val poster = compose.onNodeWithContentDescription(card.details.title).getUnclippedBoundsInRoot()
        val heading = assertTitleBesidePoster(card.details.title, poster)
        val metadata = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val watch = compose.onNodeWithText(labels.first()).getUnclippedBoundsInRoot()
        val shortcut = control(labels[1]).getUnclippedBoundsInRoot()
        val last = control(labels.last()).getUnclippedBoundsInRoot()
        assertTrue(watch.top >= maxOf(poster.bottom, metadata.bottom) + 8.dp)
        assertEquals(heading.left, metadata.left)
        assertEquals(play.left, watch.left)
        assertEquals(play.right, watch.right)
        assertPlaybackRow(watch, shortcut, 328)
        assertEquals(poster.left, watch.left)
        assertEquals(share.left, last.left)
        assertEquals(share.right, last.right)
        assertStripBelowPlayback(watch, listOf(control(labels[2]).getUnclippedBoundsInRoot(), last), shortcut)
    }

    @Test fun narrowPhoneKeepsEpisodesBesideLargeResumeAndWrapsTheStripIntoEvenRows() {
        val base = model(1, "Short")
        val video = checkNotNull(base.watchVideo)
        val title = "Заголовок в несколько строк на узком экране с полным названием последней главы"
        val card = base.copy(
            details = base.details.copy(title = title, posterUrl = "fixture:poster"),
            resumeTarget = HeroResumeTarget(video, 42_000L),
            downloadVideos = listOf(video), canDownload = true, hasWatchProgress = true,
        )
        var playback: Long? = null
        var jumped = false
        lateinit var resume: String
        lateinit var episodes: String
        lateinit var stripLabels: List<String>
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f),
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ShelfTheme {
                    resume = uiText(UiStringKey.Continue)
                    episodes = uiText(UiStringKey.Episodes)
                    stripLabels = listOf(
                        uiText(R.string.ux_choose_status), uiText(R.string.title_add_favorite),
                        uiText(UiStringKey.Download), uiText(R.string.title_community_directory),
                        uiText(UiStringKey.ShareAnimeLink), uiText(UiStringKey.ResetWatchProgress),
                    )
                    Column(Modifier.requiredWidth(320.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card,
                            actions = actions.copy(
                                onPlayVideoAt = { _, position -> playback = position },
                                onJumpEpisodes = { jumped = true },
                                onOpenMaterials = {},
                            ),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(320.dp, 844.dp, fontScale = 1.6f),
                        )
                    }
                }
            }
        }
        val poster = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        val heading = assertTitleBesidePoster(title, poster)
        val play = compose.onNodeWithText(resume).assertHasClickAction().getUnclippedBoundsInRoot()
        val shortcut = control(episodes).getUnclippedBoundsInRoot()
        val strip = stripLabels.map { control(it).getUnclippedBoundsInRoot() }
        val metadata = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        assertEquals(poster.left, metadata.left)
        assertTrue(metadata.top >= maxOf(poster.bottom, heading.bottom))
        assertTrue(play.top - metadata.bottom in 8.dp..18.dp)
        assertEquals(poster.left, play.left)
        assertPlaybackRow(play, shortcut, 296)
        assertStripBelowPlayback(play, strip, shortcut, rows = 3)
        compose.onNodeWithText(title).assertHasClickAction().performClick()
        val expanded = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        val moved = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        assertEquals(heading.top, expanded.top)
        assertEquals(poster.left, expanded.left)
        assertEquals(shortcut.right, expanded.right)
        assertEquals(poster.left, moved.left)
        assertTrue(moved.top >= expanded.bottom && moved.right == poster.right)
        val shiftedMetadata = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val shiftedPlay = compose.onNodeWithText(resume).getUnclippedBoundsInRoot()
        assertTrue(shiftedMetadata.top >= expanded.bottom && shiftedMetadata.left > moved.right)
        assertTrue(shiftedPlay.top >= maxOf(shiftedMetadata.bottom, moved.bottom) + 8.dp)
        compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(poster, compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot())
        assertEquals(play, compose.onNodeWithText(resume).getUnclippedBoundsInRoot())
        compose.onNodeWithText(resume).performScrollTo().performClick()
        control(episodes).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(42_000L, playback)
            assertTrue(jumped)
        }
    }

    @Test @Config(qualifiers = "w960dp-h720dp-land-mdpi")
    fun wideLayoutsKeepTheActionPanelOnTheLeftAndAlignThePosterToItsRows() {
        data class Window(val width: Int, val height: Int, val tv: Boolean = false, val scale: Float = 1f)
        val windows = listOf(
            Window(760, 600), Window(640, 360), Window(960, 540, tv = true),
            Window(360, 800), Window(360, 800, scale = 1.4f),
        )
        val current = mutableStateOf(windows.first())
        val base = model(1, "Short")
        val video = checkNotNull(base.watchVideo)
        val card = base.copy(
            details = base.details.copy(posterUrl = "fixture:poster"),
            downloadVideos = listOf(video), canDownload = true,
        )
        compose.setContent {
            val window = current.value
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = window.scale),
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ShelfTheme {
                    Column(Modifier.requiredWidth(window.width.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card,
                            actions = actions.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(
                                window.width.dp, window.height.dp, fontScale = window.scale, television = window.tv,
                            ),
                        )
                    }
                }
            }
        }
        for (window in windows) {
            compose.runOnIdle { current.value = window }
            val poster = compose.onNodeWithContentDescription(card.details.title).getUnclippedBoundsInRoot()
            val heading = compose.onNodeWithText(card.details.title).getUnclippedBoundsInRoot()
            val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
            val play = compose.onNodeWithText("Смотреть").assertHasClickAction().getUnclippedBoundsInRoot()
            val episodes = control("Серии").getUnclippedBoundsInRoot()
            val strip = listOf("Статус просмотра", "Добавить в любимые на сайте", "Скачать", "Поделиться").map {
                control(it).getUnclippedBoundsInRoot()
            }
            if (window.scale > 1f) {
                assertEquals(poster.left, year.left)
                assertTrue(year.top >= maxOf(heading.bottom, poster.bottom))
            } else {
                assertEquals(heading.left, year.left)
                assertTrue(year.top >= heading.bottom)
            }
            if (window.width == 360) {
                assertTitleBesidePoster(card.details.title, poster)
                assertPlaybackRow(play, episodes, 328)
                assertTrue(play.top - maxOf(poster.bottom, year.bottom) in 8.dp..18.dp)
                assertEquals(poster.left, play.left)
            } else {
                assertEquals(16.dp, heading.left)
                assertEquals(heading.left, year.left)
                assertEquals(heading.left, play.left)
                assertEquals(heading.top, poster.top)
                assertTrue(poster.left > maxOf(heading.right, year.right, play.right, episodes.right))
                assertTrue(abs((poster.bottom - poster.top - (poster.right - poster.left) * 1.5f).value) <= 1f)
                assertTrue(poster.right - poster.left <= 160.dp)
                assertPlaybackRow(play, episodes, minOf(352, window.width - 32))
                assertTrue(play.top - year.bottom in 8.dp..18.dp)
            }
            assertStripBelowPlayback(play, strip, episodes, rows = if (window.scale > 1f) 2 else 1)
            listOf("Статус", "Любимые", "Скачать", "Поделиться").forEach(::assertFullLabel)
            val overview = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
            if (window.width == 360) {
                assertEquals(poster.left, overview.left)
                assertTrue(overview.top >= maxOf(poster.bottom, strip.maxOf { it.bottom }))
            } else {
                assertEquals(play.left, overview.left)
                assertEquals(strip.maxOf { it.bottom }, poster.bottom)
                assertTrue(overview.top >= poster.bottom)
            }
            val body = compose.onNodeWithText(card.details.description).getUnclippedBoundsInRoot()
            assertEquals(overview.left, body.left)
            assertTrue(body.top >= overview.bottom)
        }
    }

    @Test @Config(qualifiers = "w760dp-h600dp-land-mdpi")
    fun widePosterBlocksRightAndReturnsThroughTheActionRow() {
        val base = model(1, "Short")
        val card = base.copy(details = base.details.copy(posterUrl = "fixture:poster"))
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    DetailsHeroLayout(
                        model = card,
                        actions = actions.copy(onJumpEpisodes = {}),
                        focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                        geometry = resolveDetailsHeroLayoutGeometry(760.dp, 600.dp, television = true),
                    )
                }
            }
        }
        val poster = control(card.details.title)
        val play = compose.onNodeWithText("Смотреть").assertHasClickAction()
        val episodes = control("Серии")
        assertTrue(poster.getUnclippedBoundsInRoot().left > play.getUnclippedBoundsInRoot().right)
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
        poster.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        poster.assertIsFocused().performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
        play.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        episodes.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        poster.assertIsFocused()
    }

    @Test @Config(qualifiers = "w900dp-h600dp-land-mdpi")
    fun remoteMovesFromPreviewToReadingAndBackWithoutAnExtraStop() {
        val text = (1..5).joinToString("\n") { "Line $it" }
        val base = model(1, text)
        val card = base.copy(details = base.details.copy(genreTags = listOf(FilterOption("Фэнтези", "1"))))
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card,
                            actions = actions,
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(900.dp, 600.dp, television = true),
                        )
                    }
                }
            }
        }
        val heading = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
        val genre = compose.onNodeWithText("Фэнтези").getUnclippedBoundsInRoot()
        assertTrue(genre.left >= heading.right && genre.top < heading.bottom)
        val synopsis = compose.onNodeWithText(text)
        synopsis.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        synopsis.assertIsFocused().assertHasNoClickAction().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Свернуть").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        synopsis.assertIsFocused().assertHasClickAction()
    }

    @Test fun phoneStripShowsShareWithProgressAndConfirmsResetSeparately() {
        val base = model(1, "Short")
        val mark = mutableStateOf(UserAnimeMark())
        val progress = mutableStateOf(true)
        val mode = mutableStateOf(SiteHistoryMode.Receive)
        var resets = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ClientApp(AppSettings(), ContentContext(base.auth.profile?.id), emptyMap(), base.details, mode.value, { _, _ -> }) {
                    DetailsHeroLayout(
                        model = base.copy(
                            animeMark = LoadState.Ready(mark.value), hasWatchProgress = progress.value,
                            canDownload = true,
                            downloadVideos = listOf(checkNotNull(base.watchVideo).copy(url = "https://example.test/1.mp4")),
                        ),
                        actions = actions.copy(
                            onOpenMaterials = {},
                            onSelectListMark = { mark.value = mark.value.copy(list = it) },
                            onToggleFavorite = { mark.value = mark.value.copy(isFavorite = !mark.value.isFavorite) },
                            onResetWatchProgress = { resets++; progress.value = false },
                        ),
                        focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                        geometry = resolveDetailsHeroLayoutGeometry(390.dp, 844.dp),
                    )
                }
            }
        }
        control("Статус просмотра").performClick()
        compose.onNodeWithText("Просмотрено").performClick()
        compose.runOnIdle { assertEquals(UserAnimeListMark.Watched, mark.value.list) }
        val status = control("Статус просмотра").fetchSemanticsNode().config
        assertEquals("Просмотрено", status[SemanticsProperties.StateDescription])
        control("Добавить в любимые на сайте").assertIsNotSelected().performClick()
        control("Убрать из любимых на сайте").assertIsSelected()
        compose.runOnIdle { assertTrue(mark.value.isFavorite) }
        control("Скачать").performClick()
        compose.onNode(hasDialogTitle("План загрузки")).assertExists()
        compose.onNode(hasText("Серия 1") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Выбрано 1 из 1", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNode(hasDialogTitle("План загрузки")).assertDoesNotExist()
        compose.onNodeWithContentDescription("Ещё").assertDoesNotExist()
        control("Материалы и обсуждения").assertIsDisplayed()
        control("Сбросить просмотр").assertIsDisplayed()
        fun checkShareChooser() {
            val chooser = checkNotNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals("https://ru.yummyani.me/catalog/item/${base.details.id}", send.getStringExtra(Intent.EXTRA_TEXT))
        }
        control("Поделиться").assertIsDisplayed().performTouchInput { click() }
        checkShareChooser()
        control("Сбросить просмотр").performClick()
        compose.onNode(hasDialogTitle("Сбросить просмотр")).assertExists()
        compose.onNodeWithText("Удалить прогресс всех серий этого аниме на устройстве и на сайте?").assertExists()
        compose.onNodeWithText("Отмена").performClick()
        compose.runOnIdle {
            assertEquals(0, resets)
            mode.value = SiteHistoryMode.Disabled
        }
        control("Сбросить просмотр").performClick()
        compose.onNodeWithText("Удалить прогресс всех серий этого аниме на этом устройстве?").assertExists()
        compose.onNode(hasText("Сбросить") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(1, resets) }
        compose.onNodeWithContentDescription("Сбросить просмотр").assertDoesNotExist()
        control("Поделиться").performClick()
        checkShareChooser()
        control("Убрать из любимых на сайте").assertIsSelected()
    }

    private fun landscape(width: Int, height: Int, sky: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 0f, height * .8f, sky, Color.rgb(255, 183, 135), Shader.TileMode.CLAMP,
        )
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = Color.rgb(255, 236, 190)
        canvas.drawCircle(width * .68f, height * .28f, minOf(width, height) * .13f, paint)
        listOf(Color.rgb(89, 80, 140), Color.rgb(38, 45, 80), Color.rgb(15, 23, 49)).forEachIndexed { i, color ->
            paint.color = color
            val ridge = Path().apply {
                moveTo(0f, height.toFloat())
                for (j in 0..8) {
                    lineTo(width * j / 8f, height * (.42f + .14f * i + .05f * ((j * 7 + i) % 4)))
                }
                lineTo(width.toFloat(), height.toFloat())
                close()
            }
            canvas.drawPath(ridge, paint)
        }
        return bitmap
    }

    @Test fun playbackSpansTheRowAboveMarksAndSynopsisExpandsPerAnime() {
        val long = (1..9).joinToString("\n") { "Line $it" }
        val description = mutableStateOf(long)
        val anime = mutableStateOf(1L)
        lateinit var more: String
        lateinit var less: String
        lateinit var status: String
        lateinit var favorite: String
        lateinit var share: String
        lateinit var watch: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    more = uiText(R.string.mobile_synopsis_expand)
                    less = uiText(R.string.mobile_synopsis_collapse)
                    status = uiText(R.string.ux_choose_status)
                    favorite = uiText(R.string.title_add_favorite)
                    share = uiText(UiStringKey.ShareAnimeLink)
                    watch = uiText(UiStringKey.Watch5af041)
                    Column(Modifier.requiredWidth(390.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = model(anime.value, description.value),
                            actions = actions,
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(390.dp, 844.dp, hasArtwork = true),
                        )
                    }
                }
            }
        }
        val first = control(status).getUnclippedBoundsInRoot()
        val mark = control(favorite).getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText(watch).assertHasClickAction().getUnclippedBoundsInRoot()
        val last = control(share).getUnclippedBoundsInRoot()
        assertEquals(16.dp, play.left)
        assertEquals(374.dp, play.right)
        assertStripBelowPlayback(play, listOf(first, mark, last))
        val paragraph = compose.onNodeWithText(long, useUnmergedTree = true)
        fun body() = paragraph.getUnclippedBoundsInRoot()
        val collapsed = body()
        val disclosure = compose.onNodeWithText(more, useUnmergedTree = true)
        val preview = compose.onNodeWithText(long).assertHasClickAction().getUnclippedBoundsInRoot()
        assertEquals(preview, compose.onNodeWithText(more).assertHasClickAction().getUnclippedBoundsInRoot())
        assertTrue(compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot().bottom <= collapsed.top)
        assertEquals(play.left, preview.left)
        assertTrue(preview.right <= play.right && preview.bottom - collapsed.bottom >= 48.dp)
        assertEquals(play.left, collapsed.left)
        assertEquals(play.right, collapsed.right)
        assertTrue(collapsed.top >= last.bottom && disclosure.getUnclippedBoundsInRoot().top >= collapsed.bottom)
        paragraph.performTouchInput { click(percentOffset(0.95f, 0.2f)) }
        assertTrue(body().bottom > collapsed.bottom)
        compose.onNodeWithText(long).assertHasNoClickAction()
        paragraph.performTouchInput { click() }
        val collapse = compose.onNodeWithText(less).assertHasClickAction()
        assertTrue(collapse.getUnclippedBoundsInRoot().top >= body().bottom)
        assertEquals(play, compose.onNodeWithText(watch).getUnclippedBoundsInRoot())
        collapse.performClick()
        assertEquals(collapsed, body())
        disclosure.performTouchInput { click() }
        collapse.assertExists()
        compose.runOnIdle { anime.value = 2L }
        assertEquals(collapsed, body())
        compose.onNodeWithText(more).assertHasClickAction()
        compose.runOnIdle { description.value = "Short" }
        compose.onNodeWithText("Short").assertHasNoClickAction()
        compose.onNodeWithText(more).assertDoesNotExist()
        compose.onNodeWithText(less).assertDoesNotExist()
        compose.onNodeWithText("Об аниме").assertExists()
    }

    private val actions = DetailsHeroActions(
        onOpenLogin = {}, onTitleCatalog = { _, _ -> },
        onSelectListMark = {}, onToggleFavorite = {}, onRetry = {}, onSetAnimeRating = {},
        onPlayVideo = {}, onPlayVideoAt = { _, _ -> }, onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
        onDownloadAllVideos = {}, onRegisterModalInputActionHandler = {}, onResetWatchProgress = {},
    )

    private fun model(id: Long, description: String) = DetailsHeroModel(
        details = AnimeDetails(
            id = id, title = "Fixture", otherTitles = emptyList(), description = description, posterUrl = "",
            backdropUrl = null, year = 2025, rating = 8.5, views = 100, status = "", type = "TV", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 1,
            episodeCount = 1, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
            studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
            translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
        ),
        interactive = true, activeFocusRequestNonce = 0L,
        watchVideo = VideoVariant(
            id = 1, animeId = id, player = "Fixture", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = null, views = 0,
        ),
        resumeTarget = null, downloadVideos = emptyList(), downloadedSummary = null, episodeSummary = "",
        apiEpisodeCount = 1, auth = AuthUiState(profile = UserProfile(1, "Local", "")), animeMark = LoadState.Ready(null),
        detailsExtras = LoadState.Loading, showMarkPanel = true, showHeroRating = false,
        defaultDownloadQuality = PreferredQuality.Auto, canDownload = false, hasWatchProgress = false,
    )
}
