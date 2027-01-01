package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.AutoExportDocuments
import me.yummydroid.app.ExportFailure
import me.yummydroid.app.ExportProblem
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withOfflineFile
import me.yummydroid.app.exportCompletedDownload
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopDataDialogInteractionTest {
    private val navigation = SettingsNavigationState(mutableStateOf(false))
    private var historyClears = 0

    @Test
    fun guestCanClearLocalHistoryButCannotOpenSyncOrUnsupportedDataRemoval() {
        withSettingsWindow({ GuestSettings() }) {
            for (unavailable in listOf(SettingsChildDialog.History, SettingsChildDialog.ClearCache)) {
                navigation.open(unavailable)
                settle()
                assertNull(navigation.child)
            }
            navigation.open(SettingsChildDialog.ClearHistory)
            settle()
            assertTrue(shows(R.string.settings_confirm_clear_history))
            assertTrue(action(R.string.ui_cancel).config[SemanticsProperties.Focused])
            press(Key.Enter)
            assertNull(navigation.child)
            assertEquals(0, historyClears)

            navigation.open(SettingsChildDialog.ClearHistory)
            settle()
            activate(R.string.ui_clear)
            assertEquals(1, historyClears)
            assertNull(navigation.child)
        }
    }

    @Test
    fun dataRemovalRequiresExplicitConfirmationAndClosesBeforeClearing() {
        val removals = mutableListOf<SettingsChildDialog?>()
        val data = SettingsMenu.ClearData("25 МБ") { removals += navigation.child }
        navigation.open(SettingsChildDialog.ClearCache)
        withSettingsWindow({ GuestSettings(data) }) {
            assertTrue(shows(R.string.ui_downloaded_episodes_cached_anime_cards_and_local_playback_progress_wil))
            assertTrue(action(R.string.ui_cancel).config[SemanticsProperties.Focused])
            press(Key.Escape)
            assertNull(navigation.child)
            assertTrue(removals.isEmpty())

            navigation.open(SettingsChildDialog.ClearCache)
            settle()
            focus(action(R.string.preview_delete_data))
            press(Key.Enter)
            assertNull(removals.single())
            assertEquals(0, historyClears)
        }
    }

    @Composable
    private fun GuestSettings(data: SettingsMenu.ClearData? = null) {
        val menu = SettingsMenu(
            client = ClientSettings(AppSettings(), viewer = null, phone = false) { error("Unexpected preference write") },
            playback = SettingsMenu.Playback(),
            storage = SettingsMenu.Storage(
                autoExport = {}, clearData = data, resumeVisibility = { error("Unexpected downloads") },
                discussions = { error("Unexpected discussions") },
            ),
            history = SettingsMenu.History(
                signedIn = false, mode = SiteHistoryMode.Disabled, onChange = { error("Guest sync") },
                onClear = { historyClears++ },
            ),
            application = SettingsMenu.Application(about = { _, _ -> error("Unexpected help") }),
        )
        menu.SettingsChildDialogHost(navigation.child, navigation::open, navigation::dismiss)
    }

    @Test
    fun failedAndCancelledUploadConsentCanBeRetriedAndDisablingReadsStopsUploads() {
        val mode = mutableStateOf(SiteHistoryMode.Receive)
        val changes = mutableListOf<SiteHistoryMode>()
        val pending = CompletableDeferred<Unit>()
        var dismissed = 0
        withSettingsWindow({
            val site = SettingsMenu.SiteHistory(mode.value) { next ->
                changes += next
                when (changes.size) {
                    1 -> pending.await()
                    2 -> throw CancellationException()
                }
                mode.value = next
            }
            HistorySettings("История", site) { dismissed++ }
        }) {
            activate(R.string.settings_send_progress)
            assertTrue(disabled(R.string.settings_receive_history))
            assertTrue(disabled(R.string.ui_done))
            press(Key.Escape)
            assertEquals(0, dismissed)
            pending.completeExceptionally(IOException("Offline"))
            settle()
            assertTrue(shows(R.string.settings_save_failed))
            activate(R.string.settings_send_progress)
            assertFalse(shows(R.string.settings_save_failed))
            assertEquals(SiteHistoryMode.Receive, mode.value)
            activate(R.string.settings_send_progress)
            assertEquals(SiteHistoryMode.Synchronize, mode.value)
            activate(R.string.settings_receive_history)
            assertEquals(SiteHistoryMode.Disabled, mode.value)
            assertTrue(disabled(R.string.settings_send_progress))
            assertTrue(shows(R.string.settings_enable_history_first))
            assertEquals(List(3) { SiteHistoryMode.Synchronize } + SiteHistoryMode.Disabled, changes)
            press(Key.Escape)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun dismissingDuringCacheMeasurementCancelsItAndAnInterruptedClearCanBeRetried() {
        val open = mutableStateOf(true)
        var cancelled = false
        var attempts = 0
        val cache = SettingsMenu.ImageCache(
            size = {
                if (!cancelled) try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
                "12 МБ"
            },
            clear = { if (++attempts == 1) throw CancellationException() },
        )
        withSettingsWindow({ if (open.value) ImageCacheSettings("Кэш", cache) { open.value = false } }) {
            assertTrue(shows(R.string.settings_cache_computing))
            activate(R.string.ui_cancel)
            assertTrue(cancelled)
            assertEquals(0, attempts)
            open.value = true
            settle()
            activate(R.string.ui_clear_cache)
            assertFalse(shows(R.string.settings_cache_clear_failed))
            assertFalse(shows(R.string.settings_cache_cleared))
            activate(R.string.ui_clear_cache)
            assertEquals(2, attempts)
            assertTrue(shows(R.string.settings_cache_cleared))
            assertTrue(action(R.string.ui_done).config[SemanticsProperties.Focused])
        }
    }

    @Test
    fun downloadedEpisodeCountStaysWithItsVoiceWhenSelectionMovesByKeyboard() {
        val first = mutableStateOf(true)
        var dismissed = 0
        withSettingsWindow({
            ShelfDialog("Озвучка", { dismissed++ }) {
                DialogRadioRow("Студия А", first.value, { first.value = true }, subtitle = "Русский", downloadedCount = 3)
                DialogRadioRow("Студия Б", !first.value, { first.value = false })
            }
        }) {
            fun voice(label: String) = nodes().single {
                it.hasTestLabel(label) && it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton
            }
            assertTrue(voice("Студия А").config[SemanticsProperties.Focused])
            assertFalse(shows("0"))
            press(Key.DirectionDown)
            assertTrue(voice("Студия Б").config[SemanticsProperties.Focused])
            assertTrue(voice("Студия А").config[SemanticsProperties.Selected])
            press(Key.Enter)
            assertTrue(voice("Студия Б").config[SemanticsProperties.Selected])
            assertFalse(voice("Студия А").config[SemanticsProperties.Selected])
            assertTrue(voice("Студия А").testSubtree().any { it.hasTestLabel("3") })
            assertFalse(voice("Студия Б").testSubtree().any { it.hasTestLabel("3") })
            press(Key.Escape)
            assertEquals(1, dismissed)
        }
    }
}

class DesktopAutoExportFailureTest {
    @get:Rule val temporary = TemporaryFolder()
    private val folder = DesktopExportFolder(null, null)
    private val episode = VideoVariant(
        id = 7L, animeId = 12L, player = "Local", dubbing = "Voice", episode = "1",
        url = "", index = 1, durationSeconds = null, views = 0L,
    )

    @Test
    fun missingSelectedRecordingAndCopyFailuresReturnWarningsWithoutLosingTheDownload() = runBlocking {
        val target = temporary.newFolder()
        folder.select(target)
        val source = temporary.newFile("episode.mp4").apply { writeText("download") }
        val saved = episode.withOfflineFile(OfflineVideoFile(source.toURI().toString(), bytes = source.length()))
        val missing = saved.copy(localPlaybackUrl = "file:///missing.mp4")
        val warning = exportCompletedDownload(folder, "Title", missing, { error("Missing source") }, { true },
            folder::documents) { _, _, _ -> error("Wrong recording") }
        assertEquals(R.string.export_source_error, warning)

        for ((problem, message) in listOf(
            ExportProblem.Source to R.string.export_source_error,
            ExportProblem.Unsupported to R.string.export_format_error,
            ExportProblem.Destination to R.string.auto_export_failed,
        )) {
            val result = exportCompletedDownload(folder, "Title", saved, { "Episode 1" }, { true },
                folder::documents) { file, part, current ->
                assertEquals(saved.localPlaybackUrl, file.playbackUrl)
                assertTrue(current())
                part.writeText("partial")
                throw ExportFailure(problem)
            }
            assertEquals(message, result)
            assertTrue(target.listFiles()!!.isEmpty())
        }
        assertEquals("download", source.readText())
    }

    @Test
    fun cancellationPropagatesAndAStalePartialFileHasItsOwnWarning() = runBlocking {
        val target = temporary.newFolder()
        folder.select(target)
        val saved = episode.withOfflineFile(OfflineVideoFile("file:///offline/1.mp4", bytes = 48L))
        assertFailsWith<CancellationException> {
            exportCompletedDownload(folder, "Title", saved, { "Episode 1" }, { true }, folder::documents) { _, part, _ ->
                part.writeText("partial")
                throw CancellationException()
            }
        }
        assertTrue(target.listFiles()!!.isEmpty())

        val locked = object : AutoExportDocuments<File> by folder.documents(target) {
            override fun delete(temporary: File) = false
        }
        val result = exportCompletedDownload(folder, "Title", saved, { "Episode 1" }, { true }, { locked }) { _, part, _ ->
            part.writeText("partial")
            throw IOException("Out of space")
        }
        assertEquals(R.string.export_incomplete, result)
        assertEquals("part", target.listFiles()!!.single().extension)
    }
}
