package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import me.yummydroid.app.R
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoPhase
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowToast
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerPopupRefreshTest : ClientPlayerFixture() {
    @Test fun missingHandlerLeavesPlaybackAlone() {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
        }
        context.openExternalVideo(current.copy(player = "YouTube", url = "https://youtu.be/m5CO8P0E-RM")) {
            error("Must not pause after launch failure")
        }
        assertEquals(context.getString(R.string.ui_could_not_open_the_site), ShadowToast.getTextOfLatestToast())
    }

    @Test fun externalSelectionsOpenPublicEpisodeAndPauseOnlyAfterLaunch() {
        val id = "0123456789abcdef0123456789abcdef"
        val links = listOf(
            Triple("YouTube", "https://youtube.com/embed/m5CO8P0E-RM?list=PLabc",
                "https://www.youtube.com/watch?v=m5CO8P0E-RM&list=PLabc"),
            Triple("RUTUBE", "//rutube.ru/play/embed/$id?autoplay=1", "https://rutube.ru/video/$id/"),
        )
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = host.get()
            var opened = 0
            for ((provider, link, target) in links) {
                activity.openExternalVideo(current.copy(player = provider, url = link)) { opened++ }
                val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
                assertEquals(Intent.ACTION_VIEW, intent.action)
                assertEquals(target, intent.dataString)
                assertEquals(null, shadowOf(activity).nextStartedActivity)
            }
            assertEquals(links.size, opened)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun unavailableTargetWithUnknownStreamDoesNotClaimAutoOrTheSavedHeight() {
        dimensions.value = 860 to 540
        show(qualities = listOf(SourceQuality(720), SourceQuality(480)), preferred = PreferredQuality.P1080)
        compose.onNodeWithText("1080p").assertDoesNotExist()
        clickOption("Quality")
        compose.onNodeWithText("Auto").assertIsNotSelected()
        compose.onNodeWithText("720p").assertIsNotSelected().performClick()
        assertEquals(listOf(PreferredQuality.P720), requestedQualities)
        assertEquals(32_000L, selections.single().second)
    }

    @Test fun listedTargetCanBeSelectedAgainUntilTheStreamConfirmsIt() {
        dimensions.value = 860 to 540
        show(qualities = listOf(SourceQuality(1080), SourceQuality(720)), preferred = PreferredQuality.P720)
        compose.onNodeWithText("720p").assertDoesNotExist()
        clickOption("Quality")
        compose.onNodeWithText("Auto").assertIsNotSelected()
        compose.onNodeWithText("1080p").assertIsNotSelected()
        compose.onNodeWithText("720p").assertIsNotSelected().performClick()
        assertEquals(listOf(PreferredQuality.P720), requestedQualities)
        assertEquals(32_000L, selections.single().second)
        compose.runOnIdle { activeHeight = 720 }
        compose.onNodeWithText("720p").assertIsDisplayed()
        clickOption("Quality")
        compose.onNode(hasText("720p") and isSelected()).assertIsDisplayed()
    }

    @Test fun savedQualityIsStillSelectableWhenTheStreamReportsALowerHeight() {
        dimensions.value = 860 to 540
        show(qualities = listOf(SourceQuality(1080), SourceQuality(720)), preferred = PreferredQuality.P1080, resolvedHeight = 720)
        clickOption("Quality")
        compose.onNode(hasText("720p") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("1080p").assertIsNotSelected().performClick()
        assertEquals(listOf(PreferredQuality.P1080), requestedQualities)
        assertEquals(32_000L, selections.single().second)
    }

    @Test fun autoRemainsAModeEvenWhenTheStreamHasAnObservedHeight() {
        dimensions.value = 860 to 540
        show(qualities = listOf(SourceQuality(720), SourceQuality(480)), resolvedHeight = 720)
        clickOption("Quality")
        compose.onNode(hasText("Auto") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("720p").assertIsNotSelected()
        assertTrue(selections.isEmpty())
    }

    @Test fun delayedQualityClickCannotSwitchBackToThePreviousEpisode() {
        verifyQualityAfterSwitch(next, 7_500L)
    }

    @Test fun delayedQualityClickCannotSwitchBackToThePreviousVoice() {
        verifyQualityAfterSwitch(voice, 43_200L)
    }

    private fun verifyQualityAfterSwitch(target: VideoVariant, positionMs: Long) {
        dimensions.value = 860 to 540
        show(
            qualities = listOf(SourceQuality(1080), SourceQuality(720), SourceQuality(480)),
            preferred = PreferredQuality.P720, resolvedHeight = 720, keyboard = true,
        )
        clickOption("Quality")
        compose.onNode(hasText("720p") and isSelected()).assertIsDisplayed()
        val oldRow = compose.onNodeWithText("1080p").assertIsNotSelected()
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        dispatchCenter(oldRow, KeyEvent.ACTION_DOWN)

        compose.runOnIdle {
            activeVideo = target
            activeHeight = 480
            snapshot.value = snapshot.value.copy(positionMs = positionMs)
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertTrue(selections.isEmpty())
        clickOption("Quality")
        compose.onNode(hasText("480p") and isSelected()).assertIsDisplayed()
        compose.onNodeWithText("720p").assertIsNotSelected()
        dispatchCenter(compose.onNodeWithText("1080p"), KeyEvent.ACTION_UP)
        compose.runOnIdle {
            assertTrue(selections.isEmpty())
            assertTrue(requestedQualities.isEmpty())
        }
        compose.onNodeWithText("1080p").assertIsNotSelected().performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(listOf(target to positionMs), selections)
        assertEquals(listOf(PreferredQuality.P1080), requestedQualities)
    }

    // Press and release can reach different dialog windows. Compose tracks synthetic presses per root.
    private fun dispatchCenter(row: SemanticsNodeInteraction, action: Int) {
        val root = row.fetchSemanticsNode().root as ViewRootForTest
        compose.runOnIdle { root.view.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER)) }
    }

    @Test fun downloadAppearingWhileWatchingOnlineKeepsThePlayingRowChecked() {
        dimensions.value = 860 to 540
        show(qualities = listOf(SourceQuality(720), SourceQuality(480)), preferred = PreferredQuality.P720, resolvedHeight = 720)
        clickOption("Quality")
        compose.onNode(hasText("720p") and isSelected()).assertIsDisplayed()
        val file = OfflineVideoFile("file:///download.mp4", bytes = 3000, qualityTitle = "720p", voiceTitle = "Studio")
        compose.runOnIdle { videos.value += current.copy(localFiles = listOf(file)) }
        compose.onNode(hasText("720p") and isSelected()).assertIsDisplayed()
        assertTrue(selections.isEmpty())
        compose.onNodeWithText("720p •", substring = true).assertIsNotSelected().performClick()
        assertEquals(file.playbackUrl, selections.single().first.localPlaybackUrl)
        assertEquals(32_000L, selections.single().second)
    }

    @Test fun confirmingCurrentEpisodeDoesNotRestartPlayback() {
        show()
        clickOption("Episodes")
        compose.onNodeWithText("Episode 2").performClick()
        compose.onNodeWithText("Episode 2").assertDoesNotExist()
        assertEquals(VideoPhase.Playing, snapshot.value.phase)
        assertEquals(32_000L, snapshot.value.positionMs)
        assertTrue(selections.isEmpty())
        assertEquals(1, engineCount)
    }

    @Test fun losingTheOnlyMirrorDismissesTheObsoletePicker() {
        show()
        clickOption("Source")
        compose.onNodeWithText("Mirror").assertIsDisplayed()
        compose.runOnIdle { videos.value = listOf(first, current, next) }
        compose.onNode(isDialog()).assertDoesNotExist()
        button("Source").assertDoesNotExist()
        button("Play or pause").assertIsDisplayed()
        assertTrue(selections.isEmpty())
        assertEquals(1, engineCount)
    }

    @Test fun changesToMetadataAndViewportDuringSelectionKeepTheCorrectTarget() {
        show()
        clickOption("Source")
        compose.runOnIdle {
            videos.value = listOf(mirror.copy(views = 91), current, voice)
            dimensions.value = 680 to 340
        }
        compose.onNodeWithText("Mirror").performClick()
        assertEquals(mirror.id, selections.single().first.id)
        assertEquals(32_000L, selections.single().second)
        assertEquals(1, engineCount)
    }
}
