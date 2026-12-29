package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.yield
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopPickerWidthTest {
    @Test
    fun shortSettingsFitTheirLabelsAndLeaveRoomForASwatchAndCheck() {
        fun measure(label: String, scale: Float = 1f, swatch: Boolean = false) = inspect(scale = scale, content = {
            SettingsPickerDialog(
                "Скорость", listOf("1×", label), label, { it }, {}, {},
                optionIcon = if (swatch) ({ Box(Modifier.size(44.dp, 30.dp)) }) else null,
            )
        }) {
            val row = action(label)
            assertTrue(row.config[SemanticsProperties.Selected])
            assertTrue(row.boundsInWindow.height in 48f..52f, row.boundsInWindow.toString())
            bounds.width
        }
        val short = measure("1,25×")
        assertTrue(short < 170f, "Short choices occupy $short px")
        assertTrue(measure("1,25×", scale = 1.6f) > short)
        assertTrue(measure("1,25×", swatch = true) > short + 30f)
        assertTrue(measure("Обычная скорость") > short)
    }

    @Test
    fun longChoicesWrapInsideTheSmallestWindowWithLargeText() {
        val label = "Воспроизводить следующую серию автоматически"
        inspect(width = 360, height = 260, scale = 1.6f, content = {
            SettingsPickerDialog("Плеер", listOf(label, "Нет"), label, { it }, {}, {})
        }) {
            val row = action(label).boundsInWindow
            assertTrue(bounds.left >= 8f && bounds.right <= 352f, bounds.toString())
            assertTrue(row.height > 60f && row.left > bounds.left && row.right < bounds.right, row.toString())
        }
    }

    @Test
    fun aLongEpisodeQueueOpensAtTheCurrentChoiceAndKeepsItsWidthWhileScrolling() {
        val options = (1..4_096).toList()
        val selected = 2_175
        val visited = mutableSetOf<Int>()
        val label = "Специальная серия 2175"
        inspect(content = {
            SettingsPickerDialog(
                "Серии", options, selected,
                optionTitle = {
                    visited += it
                    if (it == selected) label else "Серия $it"
                },
                onSelected = {}, onDismiss = {},
            )
        }) {
            val initial = bounds
            val row = action(label)
            assertTrue(row.config[SemanticsProperties.Focused] && row.config[SemanticsProperties.Selected])
            assertTrue(row.boundsInWindow.height <= 52f)
            assertTrue(initial.right - row.boundsInWindow.right >= 20f)
            val list = nodes.single { SemanticsActions.ScrollToIndex in it.config }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(0))
            settle()
            action("Серия 1")
            assertEquals(initial, bounds)
            assertTrue(visited.size < 100, "Resolved ${visited.size} labels for two viewports")
        }
    }

    @Test
    fun voiceCoverageAndSubscriptionActionsContributeToTheWidth() {
        val video = VideoVariant(
            id = 1, animeId = 7, player = "Kodik", dubbing = "North", episode = "1",
            url = "", index = 1, durationSeconds = null, views = 0,
        )
        fun voice(episodes: List<VideoVariant>) = inspect(content = {
            VoicePickerDialog(mapOf("voice" to episodes), "voice", {}, {})
        }) {
            assertTrue(action("North").config[SemanticsProperties.Selected])
            bounds.width
        }
        val short = voice(listOf(video))
        assertTrue(short < 220f)
        assertTrue(voice(listOf(video, video.copy(id = 2, episode = "1125"))) > short)
        fun subscriptions(failed: VideoVariant?) = inspect(content = {
            VoiceSubscriptionsDialog(listOf(video), {}, {}, failed = failed)
        }) {
            action("North · Kodik")
            bounds.width
        }
        val normal = subscriptions(null)
        assertTrue(normal < 260f)
        assertTrue(subscriptions(video) > normal)
    }

    private fun <T> inspect(
        width: Int = 960, height: Int = 540, scale: Float = 1f,
        content: @Composable () -> Unit, check: suspend PickerScene.() -> T,
    ): T = runBlocking(Dispatchers.Swing) {
        val scene = ImageComposeScene(width, height, Density(1f, scale), coroutineContext = coroutineContext) {
            YummyDroidTheme(content)
        }
        try {
            val picker = PickerScene(scene)
            picker.settle()
            picker.check()
        } finally {
            scene.close()
        }
    }

    private class PickerScene(private val scene: ImageComposeScene) {
        private var time = 0L
        private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }
        val nodes get() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.filterNot { it.boundsInRoot.isEmpty }
        val bounds get() = nodes.single { SemanticsProperties.PaneTitle in it.config }.boundsInWindow
        fun action(label: String) = nodes.single { node ->
            SemanticsActions.OnClick in node.config &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        }

        suspend fun settle() {
            repeat(14) {
                yield()
                time += 16_000_000L
                scene.render(time).close()
            }
        }
    }
}
