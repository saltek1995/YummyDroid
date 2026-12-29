package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopProfileEditorDialogTest {
    @Test
    fun rightClickAndEscapePreserveTheDraftUntilDiscardIsConfirmed() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.method
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":{"id":42,"lists_privacy":"public"}}""".toResponseBody()).build()
        }.build()
        val api = YummyAnimeApi(client)
        var dismissed = false
        val scene = ImageComposeScene(960, 540, Density(1f)) {
            YummyDroidTheme {
                DesktopProfileEditor(api, "session", UserProfile(42, "user", ""), { error("Unexpected update") }) {
                    dismissed = true
                }
            }
        }
        try {
            var time = 0L
            fun render() {
                scene.render(time).close()
                time += 200_000_000L
            }
            suspend fun action(label: String): SemanticsNode = withTimeoutOrNull(5_000) {
                var match: SemanticsNode?
                do {
                    render()
                    match = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.find { node ->
                        SemanticsActions.OnClick in node.config && !node.boundsInRoot.isEmpty &&
                            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                    }
                    if (match == null) delay(5)
                } while (match == null)
                match
            } ?: error("Missing action '$label', dismissed=$dismissed, visible=" +
                scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                    .filterNot { it.boundsInRoot.isEmpty }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() })
            val friends = action("Только друзья")
            assertTrue(friends.config[SemanticsActions.OnClick].action!!.invoke())
            repeat(5) { render() }
            val point = action("Отмена").boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
                button = PointerButton.Secondary)
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
            action("Продолжить")
            repeat(5) { render() }
            assertFalse(dismissed)
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            assertEquals(true, action("Только друзья").config.getOrNull(SemanticsProperties.Selected))
            assertFalse(dismissed)
            assertTrue(action("Отмена").config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(action("Отменить изменения").config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(dismissed)
            assertEquals(listOf("GET"), requests)
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
