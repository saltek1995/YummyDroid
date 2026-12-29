package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.ui.test.*
import me.yummydroid.app.R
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

    @Test fun confirmingCurrentEpisodeDoesNotRestartPlayback() {
        show()
        clickOption("Episodes")
        compose.onNodeWithText("Episode 2").performClick()
        compose.onNodeWithText("Episode 2").assertDoesNotExist()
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
