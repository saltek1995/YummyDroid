package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.graphics.ColorUtils
import androidx.core.view.DisplayCutoutCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.R as Media3R
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.ui.theme.YummyRadii
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], application = Application::class, qualifiers = "w360dp-h640dp-port-mdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerControlsLayoutTest {
    private val windows = listOf(
        360 to 800, 800 to 360, 320 to 320, 800 to 800, 240 to 640, 640 to 240,
        411 to 914, 960 to 540, 492 to 246, 1280 to 360, 360 to 1280, 1280 to 960, 960 to 1280,
    )

    @Test
    fun resizingKeepsControlSizesSpacingAndEdgeAnchors() = verifyGeometry()

    @Test
    fun nativeAndComposeActionsUseTheSameRadius() = withPlayer { player, _, _ ->
        val radius = player.resources.getDimension(R.dimen.yummy_action_corner_radius)
        assertEquals(YummyRadii.action.value * player.resources.displayMetrics.density, radius, 0.1f)
    }

    @Test
    fun episodeMetadataStaysReadableOverWhiteVideo() = withPlayer { player, resize, _ ->
        val header = player.findViewById<View>(R.id.yummy_player_top_bar)
        val subtitle = player.findViewById<TextView>(R.id.yummy_player_subtitle)
        subtitle.text = "Озвучка студии · Источник · Серия 123 из 125"
        for (width in listOf(240, 360, 800)) {
            resize(width, 420)
            val bitmap = Bitmap.createBitmap(header.width, header.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            header.draw(Canvas(bitmap))
            val bounds = player.bounds(subtitle)
            // Sample the gradient outside the text, at the baseline of its final line.
            val y = bounds.top - player.bounds(header).top + subtitle.layout.getLineBaseline(subtitle.lineCount - 1)
            val contrast = ColorUtils.calculateContrast(subtitle.currentTextColor, bitmap.getPixel(header.width - 2, y))
            assertTrue(contrast >= 4.5, "Subtitle contrast at ${width}dp: $contrast")
        }
    }

    @Test
    @Config(sdk = [35])
    fun controlsFollowCutoutsAndTransientBarsWithoutShrinkingVideo() = withPlayer { player, resize, px ->
        val viewport = player.findViewById<View>(R.id.yummy_player_controls_viewport)
        for ((width, height, cutout) in listOf(
            Triple(800, 360, Insets.of(48, 0, 0, 0)),
            Triple(1280, 320, Insets.of(0, 0, 48, 0)),
            Triple(360, 800, Insets.of(0, 32, 0, 0)),
            Triple(600, 600, Insets.NONE),
        )) {
            // Finish the activity's initial edge-to-edge inset dispatch before injecting the test window.
            resize(width, height)
            for (bars in listOf(Insets.of(0, 16, 0, 24), Insets.of(0, 16, 0, 0), Insets.NONE)) {
                val insets = WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.displayCutout(), cutout)
                    .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
                    .build()
                ViewCompat.dispatchApplyWindowInsets(viewport, insets)
                resize(width, height)
                val header = player.bounds(player.findViewById(R.id.yummy_player_top_bar))
                val footer = player.bounds(player.findViewById(Media3R.id.exo_bottom_bar))
                assertEquals(px(width), viewport.width)
                assertEquals(px(height), viewport.height)
                assertEquals(cutout.left, header.left)
                assertEquals(maxOf(bars.top, cutout.top), header.top)
                assertEquals(px(width) - cutout.right, footer.right)
                assertEquals(px(height) - bars.bottom, footer.bottom)
            }
        }
    }

    @Test
    @Config(sdk = [35])
    fun cameraOnlyMovesControlsInItsOwnRowAndRotationRestoresThem() = withPlayer { player, resize, _ ->
        val viewport = player.findViewById<View>(R.id.yummy_player_controls_viewport)
        val back = player.findViewById<View>(R.id.yummy_player_back)
        val title = player.findViewById<View>(R.id.yummy_player_title)
        val play = player.findViewById<View>(Media3R.id.exo_play_pause)
        val timeline = player.findViewById<View>(Media3R.id.exo_progress)
        fun camera(insets: Rect, rect: Rect?) {
            val bounds = rect?.let { DisplayCutoutCompat(insets, listOf(it)) }
            ViewCompat.dispatchApplyWindowInsets(viewport, WindowInsetsCompat.Builder()
                .setDisplayCutout(bounds).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build())
            resize(800, 360)
        }
        resize(800, 360)
        camera(Rect(), null)
        val original = listOf(back, title, play, timeline).map { player.bounds(it) }
        for (right in listOf(false, true)) {
            val insets = if (right) Rect(0, 0, 48, 0) else Rect(48, 0, 0, 0)
            val x = if (right) 752 else 0
            camera(insets, Rect(x, 145, x + 48, 195))
            assertEquals(original, listOf(back, title, play, timeline).map { player.bounds(it) })
            camera(insets, Rect(x, 0, x + 48, 50))
            if (right) assertTrue(player.bounds(title).right <= x) else assertTrue(player.bounds(back).left >= 48)
            assertEquals(original[2], player.bounds(play))
            assertEquals(original[3], player.bounds(timeline))
        }
        camera(Rect(0, 48, 0, 0), Rect(376, 0, 424, 48))
        assertTrue(player.bounds(title).top >= 48)
        assertEquals(original[0], player.bounds(back))
        assertEquals(original[2], player.bounds(play))
        camera(Rect(0, 48, 0, 0), Rect(0, 0, 700, 48))
        assertTrue(player.bounds(back).top >= 48)
        camera(Rect(0, 0, 48, 0), Rect(752, 278, 800, 323))
        assertTrue(player.bounds(timeline).right < original[3].right)
        assertEquals(original[2], player.bounds(play))
        camera(Rect(), null)
        assertEquals(original, listOf(back, title, play, timeline).map { player.bounds(it) })
    }

    @Test
    @Config(qualifiers = "sw600dp-w800dp-h1280dp-port-xhdpi")
    fun tabletDensityKeepsTheSameDpGeometry() = verifyGeometry()

    @Test
    @Config(qualifiers = "w492dp-h246dp-land-260dpi")
    fun fractionalDensityKeepsGeometryStable() = verifyGeometry()

    private fun verifyGeometry() = withPlayer { player, resize, px ->
        for ((width, height) in windows) {
            resize(width, height)
            val play = player.findViewById<View>(Media3R.id.exo_play_pause)
            val previous = player.findViewById<View>(R.id.yummy_episode_previous)
            val next = player.findViewById<View>(R.id.yummy_episode_next)
            assertEquals(px(48), play.width)
            assertEquals(px(48), play.height)
            for (button in listOf(previous, next, player.findViewById(R.id.yummy_player_back))) {
                assertEquals(px(48), button.width)
                assertEquals(px(48), button.height)
            }
            val playBounds = player.bounds(play)
            val distance = px(48) + ((player.width - 5 * px(48)) / 2).coerceIn(0, px(4))
            assertTrue(abs(distance - (playBounds.centerX() - player.bounds(previous).centerX())) <= 1)
            assertTrue(abs(distance - (player.bounds(next).centerX() - playBounds.centerX())) <= 1)
            assertTrue(abs(player.width / 2 - playBounds.centerX()) <= 1)
            val header = player.bounds(player.findViewById(R.id.yummy_player_top_bar))
            val footer = player.bounds(player.findViewById(Media3R.id.exo_bottom_bar))
            assertEquals(0, header.top)
            assertTrue(header.height() >= px(56))
            assertEquals(player.height, footer.bottom)
            assertTrue(footer.height() >= px(88))
            val title = player.findViewById<TextView>(R.id.yummy_player_title)
            val subtitle = player.findViewById<TextView>(R.id.yummy_player_subtitle)
            assertTrue(title.lineCount in 1..2)
            if (width <= 360) assertTrue(title.lineCount > 1,
                "Long title must wrap at ${width}x$height")
            assertTrue(player.bounds(title).top >= header.top && player.bounds(title).bottom <= header.bottom)
            assertTrue(player.bounds(subtitle).top >= header.top && player.bounds(subtitle).bottom <= header.bottom)
            assertTrue(title.height < header.height(), "Title must keep its natural height")
            for (button in listOf(previous, play, next)) {
                val bounds = player.bounds(button)
                assertTrue(bounds.left >= 0 && bounds.right <= player.width)
                assertTrue(footer.contains(bounds))
                assertTrue(bounds.top >= player.bounds(player.findViewById(R.id.yummy_player_timeline_row)).bottom)
            }
        }
    }

    @Test
    fun fullControlsReplaceWatchWithSkipInTheSameRightHandSlot() = verifySkipPresentation()

    @Test
    @Config(qualifiers = "w492dp-h246dp-land-260dpi")
    fun fractionalDensityKeepsSkipInTheWatchSlot() = verifySkipPresentation()

    @Test
    fun skipClearsHeaderWithAllActionsOnAShortWindow() = withPlayer { player, resize, _ ->
        playerActionIds.forEach { player.findViewById<View>(it)?.visibility = View.VISIBLE }
        player.findViewById<TextView>(Media3R.id.exo_position).text = "123:45"
        player.findViewById<TextView>(Media3R.id.exo_duration).text = "678:90"
        player.findViewById<TextView>(R.id.yummy_skip_skip).text = "Пропустить (5)"
        player.setSkipControlsActive(true)
        player.setSkipOnlyControllerMode(false)
        resize(492, 246)
        val skip = player.bounds(player.findViewById(R.id.yummy_skip_skip))
        assertFalse(Rect.intersects(skip, player.bounds(player.findViewById(R.id.yummy_player_top_bar))))
        assertFalse(Rect.intersects(skip, player.bounds(player.findViewById(Media3R.id.exo_bottom_bar))))
    }

    @Test
    fun largeMetadataLeavesRoomForSkipAndExpandsAgainAfterResize() = withPlayer { player, resize, px ->
        val title = player.findViewById<TextView>(R.id.yummy_player_title)
        val subtitle = player.findViewById<TextView>(R.id.yummy_player_subtitle)
        subtitle.text = "Озвучка студии · Источник · Серия 123 из 125 ".repeat(3)
        player.setSkipControlsActive(true)
        player.setSkipOnlyControllerMode(false)
        val viewport = player.findViewById<View>(R.id.yummy_player_controls_viewport)
        viewport.setPadding(0, px(8), 0, px(8))
        for (scale in listOf(1.3f, 2f)) {
            title.textSize = 16f * scale
            subtitle.textSize = 13f * scale
            resize(492, 246)
            val skip = player.bounds(player.findViewById(R.id.yummy_skip_skip))
            val header = player.bounds(player.findViewById(R.id.yummy_player_top_bar))
            assertTrue(header.bottom <= skip.top)
            assertTrue(skip.bottom <= player.bounds(player.findViewById(Media3R.id.exo_bottom_bar)).top)
            assertTrue(header.contains(player.bounds(subtitle)) && subtitle.height >= subtitle.lineHeight - px(2),
                "At $scale: header=$header title=${player.bounds(title)} subtitle=${player.bounds(subtitle)} line=${subtitle.lineHeight} skip=$skip")
            resize(492, 640)
            assertEquals(2, title.lineCount)
        }
    }

    private fun verifySkipPresentation() = withPlayer { player, resize, px ->
        val skip = player.findViewById<TextView>(R.id.yummy_skip_skip)
        val watch = player.findViewById<TextView>(R.id.yummy_skip_watch)
        skip.text = "Пропустить (5)"
        watch.text = "Смотреть"
        player.setSkipControlsActive(true)
        for ((width, height) in listOf(320 to 360, 492 to 246, 640 to 320)) {
            player.setSkipOnlyControllerMode(true)
            resize(width, height)
            assertEquals(View.VISIBLE, skip.visibility)
            assertEquals(View.VISIBLE, watch.visibility)
            val watchBounds = player.bounds(watch)
            val floatingSkipBounds = player.bounds(skip)
            assertFalse(Rect.intersects(floatingSkipBounds, watchBounds))
            assertTrue(floatingSkipBounds.left >= 0 && floatingSkipBounds.top >= 0)
            assertEquals(player.width - px(14), watchBounds.right)

            player.setSkipOnlyControllerMode(false)
            resize(width, height)
            assertEquals(View.GONE, watch.visibility)
            assertFalse(watch.isEnabled || watch.isFocusable || watch.isClickable)
            val skipBounds = player.bounds(skip)
            assertEquals(watchBounds.right, skipBounds.right,
                "Skip must occupy Watch's right-hand slot at ${width}x$height")
            assertEquals(watchBounds.bottom, skipBounds.bottom)
            assertEquals(px(48), skip.height)
            for (id in listOf(R.id.yummy_episode_previous, Media3R.id.exo_play_pause, R.id.yummy_episode_next,
                R.id.yummy_player_top_bar, Media3R.id.exo_bottom_bar)) {
                assertFalse(Rect.intersects(skipBounds, player.bounds(player.findViewById(id))),
                    "Skip overlaps $id at ${width}x$height: $skipBounds")
            }
        }
    }

    @Test
    fun playPauseStaysCenteredWithAnyCombinationOfEpisodeButtons() = withPlayer { player, resize, _ ->
        val play = player.findViewById<View>(Media3R.id.exo_play_pause)
        val previous = player.findViewById<View>(R.id.yummy_episode_previous)
        val next = player.findViewById<View>(R.id.yummy_episode_next)
        for ((width, height) in windows) {
            for ((before, after) in listOf(
                View.GONE to View.VISIBLE, View.VISIBLE to View.VISIBLE,
                View.VISIBLE to View.GONE, View.GONE to View.GONE,
            )) {
                previous.visibility = before
                next.visibility = after
                resize(width, height)
                val bounds = player.bounds(play)
                assertTrue(abs(player.width - bounds.left - bounds.right) <= 1,
                    "Play/Pause at ${width}x$height, previous=$before next=$after: $bounds")
                if (before == View.VISIBLE) assertTrue(player.bounds(previous).right <= bounds.left)
                if (after == View.VISIBLE) assertTrue(player.bounds(next).left >= bounds.right)
            }
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun footerNavigationConnectsTransportToSettingsAndTimeline() = withPlayer { player, resize, _ ->
        playerActionIds.forEach { player.findViewById<View>(it).visibility = View.VISIBLE }
        val next = player.findViewById<View>(R.id.yummy_episode_next)
        val episodes = player.findViewById<View>(R.id.yummy_player_episodes)
        val timeline = player.findViewById<View>(Media3R.id.exo_progress)
        resize(960, 540)
        val bounds = listOf(next, episodes, timeline).map { checkNotNull(it.playerVisibleFocusBounds()) }
        assertEquals(episodes.id, playerFocusDirectionalTarget(bounds, next.id, PlayerFocusDirection.Right))
        assertEquals(next.id, playerFocusDirectionalTarget(bounds, episodes.id, PlayerFocusDirection.Left))
        assertEquals(timeline.id, playerFocusDirectionalTarget(bounds, next.id, PlayerFocusDirection.Up))
    }

    @Test
    fun overflowShowsSubtitleProgressWithoutActivatingAnotherControl() = withPlayer { player, resize, _ ->
        var selected = false
        playerActionIds.forEach { id ->
            val action = player.findViewById<View>(id)
            action.visibility = if (id == R.id.yummy_player_subtitles || id == R.id.yummy_player_speed) View.VISIBLE else View.GONE
            action.isEnabled = true
            action.contentDescription = if (id == R.id.yummy_player_subtitles) "Loading subtitles" else "Speed"
            action.setOnClickListener { selected = true }
            action.isClickable = id != R.id.yummy_player_subtitles
        }
        resize(320, 240)
        assertTrue(player.findViewById<View>(R.id.yummy_player_more).performClick())
        assertTrue(player.hasPlayerPopupMenu())
        assertTrue(player.handlePlayerPopupInput(InputAction.Confirm))
        assertFalse(selected)
    }

    @Test
    fun moreOpensTheOriginalSelectorWithAVisibleAnchor() = withPlayer { player, resize, _ ->
        val more = player.findViewById<View>(R.id.yummy_player_more)
        var selected = false
        playerActionIds.forEach { id ->
            val action = player.findViewById<View>(id)
            action.visibility = View.VISIBLE
            action.isEnabled = true
            action.setOnClickListener {
                assertEquals(more, it.popupSource())
                val popup = PopupMenu(it.context, it)
                popup.menu.add(0, 0, 0, "Test")
                popup.setOnMenuItemClickListener { selected = true; true }
                popup.show()
            }
        }
        resize(320, 240)
        assertTrue(more.isShown && more.performClick())
        assertTrue(player.hasPlayerPopupMenu())
        assertTrue(player.handlePlayerPopupInput(InputAction.Confirm))
        assertTrue(player.hasPlayerPopupMenu())
        assertTrue(player.handlePlayerPopupInput(InputAction.Confirm))
        assertTrue(selected)
        assertFalse(player.hasPlayerPopupMenu())
    }

    @Test
    fun hidingWatchTransfersItsFocusToSkip() = withPlayer { player, resize, _ ->
        player.setSkipControlsActive(true)
        player.setSkipOnlyControllerMode(true)
        resize(640, 320)
        val watch = player.findViewById<View>(R.id.yummy_skip_watch)
        val skip = player.findViewById<View>(R.id.yummy_skip_skip)
        watch.isFocusableInTouchMode = true
        skip.isFocusableInTouchMode = true
        assertTrue(watch.requestFocus())
        player.setSkipOnlyControllerMode(false)
        assertTrue(skip.hasFocus())
        assertFalse(watch.hasFocus())
        player.setSkipControlsActive(false)
        assertEquals(View.GONE, player.findViewById<View>(R.id.yummy_skip_controls).visibility)
    }

    @Test
    fun stackedFloatingActionsFollowVerticalDpadNavigation() = withPlayer { player, resize, _ ->
        player.setSkipControlsActive(true)
        player.setSkipOnlyControllerMode(true)
        resize(240, 640)
        val skip = player.findViewById<View>(R.id.yummy_skip_skip)
        val watch = player.findViewById<View>(R.id.yummy_skip_watch)
        skip.isFocusableInTouchMode = true
        watch.isFocusableInTouchMode = true
        assertTrue(skip.requestFocus())
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Down)))
        assertTrue(watch.hasFocus())
        assertTrue(player.isSkipOnlyControllerMode())
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Up)))
        assertTrue(skip.hasFocus())

        resize(640, 320)
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Down)))
        assertFalse(player.isSkipOnlyControllerMode())
        assertEquals(View.GONE, watch.visibility)
    }

    @Test
    fun openingAndEndingKeepOnlySkipWhenControlsReopenAfterWatching() = withPlayer { player, resize, _ ->
        for (kind in listOf(VideoSkipKind.Opening, VideoSkipKind.Ending)) {
            val segment = VideoSkipSegment(kind, 0L, 90_000L)
            val prompt = ActiveSkipPrompt(segment.key, segment)
            player.setTag(R.id.yummy_player_active_skip_key, prompt.key)
            player.setTag(R.id.yummy_player_active_skip_segment, prompt)
            player.setSkipControlsActive(true)
            player.setSkipOnlyControllerMode(true)
            player.showPlayerControls()
            resize(640, 320)
            assertEquals(View.VISIBLE, player.findViewById<View>(R.id.yummy_skip_watch).visibility)

            player.hidePlayerControls()
            player.showPlayerControls()
            resize(640, 320)
            assertEquals(View.GONE, player.findViewById<View>(R.id.yummy_skip_watch).visibility)
            assertEquals(View.VISIBLE, player.findViewById<View>(R.id.yummy_skip_skip).visibility)
            assertTrue(player.findViewById<View>(R.id.yummy_skip_skip).isClickable)
            assertEquals(prompt.key, player.tagValue<ActiveSkipPrompt>(R.id.yummy_player_active_skip_segment)?.key)
        }
    }

    @Test
    fun reschedulingAutoHideInvalidatesThePreviousTimer() = withPlayer { player, _, _ ->
        val playback = ExoPlayer.Builder(player.context).build()
        try {
            player.player = playback
            val tag = R.id.yummy_player_controls_auto_hide_runnable
            player.showPlayerControls()
            assertTrue(player.tagValue<Runnable>(tag) == null)
            playback.play()
            player.showPlayerControls()
            val oldTimer = checkNotNull(player.tagValue<Runnable>(tag))
            player.showPlayerControls()
            val newTimer = checkNotNull(player.tagValue<Runnable>(tag))
            oldTimer.run()
            assertTrue(player.hasVisiblePlayerControls())
            assertTrue(player.tagValue<Runnable>(tag) === newTimer)
            newTimer.run()
            assertFalse(player.hasVisiblePlayerControls())
        } finally {
            player.player = null
            playback.release()
        }
    }

    @Test
    fun automaticHidingRestoresBothFloatingActions() = withPlayer { player, resize, _ ->
        val segment = VideoSkipSegment(VideoSkipKind.Opening, 0L, 90_000L)
        val prompt = ActiveSkipPrompt(segment.key, segment)
        player.setTag(R.id.yummy_player_active_skip_key, prompt.key)
        player.setTag(R.id.yummy_player_active_skip_segment, prompt)
        player.setSkipControlsActive(true)
        player.setSkipOnlyControllerMode(false)
        resize(640, 320)
        assertEquals(View.GONE, player.findViewById<View>(R.id.yummy_skip_watch).visibility)
        player.autoHidePlayerControls()
        resize(640, 320)
        assertTrue(player.isSkipOnlyControllerMode())
        assertEquals(View.VISIBLE, player.findViewById<View>(R.id.yummy_skip_watch).visibility)
    }

    private fun PlayerView.bounds(view: View): Rect = Rect(0, 0, view.width, view.height).also {
        val playerLocation = IntArray(2)
        val viewLocation = IntArray(2)
        getLocationOnScreen(playerLocation)
        view.getLocationOnScreen(viewLocation)
        it.offset(viewLocation[0] - playerLocation[0], viewLocation[1] - playerLocation[1])
    }

    private fun withPlayer(block: (PlayerView, (Int, Int) -> Unit, (Int) -> Int) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val themed = ContextThemeWrapper(activity, R.style.Theme_YummyDroid_Player)
            val player = LayoutInflater.from(themed).inflate(R.layout.yummy_player_view, null) as PlayerView
            activity.setContentView(player)
            player.setControllerAnimationEnabled(false)
            player.showPlayerControls()
            player.findViewById<TextView>(R.id.yummy_player_title).text = "Длинное название аниме ".repeat(10)
            player.findViewById<TextView>(R.id.yummy_player_subtitle).text = "AniLibria · Серия 1 из 12"
            val density = themed.resources.displayMetrics.density
            val px: (Int) -> Int = { (it * density).roundToInt() }
            val resize: (Int, Int) -> Unit = { width, height ->
                repeat(2) {
                    shadowOf(Looper.getMainLooper()).idle()
                    player.measure(View.MeasureSpec.makeMeasureSpec(px(width), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(px(height), View.MeasureSpec.EXACTLY))
                    player.layout(0, 0, px(width), px(height))
                }
            }
            block(player, resize, px)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
