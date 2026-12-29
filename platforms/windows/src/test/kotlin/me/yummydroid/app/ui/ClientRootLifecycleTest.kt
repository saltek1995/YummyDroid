package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.AppRoute
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.ClientScreenPath
import me.yummydroid.app.NavigationEntry
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile

internal fun rootTestPath(id: Long = 7L): ClientScreenPath {
    val home = NavigationEntry(AppRoute.Home, BrowseSection.Catalog, BrowseFilters(), "", null)
    val parent = ClientScreenPath(home).openTitle(7)
    return if (id == 7L) parent else parent.openTitle(id)
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ClientRootLifecycleTest {
    private data class Layer(val key: AppScreenKey, val viewer: Long?, val interactive: Boolean, val effects: Boolean)

    @Test
    fun mountedTitlesKeepDraftOnlyWithinTheirSession() = runBlocking(Dispatchers.Swing) {
        val title = AppScreenKey.Details(7)
        val player = AppScreenKey.Player
        val episode = AppRoute.Player(
            VideoVariant(
                id = 1, animeId = 7, player = "Player", dubbing = "Voice", episode = "1",
                url = "https://example.test/1", index = 1, durationSeconds = 1400, views = 0,
            ), "Title",
        )
        var path by mutableStateOf(rootTestPath())
        var session by mutableStateOf(ContentContext(offline = true))
        var pendingUpdate by mutableStateOf(false)
        var playerStarts = 0
        lateinit var playingEpisode: MutableState<Int>
        var updateVisible = false
        var startupBlocked: Boolean? = null
        lateinit var draft: MutableState<String>
        val mounted = mutableListOf<Layer>()
        val observe: @Composable (ClientScreenLayer<Unit>, Boolean) -> Unit = { layer, active ->
            val state = Layer(layer.key, LocalViewerId.current, active, LocalUiControlEffectsEnabled.current)
            DisposableEffect(state) {
                mounted.add(state)
                onDispose { mounted.remove(state) }
            }
        }
        val scene = ImageComposeScene(440, 320, Density(1f), coroutineContext = coroutineContext) {
            val viewer = session.profileId?.let { UserProfile(it, "Viewer", "") }
            ClientApp(AppSettings(), session, emptyMap(), null, SiteHistoryMode.Disabled, { _, _ -> }) {
                ClientRoot(
                    layers = rememberClientLayers(session, path, Unit) {},
                    navigation = remember { CatalogNavigation() },
                    dialogs = ClientDialogs(viewer, null, path.current.route is AppRoute.Player, update = pendingUpdate),
                    answerHistory = { _, _ -> }, panels = {}, catalog = { _, _, _ -> error("Unexpected catalog") },
                    home = observe, player = { layer, active ->
                        observe(layer, active)
                        val selected = remember { mutableStateOf(1).also { playerStarts++ } }
                        SideEffect { playingEpisode = selected }
                    },
                    details = { layer, active ->
                        observe(layer, active)
                        val text = rememberSaveable { mutableStateOf("") }
                        SideEffect { draft = text }
                    },
                    update = {
                        DisposableEffect(Unit) {
                            updateVisible = true
                            onDispose { updateVisible = false }
                        }
                    },
                    chooseViewer = { blocked -> SideEffect { startupBlocked = blocked } },
                )
            }
        }
        var time = 0L
        fun frame(ms: Long = 16) {
            time += ms * 1_000_000L
            scene.render(time).close()
        }
        fun checkLayers(active: AppScreenKey?, vararg stack: AppScreenKey) {
            val expected = stack.toList()
            assertEquals(expected.size, mounted.size, mounted.toString())
            assertEquals(expected.map { Layer(it, session.profileId, it == active, it == active) }.toSet(), mounted.toSet())
            assertEquals(active == null, updateVisible)
            assertEquals(active == null || active == player, startupBlocked)
        }
        try {
            frame()
            frame(300)
            checkLayers(title, AppScreenKey.Home, title)
            draft.value = "Guest draft"
            pendingUpdate = true
            frame()
            checkLayers(null, AppScreenKey.Home, title)

            path = path.play(episode)
            frame()
            frame(300)
            checkLayers(player, AppScreenKey.Home, title, player)
            pendingUpdate = false
            path = rootTestPath()
            frame() // The player must already be disposed before a fade could finish.
            checkLayers(title, AppScreenKey.Home, title)
            assertEquals("Guest draft", draft.value)

            session = session.copy(sessionRevision = 1)
            frame()
            checkLayers(title, AppScreenKey.Home, title)
            assertEquals("", draft.value)
            draft.value = "New guest draft"
            session = session.copy(profileId = 42)
            frame()
            checkLayers(title, AppScreenKey.Home, title)
            assertEquals("", draft.value)

            draft.value = "Account draft"
            path = path.play(episode)
            frame()
            checkLayers(player, AppScreenKey.Home, title, player)
            playingEpisode.value = 2
            val starts = playerStarts
            for (offline in listOf(false, true, false)) {
                session = session.copy(offline = offline)
                frame()
                frame(300)
                assertEquals(starts, playerStarts)
                assertEquals(2, playingEpisode.value)
            }
            session = session.copy(profileId = 43)
            path = ClientScreenPath(path.current)
            frame()
            checkLayers(player, player)
            assertEquals(starts + 1, playerStarts)
            assertEquals(1, playingEpisode.value)
            path = rootTestPath()
            frame()
            checkLayers(title, AppScreenKey.Home, title)
            assertEquals("", draft.value)
        } finally {
            scene.close()
        }
    }

    @Test
    fun outgoingFilteredCatalogKeepsItsRowsAndNeverRendersAsAnEmptyTitle() = runBlocking(Dispatchers.Swing) {
        val page = CatalogEntry(7, CatalogTarget.All, primarySection = BrowseSection.Catalog)
        val navigation = CatalogNavigation(entries = listOf(page))
        var path by mutableStateOf(rootTestPath())
        val content = mutableMapOf<AppScreenKey, String>()
        val scene = ImageComposeScene(440, 320, Density(1f), coroutineContext = coroutineContext) {
            val rows = if (path.current.route == AppRoute.Home) "history" else "filtered"
            ClientRoot(
                layers = rememberClientLayers(ContentContext(), path, rows) { "home" },
                navigation = navigation, dialogs = ClientDialogs(null, null, false),
                answerHistory = { _, _ -> }, panels = {}, catalog = { _, _, _ -> error("Unexpected catalog") },
                player = { _, _ -> error("Unexpected player") },
                details = { _, _ -> error("Collapsed catalog was rendered as an empty title") },
                home = { layer, active ->
                    DisposableEffect(layer.key, layer.state, active) {
                        content[layer.key] = layer.state + if (active) " active" else " inactive"
                        onDispose { content.remove(layer.key) }
                    }
                },
            )
        }
        try {
            for (ms in listOf(0L, 20L, 320L, 350L)) scene.render(ms * 1_000_000L).close()
            assertEquals("filtered active", content[AppScreenKey.Details(7)])
            navigation.reset()
            path = ClientScreenPath(path.parents.first().copy(homeSection = BrowseSection.History))
            for (ms in listOf(360L, 380L, 450L)) scene.render(ms * 1_000_000L).close()
            assertEquals("filtered inactive", content[AppScreenKey.Details(7)])
            assertEquals("history active", content[AppScreenKey.Home])
            for (ms in listOf(700L, 720L, 760L)) scene.render(ms * 1_000_000L).close()
            assertEquals(1, content.size)
            assertEquals("history active", content[AppScreenKey.Home])
        } finally {
            scene.close()
        }
    }

    @Test
    fun revisitingATitleKeepsItsSiblingAndSkippingAFrameDoesNotInventAParent() = runBlocking(Dispatchers.Swing) {
        val a = rootTestPath()
        val b = a.openTitle(8)
        var path by mutableStateOf(a)
        val drafts = mutableMapOf<Long, MutableState<String>>()
        val disposed = mutableListOf<Long>()
        var foreground = 0L
        val scene = ImageComposeScene(440, 320, Density(1f), coroutineContext = coroutineContext) {
            ClientRoot(
                layers = rememberClientLayers(ContentContext(), path, path.current.route) { AppRoute.Home },
                navigation = remember { CatalogNavigation() }, dialogs = ClientDialogs(null, null, false),
                answerHistory = { _, _ -> }, panels = {}, catalog = { _, _, _ -> error("Unexpected catalog") },
                home = { _, _ -> }, player = { _, _ -> },
                details = { layer, active ->
                    val id = (layer.state as AppRoute.Details).animeId
                    assertEquals(AppScreenKey.Details(id), layer.key)
                    val text = remember { mutableStateOf("") }
                    DisposableEffect(Unit) {
                        drafts[id] = text
                        onDispose { disposed.add(id) }
                    }
                    SideEffect { if (active) foreground = id }
                },
            )
        }
        var time = 0L
        fun frame(target: ClientScreenPath, expected: Long) {
            path = target
            repeat(5) {
                scene.render(time).close()
                time += 200_000_000L
            }
            assertEquals(expected, foreground)
        }
        try {
            frame(a, 7)
            drafts.getValue(7).value = "parent"
            frame(b, 8)
            drafts.getValue(8).value = "child"
            frame(b.openTitle(7), 7)
            frame(b, 8)
            assertEquals(emptyList(), disposed)
            assertEquals("child", drafts.getValue(8).value)
            frame(a, 7)
            assertEquals("parent", drafts.getValue(7).value)
            assertEquals(listOf(8L), disposed)
            // Navigation can dispatch two destinations before the next Compose frame.
            frame(a.openTitle(9).openTitle(10), 10)
            assertEquals(false, 9L in drafts)
            frame(a.openTitle(9), 9)
        } finally {
            scene.close()
        }
    }
}
