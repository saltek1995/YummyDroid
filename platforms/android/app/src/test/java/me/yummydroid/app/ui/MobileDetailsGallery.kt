package me.yummydroid.app.ui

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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
import me.yummydroid.app.R
import me.yummydroid.app.data.AppAppearance

internal class MobileDetailsGallery(
    private val compose: ComposeContentTestRule,
    private val card: DetailsHeroModel,
    private val actions: DetailsHeroActions,
) {
    private val details = card.details
    private val layout = MobileDetailsAssertions(compose)
    private lateinit var root: View
    private lateinit var more: String
    private lateinit var episodes: String
    private lateinit var watch: String
    private lateinit var stripLabels: List<String>
    private lateinit var firstStill: String
    private val galleryWidth = mutableStateOf(390.dp)

    fun capture(appearance: AppAppearance) {
        showGallery(appearance)
        compose.mainClock.advanceTimeBy(500)
        val bounds = checkGalleryLayout()
        val sky = checkArtwork(appearance, bounds.poster)
        checkStill(bounds.firstStill)
        compose.onNodeWithText(more).performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(compose.onNodeWithText(details.description).getUnclippedBoundsInRoot().bottom > bounds.body.bottom)
        assertEquals(sky, captureFrame().getPixel(8, 8))
    }

    @Suppress("DEPRECATION") // Scope the fixture loader to this composition, leaving the app singleton alone.
    private fun showGallery(appearance: AppAppearance) {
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
    }

    private fun captureFrame() = compose.runOnIdle {
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    private data class GalleryBounds(val poster: DpRect, val firstStill: DpRect, val body: DpRect)

    private fun checkGalleryLayout(): GalleryBounds {
        val poster = compose.onNodeWithContentDescription(details.title).getUnclippedBoundsInRoot()
        val heading = layout.assertTitleBesidePoster(details.title, poster)
        val play = compose.onNodeWithText(watch).assertHasClickAction().getUnclippedBoundsInRoot()
        val shortcut = layout.control(episodes).getUnclippedBoundsInRoot()
        val strip = stripLabels.map { layout.control(it).getUnclippedBoundsInRoot() }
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
        layout.assertPlaybackRow(play, shortcut, 358)
        layout.assertStripBelowPlayback(play, strip, shortcut)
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
        return GalleryBounds(poster, first, body)
    }

    private fun checkArtwork(appearance: AppAppearance, poster: DpRect): Int {
        val frame = captureFrame()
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
        return sky
    }

    private fun checkStill(first: DpRect) {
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
}
