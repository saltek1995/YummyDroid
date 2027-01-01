package me.yummydroid.app.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.Density
import java.awt.Color
import java.awt.FileDialog
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage.Russian
import me.yummydroid.app.data.EditableCommunityProfile
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.writeJson
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.readLibraryFile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.Request

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopTransferBoundaryTest : DesktopRenderFixture() {
    private val transfers = CopyOnWriteArrayList<Request>()
    private val viewer = UserProfile(42, "Юки", "")

    private fun catalog(): DesktopCatalog {
        val api = offlineCommunityApi { request ->
            val path = request.url.encodedPath
            when {
                path == "/anime" && request.url.queryParameter("mal_ids") == null -> "[]"
                path == "/video/watch-history" -> "[]"
                path == "/anime" -> {
                    transfers += request
                    """[
                        {"anime_id":7,"remote_ids":{"myanimelist_id":901}},
                        {"anime_id":8,"remote_ids":{"myanimelist_id":902},"user":{"list":{"list":{"id":2}}}}
                    ]"""
                }
                path == "/anime/7/list" -> {
                    transfers += request
                    when {
                        request.method == "PUT" -> "true"
                        transfers.any { it.method == "PUT" } -> """{"list":1,"is_favorite":true}"""
                        else -> """{"list":null,"is_favorite":true}"""
                    }
                }
                path == "/users/42/lists" -> {
                    transfers += request
                    """[
                        {"anime_id":7,"title":"Ветер","remote_ids":{"shikimori_id":51,"myanimelist_id":901},
                         "user":{"list":{"list":{"id":2}}}},
                        {"anime_id":8,"title":"Без внешнего ID","user":{"list":{"list":{"id":1}}}}
                    ]"""
                }
                else -> error("Unexpected offline request: $path")
            }
        }
        return DesktopCatalog(api) { true }
    }

    @Test
    fun compressedImportPreviewsConflictsAndAppliesOnlyTheNewMark() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(catalog(), profile = viewer)
        val source = temporary.newFile("список.xml.gz")
        GZIPOutputStream(source.outputStream()).bufferedWriter().use {
            it.write("""<myanimelist>
                <anime><series_animedb_id>901</series_animedb_id><my_status>Plan to Watch</my_status></anime>
                <anime><series_animedb_id>902</series_animedb_id><my_status>Dropped</my_status></anime>
            </myanimelist>""")
        }
        val imported = transfer(state, { title, filter, mode ->
            assertEquals(russianText(R.string.library_import), title)
            assertEquals("*.xml;*.xml.gz;*.gz;*.json", filter)
            assertEquals(FileDialog.LOAD, mode)
            source
        }) {
            scene.click(scene.action(russianText(R.string.library_import)))
            awaitLabel(desktopText(Russian, R.string.library_import_summary, 1, 1, 0, 0))
            assertEquals(listOf("901", "902"), transfers.single().url.queryParameterValues("mal_ids"))
            scene.click(scene.action(desktopText(Russian, R.string.library_apply, 1)))
            awaitLabel(desktopText(Russian, R.string.library_imported, 1, 0))
        }
        assertTrue(imported)
        assertEquals(listOf("GET", "GET", "PUT", "GET"), transfers.map { it.method })
        assertTrue(transfers.all { it.header("Authorization") == "Bearer offline-session" })
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), state.viewerMarks[7L])
        assertNull(state.viewerMarks[8L])
    }

    @Test
    fun localChangeSavedAfterPreviewStopsImportBeforeTheFirstWrite() = runBlocking(Dispatchers.Swing) {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = startWithCatalog(catalog(), shelf, viewer)
        val source = temporary.newFile("library.xml").apply {
            writeText("""<myanimelist><anime><series_animedb_id>901</series_animedb_id>
                <my_status>Plan to Watch</my_status></anime></myanimelist>""")
        }
        val imported = transfer(state, { _, _, _ -> source }) {
            scene.click(scene.action(russianText(R.string.library_import)))
            val apply = desktopText(Russian, R.string.library_apply, 1)
            awaitLabel(apply, clickable = true)
            // A second editor saved its change before the screen received the update.
            shelf.editDirectory.resolve("42.json").writeJson(listOf<OfflineAccountAction>(OfflineAccountAction.Favorite(7L, true)))
            scene.click(scene.action(apply))
            awaitLabel(russianText(R.string.library_sync_required))
        }
        assertFalse(imported)
        assertEquals(listOf("GET", "GET"), transfers.map { it.method })
        assertTrue(state.viewerMarks.isEmpty())
    }

    @Test
    fun cancelledImportCanBeRetriedAndTruncatedArchiveNeverReachesTheCatalog() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(catalog(), profile = viewer)
        val broken = temporary.newFile("partial.xml.gz").apply { writeBytes(byteArrayOf(0x1f, 0x8b.toByte())) }
        var choices = 0
        val imported = transfer(state, { _, _, _ -> if (++choices == 1) null else broken }) {
            val open = russianText(R.string.library_import)
            scene.click(scene.action(open))
            awaitChoice { choices == 1 }
            awaitLabel(open, clickable = true)
            scene.click(scene.action(open))
            awaitLabel(desktopText(Russian, R.string.library_transfer_failed, 0))
        }
        assertFalse(imported)
        assertEquals(2, choices)
        assertTrue(transfers.isEmpty())
        assertTrue(state.viewerMarks.isEmpty())
    }

    @Test
    fun cancelledSaveRetainsThePreviewAndRetryReplacesOnlyTheSelectedFile() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(catalog(), profile = viewer)
        val directory = temporary.newFolder()
        val destination = directory.resolve("список.json").apply { writeText("old data") }
        var choices = 0
        val imported = transfer(state, { title, name, mode ->
            assertEquals(russianText(R.string.library_save_file), title)
            assertEquals("Shikimori.json", name)
            assertEquals(FileDialog.SAVE, mode)
            if (++choices == 1) null else destination
        }) {
            previewExport(R.string.library_shikimori_format)
            val save = russianText(R.string.library_save_file)
            scene.click(scene.action(save))
            awaitChoice { choices == 1 }
            awaitLabel(save, clickable = true)
            assertEquals("old data", destination.readText())
            scene.click(scene.action(save))
            awaitLabel(desktopText(Russian, R.string.library_exported, 1))
        }
        assertFalse(imported)
        assertEquals(2, choices)
        assertEquals("/users/42/lists", transfers.single().url.encodedPath)
        assertEquals(setOf(destination), directory.listFiles()!!.toSet())
        val file = readLibraryFile(destination.inputStream())
        assertEquals(LibraryFormat.Shikimori, file.format)
        assertEquals(mapOf(51L to UserAnimeListMark.Watched), file.statuses)
        assertTrue("Ветер" in destination.readText())
        assertFalse("offline-session" in destination.readText())
    }

    @Test
    fun signedOutViewerCannotSaveAnEarlierExportPreview() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(catalog(), profile = viewer)
        val destination = temporary.newFile().apply { writeText("preserve") }
        val imported = transfer(state, { _, name, _ ->
            assertEquals("MyAnimeList.xml", name)
            destination
        }) {
            previewExport(R.string.library_mal_format)
            state.logout()
            assertNull(state.libraryTransferAccess())
            scene.click(scene.action(russianText(R.string.library_save_file)))
            awaitLabel(desktopText(Russian, R.string.library_transfer_failed, 0))
        }
        assertFalse(imported)
        assertEquals("preserve", destination.readText())
        assertEquals(1, transfers.size)
    }

    @Test
    fun failedReplacementDiscardsStagingAndKeepsTheOriginalDirectory() {
        val directory = temporary.newFolder()
        val target = directory.resolve("library.xml").apply { mkdir() }
        val original = target.resolve("existing").apply { writeText("preserve") }
        assertFailsWith<IOException> { saveLibraryExport(target.toPath(), "<myanimelist/>".encodeToByteArray()) }
        assertEquals("preserve", original.readText())
        assertEquals(setOf(target), directory.listFiles()!!.toSet())
    }

    private suspend fun RenderSession.previewExport(format: Int) {
        scene.click(scene.action(desktopText(Russian, R.string.library_export, russianText(format))))
        awaitLabel(desktopText(Russian, R.string.library_export_summary, 1, 1))
        scene.action(russianText(R.string.library_save_file))
    }

    private suspend fun RenderSession.awaitChoice(chosen: () -> Boolean) = withTimeout(5_000) {
        while (!chosen()) {
            settle()
            delay(5)
        }
    }

    private suspend fun CoroutineScope.transfer(
        state: DesktopState,
        choose: DesktopFileChooser,
        check: suspend RenderSession.() -> Unit,
    ): Boolean {
        val access = assertNotNull(state.libraryTransferAccess(choose))
        var result: Boolean? = null
        val scene = ImageComposeScene(960, 720, Density(1f), coroutineContext = coroutineContext) {
            val edits = state.accountEdits
            LaunchedEffect(edits) { edits?.observe() }
            YummyDroidTheme { ShelfTheme { access.dialog { result = it } } }
        }
        try {
            val session = RenderSession(scene, 960, 720)
            session.awaitLabel(russianText(R.string.library_import), clickable = true)
            session.check()
            // The result replaces the focused action. Wait for the dialog's keyboard
            // target to take focus before delivering a single Escape.
            session.awaitChoice { scene.focusedNodes().isNotEmpty() }
            session.press(Key.Escape)
            return assertNotNull(result)
        } finally {
            scene.close()
        }
    }

    @Test
    fun cancelledOrInvalidSelectionPreservesThePreparedAvatarAndItsPreview() = runBlocking(Dispatchers.Swing) {
        val editor = ProfileEditorState(
            viewer.id, load = { EditableCommunityProfile(viewer.id, "", null, emptyMap()) },
            writeImage = { _, _ -> error("Preview must not upload images") },
            writeFields = { _, _ -> error("Preview must not change profile fields") },
            refresh = { error("Preview must stay local") },
        )
        editor.runStage()
        val avatar = temporary.newFile("аватар.png")
        val source = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        for (x in 0..3) for (y in 0..3) source.setRGB(x, y, Color.RED.rgb)
        assertTrue(ImageIO.write(source, "png", avatar))
        var selected: File? = null
        val titles = mutableListOf<String>()
        lateinit var picker: ProfileImagePicker
        var preview: ImageBitmap? = null
        val scene = ImageComposeScene(300, 300, Density(1f), coroutineContext = coroutineContext) {
            val current = rememberProfileImagePicker(editor) { title, filter, mode ->
                titles += title
                assertEquals(FileDialog.LOAD, mode)
                assertEquals("*.png;*.jpg;*.jpeg;*.webp", filter)
                selected
            }
            val bitmap = editor.images[ProfileImageKind.Avatar]?.let { profileImageBitmap(it) }
            SideEffect {
                picker = current
                preview = bitmap
            }
        }
        try {
            val frames = DesktopDialogFrames(scene, 3, 32_000_000L)
            frames.settle()
            suspend fun pick(kind: ProfileImageKind, file: File?) {
                selected = file
                picker.choose(kind)
                withTimeout(5_000) { while (editor.preparing != null) { frames.settle(); delay(5) } }
                frames.settle()
            }
            pick(ProfileImageKind.Avatar, avatar)
            val prepared = assertNotNull(editor.images[ProfileImageKind.Avatar])
            val image = assertNotNull(preview)
            assertEquals(250, image.width)
            assertEquals(250, image.height)
            assertEquals(Color.RED.rgb, image.toPixelMap()[125, 125].toArgb())
            pick(ProfileImageKind.Avatar, null)
            assertNull(editor.imageError)
            assertSame(prepared, editor.images[ProfileImageKind.Avatar])
            pick(ProfileImageKind.Banner, temporary.newFile("invalid.png"))
            assertEquals(ProfileImageKind.Banner, editor.imageError)
            assertEquals(setOf(ProfileImageKind.Avatar), editor.images.keys)
            assertSame(image, preview)
            assertTrue(editor.canSave)
            assertEquals(
                listOf(R.string.profile_choose_avatar, R.string.profile_choose_avatar, R.string.profile_choose_banner)
                    .map(::russianText),
                titles,
            )
        } finally {
            scene.close()
        }
    }
}
