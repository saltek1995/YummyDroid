package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.UserProfile
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalComposeUiApi::class)
internal abstract class DesktopRenderFixture {
    // Compose schedules delayed spatial-index updates on the AWT event thread.
    // Keep scene creation, input, rendering and disposal on that same thread.
    @get:Rule val temporary = TemporaryFolder()
    protected val fixtures = DesktopRenderCatalog()
    protected val titles = fixtures.titles

    protected suspend fun CoroutineScope.startOffline(
        signedIn: Boolean, downloadable: Boolean = false, library: Boolean = false,
    ): DesktopState = startWithCatalog(
        catalog = fixtures.offlineCatalog(downloadable = downloadable, library = library),
        profile = if (signedIn) UserProfile(42, "Юки", "") else null,
    )

    protected suspend fun CoroutineScope.startWithCatalog(
        catalog: DesktopCatalog = fixtures.offlineCatalog(),
        shelf: DesktopShelf = DesktopShelf(temporary.newFolder()),
        profile: UserProfile? = null,
    ): DesktopState {
        val state = DesktopState(this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()))
        state.start()
        if (profile != null) state.login(profile, "offline-session", remember = false)
        state.awaitLoaded()
        return state
    }

    protected suspend fun CoroutineScope.startWithResumeRow(): DesktopState {
        val catalog = fixtures.offlineCatalog()
        val recent = catalog.search("", BrowseFilters(), 0, null).value.first()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(recent, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
        return startWithCatalog(catalog, shelf)
    }

    protected suspend fun CoroutineScope.startAtTitle(id: Long, signedIn: Boolean, downloadable: Boolean = false): DesktopState {
        val state = startOffline(signedIn, downloadable = downloadable)
        state.open(id)
        state.awaitLoaded()
        return state
    }

    protected suspend fun CoroutineScope.withGuestDiscussion(
        width: Int, height: Int, check: suspend RenderSession.(DesktopState) -> Unit,
    ) {
        val state = startAtTitle(3L, signedIn = false)
        withScene(state, width, height) {
            openTitleMaterials()
            scene.click(scene.action("Все обсуждения"))
            check(state)
            press(Key.Escape)
            assertNull(state.panel)
            scene.focused("Все обсуждения")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }

    protected inline fun CoroutineScope.withScene(
        state: DesktopState, width: Int, height: Int, density: Float = 1f, frame: DesktopFrame = DesktopFrame(),
        test: RenderSession.() -> Unit,
    ) {
        // Keep effects resumed after IO on the same thread that renders and disposes the scene.
        val scene = ImageComposeScene(width, height, Density(density), coroutineContext = coroutineContext) {
            CompositionLocalProvider(LocalDesktopPoster provides fixtures.artwork::load) {
                DesktopContent(state, frame)
            }
        }
        AutoCloseable { scene.close() }.use {
            RenderSession(scene, width, height).test()
        }
    }

    protected class RenderSession(val scene: ImageComposeScene, private val width: Int, private val height: Int) {
        private var timeNanos = 0L

        fun frame() {
            scene.render(timeNanos).close()
            timeNanos += 16_000_000L
        }

        fun settle() {
            // Advance the frame clock through layout, focus and scroll animations without real-time sleeps.
            repeat(5) {
                scene.render(timeNanos).close()
                timeNanos += 250_000_000L
            }
        }

        @OptIn(InternalComposeUiApi::class)
        fun press(key: Key, ctrl: Boolean = false) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = ctrl))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isCtrlPressed = ctrl))
            settle()
        }

        fun capture(screen: String): File {
            settle()
            val directory = File("build/reports/gui-audit").apply { mkdirs() }
            val output = File(directory, "desktop-${width}x$height-$screen.png")
            scene.render(timeNanos).use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { png ->
                    output.writeBytes(png.bytes)
                }
            }
            timeNanos += 16_000_000L
            return output
        }
    }

    protected fun RenderSession.goToSettingsSection(label: String, compact: Boolean = false) {
        if (compact) {
            scene.click(scene.action("Разделы"))
            settle()
        }
        fun option() = scene.semanticsOwners.last().rootSemanticsNode.descendants().single {
            label in it.labels() && SemanticsProperties.Selected in it.config &&
                it.isEnabledAction() && !it.boundsInRoot.isEmpty
        }
        scene.click(option())
        settle()
        if (!compact) assertTrue(option().config[SemanticsProperties.Selected])
    }

    protected fun RenderSession.scrollToTitleSection(label: String) {
        val viewport = scene.semanticsOwners.first().rootSemanticsNode.descendants().first {
            SemanticsProperties.VerticalScrollAxisRange in it.config
        }
        val top = viewport.descendants().first { label in it.labels() }.positionInRoot.y
        checkNotNull(viewport.config[SemanticsActions.ScrollBy].action)(0f, top - viewport.positionInRoot.y)
        settle()
    }

    protected fun RenderSession.openProfileAction(label: String) {
        settle()
        scene.click(scene.action("Профиль"))
        settle()
        scene.click(scene.action(label))
    }

    protected fun RenderSession.openSiteAction(label: String) {
        settle()
        scene.click(scene.action("Меню"))
        settle()
        chooseMenuItem(label)
    }

    protected fun RenderSession.openTitleMaterials() {
        settle()
        scene.click(scene.action("Материалы", "Материалы и обсуждения"))
        settle()
    }

    protected fun RenderSession.chooseMenuItem(label: String) {
        val root = scene.semanticsOwners.last().rootSemanticsNode
        val action = root.descendants().first { label in it.labels() && it.isEnabledAction() }
        if (action.boundsInRoot.height < action.size.height) {
            val menu = root.descendants().first { node ->
                SemanticsActions.ScrollBy in node.config && node.descendants().any { label in it.labels() }
            }
            val scroll = checkNotNull(menu.config[SemanticsActions.ScrollBy].action)
            assertTrue(scroll(0f, action.positionInRoot.y - menu.positionInRoot.y))
            settle()
        }
        scene.click(scene.collectionTitle(label))
        settle()
    }

    protected suspend fun RenderSession.awaitLabel(label: String, clickable: Boolean = false) {
        withTimeoutOrNull(5_000) {
            while (true) {
                settle()
                if (scene.semanticsOwners.any { owner ->
                        owner.rootSemanticsNode.descendants().any {
                            !it.boundsInRoot.isEmpty && label in it.labels() && (!clickable || it.isEnabledAction())
                        }
                    }) break
                delay(5)
            }
        } ?: scene.visible(label, clickable = clickable)
    }

    protected suspend fun RenderSession.awaitDismissal(label: String) {
        // The list behind a modal can already reflect the save while its dialog is still being disposed.
        withTimeoutOrNull(5_000) {
            while (scene.semanticsOwners.any { owner ->
                    owner.rootSemanticsNode.descendants().any { label in it.labels() }
                }) {
                settle()
                delay(5)
            }
        } ?: scene.assertAbsent(label)
    }

    protected suspend fun DesktopState.awaitLoaded() {
        withTimeout(5_000) { while (loading) delay(5) }
        assertNull(error)
    }

    protected fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }

    protected fun SemanticsNode.labels() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    protected fun SemanticsNode.isEnabledAction() =
        SemanticsActions.OnClick in config && SemanticsProperties.Disabled !in config

    protected fun ImageComposeScene.visible(vararg labels: String, clickable: Boolean = false): SemanticsNode {
        val nodes = semanticsOwners.toList().asReversed().flatMap { it.rootSemanticsNode.descendants() }.filter { !it.boundsInRoot.isEmpty }
        return nodes.firstOrNull {
            it.labels().containsAll(labels.toList()) && (!clickable || it.isEnabledAction())
        } ?: error("Missing visible ${if (clickable) "action" else "label"} ${labels.toList()} in ${nodes.map { it.labels() }}")
    }

    protected fun ImageComposeScene.action(vararg labels: String) = visible(*labels, clickable = true)

    protected fun ImageComposeScene.activePanelBounds() =
        semanticsOwners.toList().asReversed().flatMap { it.rootSemanticsNode.descendants() }
            .first { SemanticsProperties.PaneTitle in it.config && !it.boundsInRoot.isEmpty }.boundsInWindow

    protected fun ImageComposeScene.assertInsetClearButton() {
        val field = semanticsOwners.toList().asReversed().flatMap { it.rootSemanticsNode.descendants() }
            .first { SemanticsActions.SetText in it.config && !it.boundsInRoot.isEmpty }.boundsInWindow
        val clear = action("Очистить").boundsInWindow
        assertTrue("Clear button crosses the border: $field, $clear", field.right - clear.right in 4f..10f)
        assertTrue(clear.width >= 48f && clear.height >= 48f)
        assertTrue(clear.top > field.top && clear.bottom < field.bottom)
    }

    protected fun ImageComposeScene.assertSectionPage(title: String, vararg absent: String) {
        val nodes = semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        assertTrue("Unexpected dialog on $title", nodes.none { SemanticsProperties.PaneTitle in it.config })
        assertAbsent("Назад")
        val controls = action("Свернуть").boundsInRoot
        assertTrue("Missing page title $title", nodes.any {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == title || text.text.startsWith("$title · ") } &&
                it.boundsInRoot.top < controls.bottom
        })
        assertAbsent(*absent)
    }

    protected fun ImageComposeScene.assertMainPage(title: String) {
        val root = semanticsOwners.first().rootSemanticsNode
        assertTrue("Unexpected dialog on $title", semanticsOwners.all { owner ->
            owner.rootSemanticsNode.descendants().none { SemanticsProperties.PaneTitle in it.config }
        })
        val tabs = listOf("Каталог", "История", "График", "Загрузки")
        val controls = tabs + listOf("Меню", "Настройки", "Свернуть", "Закрыть окно")
        controls.forEach { action(it) }
        assertAbsent("Поиск", "Фильтры")
        tabs.forEach { assertEquals(false, action(it).config.getOrNull(SemanticsProperties.Selected)) }
        assertAbsent("Назад")
        val first = action(tabs.first()).boundsInRoot
        assertTrue("Empty slot before the first tab: $first", first.left in 0f..ToolbarTarget.value)
        val left = tabs.maxOf { action(it).boundsInRoot.right }
        val right = action("Меню").boundsInRoot.left
        assertTrue("Missing window caption $title", root.descendants().any {
            title in it.labels() && it.boundsInRoot.left >= left && it.boundsInRoot.right <= right &&
                it.boundsInRoot.top < first.bottom
        })
    }

    // The title can also appear in the grid behind the active dialog.
    protected fun ImageComposeScene.collectionTitle(title: String) =
        semanticsOwners.last().rootSemanticsNode.descendants().single {
            title in it.labels() && SemanticsActions.OnClick in it.config && !it.boundsInRoot.isEmpty
        }

    protected fun ImageComposeScene.readingIcon(description: String) =
        semanticsOwners.last().rootSemanticsNode.descendants().single {
            description in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
                it.isEnabledAction() && !it.boundsInRoot.isEmpty
        }

    protected fun ImageComposeScene.assertSingleArticleTitle(title: String) {
        val texts = semanticsOwners.last().rootSemanticsNode.descendants().flatMap {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty()
        }
        assertEquals("Article title $title", 1, texts.count { it.text == title })
    }

    protected fun ImageComposeScene.assertAbsent(vararg labels: String) {
        val nodes = semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        val unexpected = nodes.flatMap { it.labels() }.intersect(labels.toSet())
        assertTrue("Unexpected labels: $unexpected", unexpected.isEmpty())
    }

    // The trigger behind the dialog can have the same text. Scope these checks to the accessible pane.
    protected fun ImageComposeScene.assertNoDialogHeader(title: String, vararg absent: String) {
        val pane = semanticsOwners.last().rootSemanticsNode.descendants().firstOrNull {
            val name = it.config.getOrNull(SemanticsProperties.PaneTitle)
            name == title || name?.startsWith("$title · ") == true
        } ?: error("Missing accessible pane for $title")
        assertTrue("Missing dismiss action for $title", SemanticsActions.Dismiss in pane.config)
        // An icon action may have the pane name as its spoken description.
        // Only visible text can be a repeated heading. Still catch close icons.
        val unexpected = pane.descendants().flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.filter { it == title } +
                node.labels().filter { it == "Закрыть" || it in absent }
        }.toSet()
        assertTrue("Unexpected labels in $title: $unexpected", unexpected.isEmpty())
    }

    protected fun RenderSession.scrollDownFrom(label: String) {
        val viewport = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.first { node ->
            SemanticsActions.ScrollBy in node.config && node.descendants().any { label in it.labels() }
        }
        val scrollBy = checkNotNull(viewport.config[SemanticsActions.ScrollBy].action)
        assertTrue(scrollBy(0f, viewport.size.height.toFloat()))
        settle()
    }

    protected fun RenderSession.typeInFocusedField(text: String) {
        val field = scene.focusedNodes().single { SemanticsActions.SetText in it.config }
        val setText = checkNotNull(field.config[SemanticsActions.SetText].action)
        assertTrue(setText(AnnotatedString(text)))
        settle()
    }

    protected fun ImageComposeScene.focusedNodes() = semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        .filter { !it.boundsInRoot.isEmpty && it.config.getOrNull(SemanticsProperties.Focused) == true }

    protected fun ImageComposeScene.focused(label: String) {
        val focused = focusedNodes()
        assertTrue(
            "Expected focus on $label, found ${focused.map { it.labels() }}",
            focused.any { label in it.labels() && SemanticsActions.OnClick in it.config },
        )
    }

    protected fun ImageComposeScene.click(node: SemanticsNode) {
        val point = node.boundsInWindow.center
        sendPointerEvent(PointerEventType.Press, point)
        sendPointerEvent(PointerEventType.Release, point)
    }

    protected fun RenderSession.drag(start: Offset, delta: Offset) {
        val held = PointerButtons(isPrimaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Press, start, buttons = held, button = PointerButton.Primary)
        for (i in 1..4) scene.sendPointerEvent(PointerEventType.Move, start + delta * (i / 4f), buttons = held)
        scene.sendPointerEvent(PointerEventType.Release, start + delta, buttons = PointerButtons(), button = PointerButton.Primary)
        settle()
    }

    protected fun ImageComposeScene.rightClick(node: SemanticsNode) {
        val point = node.boundsInWindow.center
        sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
            button = PointerButton.Secondary)
        sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
    }
}
