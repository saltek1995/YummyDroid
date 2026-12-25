package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import androidx.media3.ui.PlayerView
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.R
import me.yummydroid.app.LoadState
import me.yummydroid.app.cvhSourceVideo
import me.yummydroid.app.kodikSourceVideo
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerPopupRefreshTest {
    @Test
    fun missingYoutubeHandlerLeavesPlaybackAlone() = withPlayer { player ->
        val context = object : ContextWrapper(player.context) {
            override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
        }
        val video = cvhSourceVideo().copy(player = "YouTube", url = "https://youtu.be/m5CO8P0E-RM")
        context.openYouTube(video) { error("Do not pause after launch failure") }
        assertEquals(context.getString(R.string.ui_could_not_open_the_site),
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun youtubeMenuSelectionsOpenExternalLinkWithoutStartingInternalSelection() = withPlayer { player ->
        val current = cvhSourceVideo()
        val external = current.copy(player = "Плеер YouTube", url = "https://youtube.com/embed/m5CO8P0E-RM?list=PLabc")
        val activity = shadowOf(player.context as Activity)
        var opened = 0
        val unexpected = { error("External link must not start a player load") }
        fun selectSecond() {
            assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Down)))
            assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm)))
            shadowOf(Looper.getMainLooper()).idle()
            val intent = checkNotNull(activity.nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://www.youtube.com/watch?v=m5CO8P0E-RM&list=PLabc", intent.dataString)
            assertEquals(null, intent.`package`)
            assertEquals(null, activity.nextStartedActivity)
        }
        prepareSourcePopup(
            player.findViewById(R.id.yummy_player_source),
            listOf(SourceOption("cvh", "CVH", current), SourceOption("yt", "YouTube", external)),
            "cvh", onPlaybackSelectionStarted = unexpected, onExternalOpened = { opened++ },
        ) { unexpected() }.show()
        selectSecond()
        prepareVoicePopup(
            player.findViewById(R.id.yummy_player_voice),
            listOf(
                PlayerVoiceSelectionOption("a", "Voice A", current.groupKey, current),
                PlayerVoiceSelectionOption("b", "Voice B", external.groupKey, external),
            ),
            "a", onPlaybackSelectionStarted = unexpected, onExternalOpened = { opened++ },
        ) { _, _ -> unexpected() }.show()
        selectSecond()
        assertEquals(2, opened)
    }

    @Test
    fun hardwarePauseAndPlayLeaveOpenMenuIntact() = withPlayer { player ->
        val popup = PopupMenu(player.context, player.findViewById<View>(R.id.yummy_player_source))
        popup.menu.add(0, 1, 0, "CVH")
        popup.show()
        val calls = mutableListOf<String>()
        for (action in listOf(InputAction.Pause, InputAction.Play)) {
            assertTrue(player.handleRemoteInputAction(
                InputActionEvent(action),
                onRequestPlay = { calls += "play" },
                onPausePlayback = { calls += "pause" },
            ))
            assertTrue(player.hasPlayerPopupMenu())
        }
        assertEquals(listOf("pause", "play"), calls)
    }

    @Test
    fun jumpUsesActualEpisodeNumbersAcrossMissingAndSpecialEpisodes() {
        val videos = listOf("1", "3", "12.5", "220").map { cvhSourceVideo().copy(episode = it) }
        assertEquals(3, episodeJumpIndex(videos, "220"))
        assertEquals(2, episodeJumpIndex(videos, "12,5"))
        assertEquals(null, episodeJumpIndex(videos, "2"))
        assertEquals(null, episodeJumpIndex(videos, ""))
    }

    @Test
    fun outsideTapAndAccessibilityClickDismissWithoutSelecting() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_source)
        val popup = PopupMenu(player.context, anchor)
        popup.menu.add(0, 1, 0, "CVH")
        var selections = 0
        popup.setOnMenuItemClickListener {
            selections++
            true
        }
        val host = player.ensurePlayerPopupHost()
        fun outside(action: Int) {
            val event = MotionEvent.obtain(0L, 10L, action, -1f, -1f, 0)
            try {
                assertTrue(host.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }

        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            popup.show()
            outside(MotionEvent.ACTION_DOWN)
            assertTrue(player.hasPlayerPopupMenu())
            outside(end)
            assertEquals(false, player.hasPlayerPopupMenu())
        }
        popup.show()
        assertTrue(host.performClick())
        assertEquals(false, player.hasPlayerPopupMenu())
        assertEquals(0, selections)
    }

    @Test
    fun episodeButtonPicksDirectlyAndHidesWhenSourceHasOneEpisode() = withPlayer { player ->
        val current = cvhSourceVideo()
        val next = current.copy(id = current.id + 1, episode = "6", index = current.index + 1)
        val otherSource = kodikSourceVideo()
        val videos = listOf(current, next, otherSource)
        val button = player.findViewById<View>(R.id.yummy_player_episodes)
        var selected: Long? = null
        fun bind(video: VideoVariant) {
            player.bindPlayerEpisodeListControl(video, videos, defaultPlayerControlTexts, {}) { selected = it.id }
        }

        bind(current)
        assertEquals(View.VISIBLE, button.visibility)
        button.performClick()
        assertTrue(player.hasPlayerPopupMenu())
        player.handleRemoteInputAction(InputActionEvent(InputAction.Down))
        player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(next.id, selected)

        bind(otherSource)
        assertEquals(View.GONE, button.visibility)
        assertEquals(false, player.hasPlayerPopupMenu())
    }

    @Test
    fun workingSourceCanBeSelectedWhileReplacementIsPending() = withPlayer { player ->
        val working = cvhSourceVideo()
        val pending = kodikSourceVideo()
        val retained = RetainedReadyPlayback(
            ResolvedVideoStream("https://working.test/master.m3u8", null, emptyMap()),
            working, 42_000L, PreferredQuality.Auto,
        )
        val presentation = buildPlayerScreenPresentation(
            video = pending,
            startPositionMs = 42_000L,
            preferredQuality = PreferredQuality.Auto,
            allVideos = listOf(working, pending),
            selectedGroup = pending.groupKey,
            streamState = LoadState.Loading,
            retainedReadyPlayback = retained,
            resumeChoicePositionMs = null,
            forcedOfflineMode = false,
            sourceSubtitleLabel = "Subtitles",
        )
        var selected: Long? = null
        val popup = prepareSourcePopup(
            player.findViewById(R.id.yummy_player_source),
            presentation.sourceOptions,
            presentation.selectedSourceKey,
        ) { selected = it.id }
        popup.show()
        // Focus the working source and confirm using the same remote input path as the player.
        player.handleRemoteInputAction(InputActionEvent(InputAction.Up))
        player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(working.id, selected)
    }

    @Test
    fun sourceMetadataRefreshKeepsOpenMenuAndHighlightedSourceAfterReordering() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_source)
        val first = SourceOption("cvh", "CVH", cvhSourceVideo())
        val second = SourceOption("kodik", "Kodik", kodikSourceVideo())
        var selected: Long? = null
        var backs = 0
        player.findViewById<View>(R.id.yummy_player_back).setOnClickListener { backs++ }
        prepareSourcePopup(anchor, listOf(first, second), first.key) { selected = it.id }.show()
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Down)))

        prepareSourcePopup(anchor, listOf(second.copy(label = "Kodik • subtitles"), first), first.key) {
            selected = it.id
        }

        assertTrue(player.hasPlayerPopupMenu(), "metadata refresh must not dismiss the active source menu")
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(second.video.id, selected)
        assertEquals(0, backs)
    }

    @Test
    fun voiceMetadataRefreshKeepsHighlightedVoice() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_voice)
        val first = PlayerVoiceSelectionOption("a", "Voice A", "group-a", cvhSourceVideo())
        val second = PlayerVoiceSelectionOption("b", "Voice B", "group-b", kodikSourceVideo())
        var selected: String? = null
        prepareVoicePopup(anchor, listOf(first, second), first.key) { key, _ -> selected = key }.show()
        player.handleRemoteInputAction(InputActionEvent(InputAction.Down))

        prepareVoicePopup(anchor, listOf(first, second.copy(label = "Voice B • 12 episodes")), first.key) {
            key, _ -> selected = key
        }

        assertTrue(player.hasPlayerPopupMenu())
        player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(second.groupKey, selected)
    }

    @Test
    fun layoutRefreshKeepsOpenMenuAndSelection() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_voice)
        var selected: Int? = null
        val popup = PopupMenu(player.context, anchor).apply {
            menu.add(1, 0, 0, "First")
            menu.add(1, 1, 1, "Second")
            setOnMenuItemClickListener { selected = it.itemId; true }
        }
        popup.show()
        player.handleRemoteInputAction(InputActionEvent(InputAction.Down))
        val original = checkNotNull(player.ensurePlayerPopupHost().popup)
        player.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
        player.layout(0, 0, 640, 320)
        shadowOf(Looper.getMainLooper()).idle()
        val resized = checkNotNull(player.ensurePlayerPopupHost().popup)
        assertTrue(original !== resized)
        assertTrue(resized.left >= 0 && resized.right <= player.width)
        assertTrue(resized.top >= 0 && resized.bottom <= player.height)

        assertTrue(player.hasPlayerPopupMenu())
        player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm))
        assertEquals(1, selected)
    }

    @Test
    fun removedHighlightedSourceFallsBackToCurrentSourceAndBackOnlyClosesMenu() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_source)
        val current = SourceOption("cvh", "CVH", cvhSourceVideo())
        val removed = SourceOption("kodik", "Kodik", kodikSourceVideo())
        var selections = 0
        prepareSourcePopup(anchor, listOf(current, removed), current.key) { selections++ }.show()
        player.handleRemoteInputAction(InputActionEvent(InputAction.Down))
        val refreshed = prepareSourcePopup(anchor, listOf(current), current.key) { selections++ }

        assertTrue(player.hasPlayerPopupMenu())
        player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, selections, "the removed row must not select a different source")
        refreshed.show()
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Back)))
        assertEquals(false, player.hasPlayerPopupMenu())
    }

    @Test
    fun refreshingClosedMenuDoesNotOpenIt() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_source)
        val option = SourceOption("cvh", "CVH", cvhSourceVideo())
        prepareSourcePopup(anchor, listOf(option), option.key) {}
        prepareSourcePopup(anchor, listOf(option.copy(label = "CVH • subtitles")), option.key) {}
        assertEquals(false, player.hasPlayerPopupMenu())
    }

    @Test
    fun clearingMenuWhenAlternativesDisappearDoesNotLetConfirmClickBack() = withPlayer { player ->
        val anchor = player.findViewById<View>(R.id.yummy_player_source)
        val first = SourceOption("cvh", "CVH", cvhSourceVideo())
        val second = SourceOption("kodik", "Kodik", kodikSourceVideo())
        var backs = 0
        player.findViewById<View>(R.id.yummy_player_back).setOnClickListener { backs++ }
        prepareSourcePopup(anchor, listOf(first, second), first.key) {}.show()

        // The production binder clears the cache and disables the anchor at <= 1 option.
        anchor.clearCachedPlayerPopupMenu()
        anchor.isEnabled = false
        assertEquals(false, player.hasPlayerPopupMenu())
        assertTrue(player.isFocused, "removed menus must leave focus on the player, not Back")
        assertTrue(player.handleRemoteInputAction(InputActionEvent(InputAction.Confirm)))
        assertEquals(0, backs)
    }

    private fun withPlayer(block: (PlayerView) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val player = LayoutInflater.from(activity).inflate(R.layout.yummy_player_view, null) as PlayerView
            activity.setContentView(player)
            player.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            player.layout(0, 0, 1920, 1080)
            player.showPlayerControls()
            block(player)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
