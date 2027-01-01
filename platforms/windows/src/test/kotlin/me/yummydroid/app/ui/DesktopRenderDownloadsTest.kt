package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderDownloadsTest : DesktopRenderFixture() {
    @Test fun onlyAcceptedDownloadsLeaveTheTitle() = runBlocking(Dispatchers.Swing) {
        withDownloadTitle(1L) { state, downloads ->
            val sources = listOf(checkNotNull(state.details).videos.first())
            val plan = fixturePlan(sources, me.yummydroid.app.data.PreferredQuality.P720)

            state.startDownload(plan.copy(animeId = 2L), sources)
            state.startDownload(plan, emptyList())
            assertEquals(1L, state.visibleTitle)
            assertTrue(downloads.tasks.isEmpty())

            state.startDownload(plan, sources)
            assertEquals(BrowseSection.Downloads, state.section)
            assertNull(state.visibleTitle)
            assertEquals(1, downloads.tasks.size)
            state.back()
            assertEquals(1L, state.visibleTitle)
            state.startDownload(plan, sources)
            assertEquals(1L, state.visibleTitle)
            assertEquals(1, downloads.tasks.size)
        }
    }

    @Test fun downloadPagesKeepSelectionAcrossJumpQualityAndReturn() = runBlocking(Dispatchers.Swing) {
        withDownloadTitle(fixtures.longTitleId) { state, downloads ->
            withScene(state, 960, 540) {
                selectEpisodesAcrossPages()
                choose720p()
                scene.action("Серия 1181")
                scene.click(scene.action("Ветер"))
                settle()
                press(Key.Escape)
                settle()
                scene.action("Серия 1181")
                scene.visible("Выбрано 3 из 1181 · 2, 13, 1181")
                capture("download-pages-last")
                val submit = scene.semanticsOwners.last().rootSemanticsNode.descendants().first {
                    "Скачать" in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                }
                scene.click(submit)
                settle()
                assertEquals(listOf("2", "13", "1181"), downloads.tasks.map { it.video.episode })
                assertEquals(BrowseSection.Downloads, state.section)
                assertNull(state.visibleTitle)
                scene.visible("Очередь загрузок")
                scene.focused("Загрузки")
                press(Key.Escape)
                settle()
                assertEquals(fixtures.longTitleId, state.visibleTitle)
                scene.action("Скачать")
            }
        }
    }

    private fun RenderSession.selectEpisodesAcrossPages() {
        settle()
        scene.click(scene.action("Скачать"))
        settle()
        scene.action("Серия 1")
        scene.assertAbsent("Серия 13")
        val pager = scene.action("Перейти к серии").boundsInWindow
        scene.click(scene.action("Все доступные"))
        settle()
        scene.visible("Выбрано 1181 из 1181")
        scene.click(scene.action("Снять выбор"))
        settle()
        scene.click(scene.action("Серия 2"))
        settle()
        scene.click(scene.action("Далее"))
        settle()
        scene.focused("Далее")
        scene.assertAbsent("Серия 2")
        scene.click(scene.action("Серия 13"))
        settle()
        capture("download-pages")
        scene.click(scene.action("Далее"))
        settle()
        scene.focused("Далее")
        press(Key.DirectionLeft)
        scene.focused("Перейти к серии")
        press(Key.Enter)
        settle()
        typeInFocusedField("1181")
        press(Key.Enter)
        settle()
        scene.click(scene.action("Серия 1181"))
        settle()
        assertEquals(pager, scene.action("Перейти к серии").boundsInWindow)
    }

    @Test fun downloadPickerKeepsTypedRangeWhenChoosingQualityAndSkipsExistingFiles() = runBlocking(Dispatchers.Swing) {
        for ((width, height) in listOf(960 to 540, 1280 to 780)) {
            val root = temporary.newFolder()
            for (id in listOf(101, 104)) root.resolve("YummyDroid-1-$id.mp4").writeText("existing")
            withDownloadTitle(1L, root, mirroredVoices = true) { state, downloads ->
                withTimeout(5_000) { while (downloads.recordings?.size != 2) delay(5) }
                withScene(state, width, height) {
                    chooseProviderAndVoice()
                    selectMissingEpisodesByNumber()
                    choose720p()
                    scene.visible("Выбрано 4 из 10 · 2-3, 5, 9")
                    scene.visible("720p")
                    capture("download-picker")
                    val submit = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.last {
                        "Скачать" in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                    }
                    scene.click(submit)
                    settle()
                    assertTrue(downloads.tasks.all { it.video.player.contains("Kodik") })
                    assertEquals(listOf(102L, 103L, 105L, 109L), downloads.tasks.map { it.video.id })
                    assertTrue(downloads.tasks.all { it.quality == me.yummydroid.app.data.PreferredQuality.P720 })
                    assertEquals(BrowseSection.Downloads, state.section)
                    scene.visible("Очередь загрузок")
                    scene.rightClick(scene.action("Загрузки"))
                    settle()
                    assertEquals(1L, state.visibleTitle)
                    assertEquals(BrowseSection.Catalog, state.section)
                }
            }
        }
    }

    private fun RenderSession.chooseProviderAndVoice() {
        settle()
        scene.click(scene.action("Скачать"))
        settle()
        val initialProvider = scene.semanticsOwners.last().rootSemanticsNode.descendants()
            .flatMap { it.labels() }.first { it == "Aksor" || it == "Kodik" }
        scene.click(scene.action(initialProvider))
        settle()
        scene.visible("Kodik")
        scene.visible("Aksor")
        capture("download-sources")
        scene.click(scene.action("Kodik"))
        settle()
        scene.visible("Выбрано 0 из 10")
        scene.assertAbsent("Перейти к серии")
        scene.click(scene.action("Ветер"))
        settle()
        val voiceActions = scene.semanticsOwners.last().rootSemanticsNode.descendants()
            .filter { it.isEnabledAction() && !it.boundsInRoot.isEmpty }.flatMap { it.labels() }.toList()
        assertEquals(1, voiceActions.count { it == "Ветер" })
        assertEquals(1, voiceActions.count { it == "Волна" })
        assertTrue(voiceActions.none { "Kodik" in it || "Aksor" in it })
        capture("download-voices")
        scene.click(scene.action("Ветер"))
        settle()
    }

    private fun RenderSession.selectMissingEpisodesByNumber() {
        scene.click(scene.action("Все доступные"))
        settle()
        scene.visible("Выбрано 10 из 10 · 2-3, 5-12")
        scene.click(scene.action("Снять выбор"))
        settle()
        scene.click(scene.visible("Номера серий"))
        settle()
        typeInFocusedField("1–5, 9")
        scene.visible("Выбрано 4 из 10 · 2-3, 5, 9")
    }

    private suspend fun RenderSession.choose720p() {
        awaitLabel("720p", clickable = true)
        scene.click(scene.action("720p"))
        awaitLabel("720p", clickable = true)
        scene.click(scene.action("720p"))
        settle()
    }

    private suspend fun CoroutineScope.withDownloadTitle(
        id: Long,
        root: File = temporary.newFolder(),
        mirroredVoices: Boolean = false,
        check: suspend (DesktopState, DesktopDownloads) -> Unit,
    ) {
        val jobs = CoroutineScope(coroutineContext + Job())
        try {
            val downloads = fixtureDownloads(jobs, root) { _, _, _, _, _ -> awaitCancellation() }
            val catalog = fixtures.offlineCatalog(downloadable = true, mirroredVoices = mirroredVoices)
            val state = DesktopState(this, catalog, DesktopShelf(temporary.newFolder()), DesktopPlayback(), downloads)
            state.start()
            state.awaitLoaded()
            state.open(id)
            state.awaitLoaded()
            check(state, downloads)
        } finally {
            jobs.cancel()
        }
    }

    @Test fun savedTitleOpensOfflineEpisodesAndBackRestoresItsRow() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val video = VideoVariant(
            id = 3, animeId = 73, player = "Плеер", dubbing = "Русская озвучка", episode = "3",
            url = "", index = 2, durationSeconds = 1_440, views = 0,
        )
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(video, "Ночной причал", 1, complete = true))
        val file = directory.resolve(desktopMp4FileName(video)).apply { writeText("download") }
        val other = video.copy(id = 4, episode = "4", index = 3)
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(other, "Ночной причал", 2, complete = true))
        directory.resolve(desktopMp4FileName(other)).writeText("another")
        val shelf = DesktopShelf(temporary.newFolder())
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        shelf.localResume.save(0, key, DesktopLocalPosition(510_000, 1_440_000))
        val state = DesktopState(
            this, fixtures.offlineCatalog(), shelf, DesktopPlayback(),
            DesktopDownloads(this, directory),
        )
        state.start()
        state.awaitLoaded()
        state.select(BrowseSection.Downloads)
        withScene(state, 960, 540) {
            awaitLabel("Ночной причал", clickable = true)
            scene.assertAbsent("Открыть файл")
            scene.action("Обновить список")
            scene.click(scene.action("Ночной причал"))
            awaitLabel("Серии", clickable = true)
            assertTrue(state.details?.offlineMode == true)
            assertEquals(listOf(3L, 4L), state.details?.videos?.map { it.id })
            assertEquals(510_000L, state.episodeHistory(73).single().positionMs)
            scene.assertAbsent("Скачать")
            scene.assertAbsent("Материалы")
            scene.click(scene.action("Серии"))
            awaitLabel("Серия 3", clickable = true)
            scene.action("Серия 4")
            scene.rightClick(scene.action("Серия 3"))
            settle()
            scene.focused("Серии")
            scene.rightClick(scene.action("Серии"))
            awaitLabel("Ночной причал", clickable = true)
            settle()
            scene.focused("Ночной причал")
            scene.click(scene.action("Хранилище"))
            awaitLabel("Удалить аниме", clickable = true)
            scene.click(scene.action("Удалить аниме"))
            awaitLabel("Отмена", clickable = true)
            scene.focused("Отмена")
            scene.click(scene.action("Отмена"))
            settle()
            assertTrue(file.exists())
            scene.click(scene.action("Удалить аниме"))
            awaitLabel("Удалить", clickable = true)
            scene.click(scene.action("Удалить"))
            awaitLabel(russianText(R.string.ui_no_downloaded_episodes_yet))
            assertTrue(!file.exists())
            assertEquals(BrowseSection.Downloads, state.section)
            assertNull(state.selected)
        }
    }

    @Test fun localResumeDialogTakesFocusAndRightClickReturnsToDownloads() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val video = VideoVariant(
            id = 3, animeId = 73, player = "Плеер", dubbing = "Русская озвучка", episode = "3",
            url = "", index = 2, durationSeconds = 1_440, views = 0,
        )
        val file = directory.resolve(desktopMp4FileName(video)).apply { writeText("download") }
        val shelf = DesktopShelf(temporary.newFolder())
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        shelf.localResume.save(0, key, DesktopLocalPosition(510_000, 1_440_000))
        val state = DesktopState(
            this, fixtures.offlineCatalog(), shelf, DesktopPlayback(),
            DesktopDownloads(this, directory),
        )
        state.start()
        state.awaitLoaded()
        state.select(BrowseSection.Downloads)
        withScene(state, 960, 540) {
            awaitLabel(file.name, clickable = true)
            scene.assertAbsent("Открыть файл")
            scene.action("Обновить список")
            scene.click(scene.action(file.name))
            awaitLabel("Продолжить с 08:30")
            scene.focused("Продолжить с 08:30")
            capture("local-resume")
            val restart = scene.action("С начала").boundsInWindow
            val resume = scene.action("Продолжить с 08:30").boundsInWindow
            assertEquals(restart.top, resume.top, 1f)
            assertTrue(scene.activePanelBounds().width - (resume.right - restart.left) in 16f..54f)
            scene.rightClick(scene.action(russianText(R.string.ui_from_start)))
            settle()
            assertNull(state.localChoice)
            assertEquals(BrowseSection.Downloads, state.section)
            assertEquals(510_000L, state.positions[key]?.positionMs)
            scene.action(file.name)
        }
    }

    @Test fun windowsDownloadQueuePausesResumesAndCancelsOffline() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val childScope = CoroutineScope(coroutineContext + Job())
        val started = CompletableDeferred<Unit>()
        fun video(id: Long, episode: String) = me.yummydroid.app.data.VideoVariant(
            id = id, animeId = 73, player = "Локальный плеер", dubbing = "Русская озвучка", episode = episode,
            url = "https://media.invalid/$id.mp4", index = id.toInt(), durationSeconds = null, views = 0,
        )
        val complete = video(3, "3")
        val paused = video(4, "4")
        val active = video(5, "5")
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(complete, "Вечерний маяк", 1, complete = true))
        directory.resolve(desktopMp4FileName(complete)).writeBytes(ByteArray(2_048) { 7 })
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(paused, "Тихий город", 2))
        val downloads = fixtureDownloads(childScope, directory) { _, _, _, _, progress ->
            progress(3_145_728, 6_291_456)
            started.complete(Unit)
            awaitCancellation()
        }
        try {
            val state = DesktopState(
                this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(), downloads,
            )
            state.start()
            state.awaitLoaded()
            state.select(BrowseSection.Downloads)
            downloads.refresh()
            withTimeout(5_000) {
                while (downloads.tasks.size != 1 || downloads.recordings.orEmpty().size != 1) delay(5)
            }
            // The render fixture models the persisted byte counts. The transport test
            // creates a real interrupted transfer and verifies these values on restore.
            downloads.tasks.single().savedProgress(20_971_520L to 83_886_080L)
            assertTrue(downloads.enqueue(active, "Ветер над заливом"))
            withTimeout(5_000) { started.await() }
            withScene(state, 960, 540) {
                fun queueAction(title: String, label: String): SemanticsNode {
                    val text = scene.visible(title).boundsInRoot
                    return scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                        .filter {
                            label in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty &&
                                it.boundsInRoot.left >= text.right
                        }.minBy { kotlin.math.abs(it.boundsInRoot.top - text.top) }
                }
                awaitLabel("Вечерний маяк")
                awaitLabel("20.0 МБ из 80.0 МБ")
                awaitLabel("3.0 МБ из 6.0 МБ")
                capture("resume-queue")
                scene.click(queueAction("Ветер над заливом", "Приостановить загрузку"))
                awaitLabel("Продолжить загрузку")
                scene.click(queueAction("Ветер над заливом", "Продолжить загрузку"))
                awaitLabel("Приостановить загрузку")
                scene.click(queueAction("Ветер над заливом", "Отменить загрузку"))
                awaitLabel("Удалить из очереди")
                scene.click(queueAction("Тихий город", "Удалить из очереди"))
                awaitLabel("Вечерний маяк")
                assertTrue(downloads.tasks.isEmpty())
            }
        } finally {
            childScope.cancel()
        }
    }
}
