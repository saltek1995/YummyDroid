package me.yummydroid.app.data

import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OfflineAnimeEntryTest {
    @Test
    fun pausedHlsSurvivesReopeningRefreshingAndRemovingTheLastCompletedSibling() = runBlocking {
        val directory = Files.createTempDirectory("offline-resume").toFile()
        try {
            val storage = OfflineAnimeStorage(directory)
            val details = animeDetails()
            val first = video(41, "1", "CVH", emptyList())
            val second = video(42, "2", "CVH", emptyList())
            val videos = listOf(first, second)
            val complete = storage.targetFile(first).apply { writeText("episode one") }
            OfflineDownloadRegistry(directory).upsert(first, offlineFile(complete.toURI().toString(), complete.length()))
            storage.saveAnime(details, videos)

            val plan = HlsSingleFilePlan(
                mediaSequence = 0, initUrl = null, outputExtension = "ts", variantBandwidth = 0,
                segments = (1..2).map { HlsMediaSegment("https://example.test/$it.ts", null, 6.0) },
            )
            val target = storage.targetFile(second, "ts", "720p")
            fun session() = HlsDownloadSession(target, plan, "720p", "Voice", temp = target.singleTrackPart(hls = true))
            val writer = session()
            val pause = IOException("Pause after the first committed segment")
            storage.withDownload(details.id) {
                writer.prepareResume()
                assertSame(pause, assertFailsWith<IOException> {
                    writer.writeRemaining(onProgress = { throw pause }) { index ->
                        assertEquals(0, index)
                        writer.temp.appendText("segment")
                        7
                    }
                })
            }
            val state = writer.temp.hlsStateFile()
            val checkpoint = state.readText()
            val pausedAt = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(7)
            for (file in listOf(writer.temp, state)) assertTrue(file.setLastModified(pausedAt))

            // Before the queue is readable, a paired checkpoint still represents resumable work.
            val reopened = OfflineAnimeStorage(directory)
            assertEquals(listOf(first.id), reopened.read(details.id)!!.downloadedVideos.map { it.id })
            reopened.saveAnime(details, videos)
            assertTrue(complete.isFile)
            val withQueue = OfflineAnimeStorage(directory) { setOf(second.id) }
            withQueue.deleteVideo(details.id, first.id)
            assertFalse(complete.exists())
            assertEquals(null, withQueue.read(details.id))
            assertFalse(target.exists())
            val resumed = session().apply { prepareResume() }
            assertEquals(1, resumed.nextSegmentIndex)
            assertEquals("segment", resumed.temp.readText())
            assertEquals(checkpoint, state.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun refreshingOneEpisodeKeepsOtherRegisteredSlotsOnly() {
        val directory = java.nio.file.Files.createTempDirectory("offline-retry").toFile()
        try {
            val storage = OfflineAnimeStorage(directory)
            val registry = OfflineDownloadRegistry(directory)
            val episodes = (1..3).map { number ->
                val item = video(number.toLong(), number.toString(), "CVH", emptyList())
                val payload = storage.targetFile(item).apply { writeBytes(ByteArray(64)) }
                val file = offlineFile(payload.toURI().toString(), payload.length())
                if (number != 3) registry.upsert(item, file)
                item.copy(localFiles = listOf(file))
            }
            storage.saveAnime(animeDetails(), episodes)
            storage.saveAnime(animeDetails(), listOf(episodes[1]))
            val saved = OfflineAnimeStorage(directory).read(1L)!!
            assertEquals(listOf(1L, 2L), saved.downloadedVideos.map { it.id })
            assertEquals(setOf(1L, 2L), saved.videos.map { it.id }.toSet())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun inventoryValidatesRegisteredMediaWithoutWalkingEpisodeFolders() {
        val directory = java.nio.file.Files.createTempDirectory("offline-inventory").toFile()
        try {
            val storage = OfflineAnimeStorage(directory)
            val video = video(11, "1", "CVH", emptyList())
            val payload = storage.targetFile(video)
            java.io.RandomAccessFile(payload, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES) }
            val file = offlineFile(payload.toURI().toString(), payload.length())
            val entry = offlineEntry(listOf(video.copy(localFiles = listOf(file))))
            java.io.File(directory, OFFLINE_ANIME_INDEX_FILE_NAME).writeJson(mapOf(1L to entry))
            assertEquals(emptyList(), storage.readAll())
            OfflineDownloadRegistry(directory).upsert(video, file)
            val stale = java.io.File(payload.parentFile, "stale.part").apply {
                writeText("partial")
                check(setLastModified(System.currentTimeMillis() - 24 * 60 * 60 * 1000L))
            }
            java.io.RandomAccessFile(payload, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 512L) }
            assertEquals(payload.length(), storage.readAll().single().totalBytes)
            assertEquals(true, stale.exists())
            assertEquals(payload.length(), storage.read(1L)!!.totalBytes)
            assertEquals(false, stale.exists())
            check(payload.delete())
            assertEquals(emptyList(), storage.readAll())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun offlineCardRefreshKeepsRegisteredDownloadsAndDoesNotTrustIndexOnlyFiles() {
        val directory = java.nio.file.Files.createTempDirectory("offline-card-refresh").toFile()
        try {
            val payload = java.io.File(directory, "existing.mp4")
            java.io.RandomAccessFile(payload, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 1024L) }
            val file = offlineFile(payload.toURI().toString(), payload.length())
            val local = video(11, "1", "CVH", listOf(file))
            val entry = offlineEntry(listOf(local))
            java.io.File(directory, OFFLINE_ANIME_INDEX_FILE_NAME).writeJson(mapOf(1L to entry))
            val storage = OfflineAnimeStorage(directory)
            assertEquals(null, storage.read(1), "Unregistered files were never treated as available downloads")
            assertEquals(true, payload.exists())

            OfflineDownloadRegistry(directory).upsert(local, file)
            assertEquals(payload.length(), storage.read(1)!!.videos.single().offlineFiles.single().bytes)
            storage.saveAnime(entry.details.copy(title = "Updated"), listOf(local.withoutLocalPlayback()))
            val restored = OfflineAnimeStorage(directory).read(1)!!
            assertEquals("Updated", restored.details.title)
            assertEquals(file.playbackUrl, restored.videos.single().offlineFiles.single().playbackUrl)
            assertEquals(true, payload.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun openingOnlineCardsDoesNotCreateOrRewriteTheOfflineCatalog() {
        val directory = java.nio.file.Files.createTempDirectory("online-card-offline-index").toFile()
        try {
            val storage = OfflineAnimeStorage(directory)
            val index = java.io.File(directory, OFFLINE_ANIME_INDEX_FILE_NAME)
            val videos = listOf(video(11, "1", "CVH", emptyList()))
            storage.saveAnime(animeDetails(), videos)
            assertEquals(false, index.exists(), "Online-only metadata belongs in the content cache")

            // Previously visited online titles may still exist in an older global index.
            index.writeJson(mapOf(99L to offlineEntry(emptyList())))
            val previous = index.readText()
            repeat(5) { offset ->
                val id = offset + 1L
                assertEquals(null, storage.read(id))
                storage.saveAnime(animeDetails().copy(id = id), videos.map { it.copy(animeId = id) })
            }
            assertEquals(previous, index.readText(), "Browsing must not rewrite unrelated offline metadata")
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun droppedConnectionUsesTheRegisteredTitleButSiteErrorsStillReachRetry() = kotlinx.coroutines.runBlocking<Unit> {
        val directory = java.nio.file.Files.createTempDirectory("title-connection-loss").toFile()
        var failure: java.io.IOException = java.net.SocketException("disconnected")
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { throw failure }.build()
        try {
            val payload = java.io.File(directory, "episode.mp4")
            java.io.RandomAccessFile(payload, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES) }
            val local = video(11, "1", "CVH", listOf(offlineFile(payload.toURI().toString(), payload.length())))
            OfflineDownloadRegistry(directory).upsert(local, local.localFiles.single())
            java.io.File(directory, OFFLINE_ANIME_INDEX_FILE_NAME).writeJson(mapOf(1L to offlineEntry(listOf(local))))
            val repository = YummyAnimeRepository(
                api = YummyAnimeApi(client), offlineStorage = OfflineAnimeStorage(directory), isNetworkAvailable = { true },
            )
            val response = repository.getAnimeWithVideos(1)
            assertEquals(true, response.offlineFallback)
            assertEquals(local.id, response.value.second.single().id)
            failure = ApiHttpException(403, "access")
            assertFailsWith<ApiHttpException> { repository.getAnimeWithVideos(1) }
            assertFailsWith<OfflineTitleUnavailableException> { repository.getOfflineAnimeWithVideos(2) }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            directory.deleteRecursively()
        }
    }

    @Test
    fun legacyOfflineIndexAndEveryRepositoryFallbackUseNeutralMetadataWithAccountOverlay() = kotlinx.coroutines.runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("offline-account").toFile()
        val auth = AuthStorage(InMemoryPlaybackPreferences())
        val subscriptions = AccountVideoSubscriptionStorage(InMemoryPlaybackPreferences())
        val payload = java.io.File(directory, "episode.mp4")
        java.io.RandomAccessFile(payload, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 1024) }
        val local = video(11, "1", "CVH", listOf(offlineFile(payload.toURI().toString(), payload.length()))).copy(subscribed = true)
        OfflineDownloadRegistry(directory).upsert(local, local.localFiles.single())
        val entry = offlineEntry(listOf(local)).let { it.copy(anime = it.anime.copy(userRating = 9), details = it.details.copy(userRating = 9)) }
        java.io.File(directory, OFFLINE_ANIME_INDEX_FILE_NAME).writeJson(mapOf(1L to entry))
        val offline = OfflineAnimeStorage(directory)
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { throw java.io.IOException("offline") }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth, offlineStorage = offline,
            subscriptionState = subscriptions, isNetworkAvailable = { false })
        subscriptions.rememberVideos(42, listOf(local))
        try {
            assertEquals(null, offline.read(1)!!.details.userRating)
            assertEquals(false, offline.read(1)!!.videos.single().subscribed)
            for (userId in listOf(42L, 84L, null, 42L)) {
                if (userId == null) auth.clear() else auth.saveSession("token-$userId", UserProfile(userId, "user", ""))
                val expected = userId == 42L
                val direct = repository.getOfflineAnimeWithVideos(1).value
                assertEquals(null, direct.first.userRating)
                assertEquals(expected, direct.second.single().subscribed)
                assertEquals(expected, repository.getAnimeWithVideos(1).value.second.single().subscribed)
                assertEquals(expected, repository.getVideos(1).single().subscribed)
                assertEquals(expected, repository.offlineAnime().single().videos.single().subscribed)
                assertEquals(false, repository.offlineInventory().single().videos.single().subscribed)
            }
            offline.saveAnime(entry.details, entry.videos)
            val saved = java.io.File(directory, OFFLINE_ANIME_INDEX_FILE_NAME).readJsonOrNull<Map<Long, OfflineAnimeEntry>>()!!.getValue(1L)
            assertEquals(null, saved.details.userRating)
            assertEquals(false, saved.videos.single().subscribed)
            assertEquals(true, payload.exists())
            val browse = repository.getFeatured(BrowseFilters(userMarks = setOf("4")))
            assertEquals(listOf(1L), browse.value.map { it.id })
            assertEquals(setOf(OfflineFilterField.UserMarks, OfflineFilterField.Sort), browse.unsupportedOfflineFilters)
        } finally { directory.deleteRecursively(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }

    @Test
    fun offlineFiltersUseCanonicalIdentityAndMetadataEpisodeCount() {
        val entry = offlineEntry(listOf(video(11, "1", "CVH", listOf(offlineFile("file:///one.mp4", 320_000)))))
            .let { it.copy(details = it.details.copy(
                title = "Їжак і ґанок", episodeCount = 12, status = "Вышел", type = "ТВ сериал", minAge = "PG-13",
                genreTags = listOf(FilterOption("Приключения", "adventure")),
                studios = listOf(FilterOption("Studio", "10")), creators = listOf(FilterOption("Creator", "1")),
            )) }
        val filters = BrowseFilters(genres = setOf("https://site.test/genres/adventure/?lang=ru"),
            statuses = setOf("released"), types = setOf("tv"), episodeFrom = 12, episodeTo = 12,
            ageRatings = setOf("3"), studios = setOf("10"), creators = setOf("1"))
        assertEquals(listOf(1L), listOf(entry).filteredOfflineAnime("їжак і ґанок", filters).map { it.id })
        assertEquals(emptyList(), listOf(entry).filteredOfflineAnime(filters = filters.copy(studios = setOf("1"))))
        assertEquals(emptyList(), listOf(entry).filteredOfflineAnime(filters = filters.copy(creators = setOf("10"))))
        assertEquals(emptyList(), listOf(entry).filteredOfflineAnime(filters = filters.copy(genres = setOf(""))))
        assertEquals(emptyList(), listOf(entry).filteredOfflineAnime("єжак", filters))
    }

    @Test
    fun unsupportedFiltersAreExplicitAndOrderingIsStable() {
        val one = offlineEntry(emptyList()).let { it.copy(details = it.details.copy(ratingDetails = RatingDetails(counters = 40))) }
        val two = one.copy(anime = one.anime.copy(id = 2), details = one.details.copy(id = 2, ratingDetails = RatingDetails(counters = 3)))
        val filters = BrowseFilters(userMarks = setOf("4"), excludedUserMarks = setOf("0"), seasons = setOf("winter"), translates = setOf("dubbing"), sort = AnimeSort.Random)
        val policy = filters.offlineFilterPolicy(listOf(one, two))
        assertEquals(setOf(OfflineFilterField.UserMarks, OfflineFilterField.Seasons, OfflineFilterField.Translations, OfflineFilterField.Sort), policy.unsupportedFields)
        assertEquals(setOf("4"), filters.userMarks)
        assertEquals(listOf(2L, 1L), listOf(one, two).filteredOfflineAnime(filters = filters).map { it.id })
        assertEquals(listOf(1L, 2L), listOf(one, two).filteredOfflineAnime(filters = BrowseFilters(sort = AnimeSort.RatingCounters)).map { it.id })
    }

    @Test
    fun offlineGenresRequireAllIncludedGenresButStudiosAcceptAnySelectedStudio() {
        val action = offlineEntry(emptyList()).let { it.copy(details = it.details.copy(
            genreTags = listOf(FilterOption("Action", "action")),
            studios = listOf(FilterOption("Studio", "10")),
        )) }
        val both = action.copy(anime = action.anime.copy(id = 2), details = action.details.copy(id = 2,
            genreTags = action.details.genreTags + FilterOption("Fantasy", "fantasy")))
        val filters = BrowseFilters(genres = setOf("action", "fantasy"), studios = setOf("10", "20"))
        assertEquals(listOf(2L), listOf(action, both).filteredOfflineAnime(filters = filters).map { it.id })
        assertEquals(emptyList(), listOf(action, both).filteredOfflineAnime(filters = filters.copy(excludedGenres = setOf("fantasy"))))
    }

    @Test
    fun offlineSortUsesExplicitDirectionAndAgeLabelsUseCurrentApiCodes() {
        val one = offlineEntry(emptyList())
        val two = one.copy(anime = one.anime.copy(id = 2), details = one.details.copy(id = 2))
        for ((forward, expected) in listOf(true to listOf(1L, 2L), false to listOf(2L, 1L))) {
            assertEquals(expected, listOf(one, two).filteredOfflineAnime(
                filters = BrowseFilters(sort = AnimeSort.Id, sortForward = forward)).map { it.id })
        }
        for ((title, value) in listOf("G" to "1", "PG" to "2", "PG-13" to "3", "R-17+" to "4", "R+" to "5")) {
            assertEquals(value, title.offlineAgeRatingKey())
            val entry = one.copy(details = one.details.copy(minAge = title))
            assertEquals(listOf(1L), listOf(entry).filteredOfflineAnime(filters = BrowseFilters(ageRatings = setOf(value))).map { it.id })
            assertEquals(emptyList(), listOf(entry).filteredOfflineAnime(filters = BrowseFilters(ageRatings = setOf(if (value == "1") "2" else "1"))))
        }
    }

    @Test
    fun offlineSnapshotsAreNeutralAndSubscriptionOverlayBelongsToAccount() {
        val preferences = InMemoryPlaybackPreferences()
        val store = AccountVideoSubscriptionStorage(preferences)
        val video = video(11, "1", "CVH", emptyList()).copy(subscribed = true)
        val entry = offlineEntry(listOf(video)).let { it.copy(anime = it.anime.copy(userRating = 9), details = it.details.copy(userRating = 9)) }
        val neutral = entry.withoutAccountPersonalization()
        assertEquals(null, neutral.anime.userRating)
        assertEquals(null, neutral.details.userRating)
        assertEquals(false, neutral.videos.single().subscribed)
        store.rememberVideos(42, listOf(video, video.copy(id = 12, episode = "2")))
        val restored = AccountVideoSubscriptionStorage(preferences)
        assertEquals(true, restored.overlay(42, neutral.videos).single().subscribed)
        assertEquals(false, restored.overlay(84, entry.videos).single().subscribed)
        assertEquals(false, restored.overlay(null, entry.videos).single().subscribed)
        restored.setSubscribed(42, 12, false)
        assertEquals(false, store.overlay(42, entry.videos).single().subscribed)
        store.rememberSubscriptions(42, listOf(VideoSubscription(1, "", "", "CVH", "AniLibria", videoId = 12)))
        assertEquals(true, restored.overlay(42, neutral.videos).single().subscribed)
        restored.rememberSubscriptions(42, emptyList())
        assertEquals(false, store.overlay(42, neutral.videos).single().subscribed)
    }

    @Test
    fun countsDownloadedEpisodesUniquelyAndKeepsFileVariantsSeparate() {
        val entry = offlineEntry(
            videos = listOf(
                video(
                    id = 11,
                    episode = "1",
                    player = "CVH",
                    localFiles = listOf(offlineFile("file:///episode-1-cvh-1080.mp4", bytes = 320_000)),
                ),
                video(
                    id = 12,
                    episode = "1",
                    player = "Kodik",
                    localFiles = listOf(offlineFile("file:///episode-1-kodik-720.mp4", bytes = 310_000)),
                ),
                video(
                    id = 21,
                    episode = "2",
                    player = "CVH",
                    localFiles = listOf(offlineFile("file:///episode-2-cvh-partial.mp4", bytes = 0)),
                ),
            ),
        )

        assertEquals(2, entry.downloadedVariants.size)
        assertEquals(1, entry.downloadedVideos.size)
        assertEquals(630_000, entry.totalBytes)
    }

    private fun offlineEntry(videos: List<VideoVariant>): OfflineAnimeEntry {
        return OfflineAnimeEntry(
            anime = animeSummary(),
            details = animeDetails(),
            videos = videos,
            updatedAtMs = 0L,
        )
    }

    private fun animeSummary(): Anime {
        return Anime(
            id = 1,
            title = "Test",
            description = "",
            posterUrl = "",
            animeUrl = "",
            year = null,
            rating = null,
            views = 0,
            status = "",
            type = "",
            genres = emptyList(),
            blockedIn = emptyList(),
        )
    }

    private fun animeDetails(): AnimeDetails {
        return AnimeDetails(
            id = 1,
            title = "Test",
            otherTitles = emptyList(),
            description = "",
            posterUrl = "",
            backdropUrl = null,
            year = null,
            rating = null,
            views = 0,
            status = "",
            type = "",
            minAge = "",
            genreTags = emptyList(),
            genres = emptyList(),
            episodeSummary = "",
            episodeAired = 0,
            episodeCount = 0,
            nextEpisodeText = "",
            durationSeconds = 0,
            ratingDetails = RatingDetails(),
            studios = emptyList(),
            creators = emptyList(),
            original = "",
            commentsCount = 0,
            listsCount = 0,
            translations = emptyList(),
            relatedAnime = emptyList(),
            screenshots = emptyList(),
            blockedIn = emptyList(),
        )
    }

    private fun video(
        id: Long,
        episode: String,
        player: String,
        localFiles: List<OfflineVideoFile>,
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 1,
            player = player,
            dubbing = "AniLibria",
            episode = episode,
            url = "https://example.test/$id",
            index = episode.toIntOrNull() ?: id.toInt(),
            durationSeconds = null,
            views = 0,
            localFiles = localFiles,
        )
    }

    private fun offlineFile(url: String, bytes: Long): OfflineVideoFile {
        return OfflineVideoFile(
            playbackUrl = url,
            mimeType = "video/mp4",
            bytes = bytes,
            qualityTitle = "1080p",
            voiceTitle = "AniLibria",
            player = "CVH",
        )
    }
}
