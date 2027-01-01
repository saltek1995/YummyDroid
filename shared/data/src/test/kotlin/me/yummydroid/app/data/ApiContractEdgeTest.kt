package me.yummydroid.app.data

import java.io.IOException
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ApiContractEdgeTest {
    private inline fun <reified T> AnimeApiStub.replyWith(payload: T): YummyAnimeApi =
        api { YUMMY_ANIME_API_JSON.encodeToString(payload) }

    @Test
    fun guestSearchPreservesLiteralQueryAndDoesNotContaminateTheFeaturedPage() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.replyWith(listOf(AnimeDto(animeId = 24, title = "A + B")))
        val query = "A + B & С"
        val results = api.search(query, limit = 36, offset = 36, filters = BrowseFilters(fromYear = 2020))
        assertEquals(24L, results.single().id)
        api.featuredAnime(limit = 36, offset = 0, filters = BrowseFilters())

        val (search, featured) = stub.requests
        assertEquals(query, search.url.queryParameter("q"))
        assertEquals("36", search.url.queryParameter("offset"))
        assertEquals("2020", search.url.queryParameter("from_year"))
        assertNull(featured.url.queryParameter("q"))
        assertNull(featured.url.queryParameter("from_year"))
        assertEquals("0", featured.url.queryParameter("offset"))
        assertTrue(stub.requests.all { it.header("Authorization") == null && it.url.queryParameter("ids") == null })
    }

    @Test
    fun numericAndAliasLinksResolveTheSameGuestTitleWithoutSubscriptionLookups() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.replyWith(
            AnimeDto(
                animeId = 24,
                title = "North",
                user = AnimeUserDto(list = AnimeUserListWrapperDto(isSubscribed = true)),
                videos = listOf(
                    VideoDto(
                        videoId = 49, number = "3",
                        skips = VideoSkipsDto(
                            opening = JsonPrimitive("not available"),
                            ending = YUMMY_ANIME_API_JSON.parseToJsonElement("[1200,1280]"),
                        ),
                    ),
                ),
            ),
        )
        val byId = api.getAnimeWithVideos(24L)
        val byAlias = api.getAnimeWithVideos("north")
        assertEquals(byId, byAlias)
        val video = byAlias.second.single()
        assertEquals(24L, video.animeId)
        assertFalse(video.subscribed)
        assertEquals(listOf(VideoSkipSegment(VideoSkipKind.Ending, 1_200_000, 1_280_000)), video.skipSegments)
        assertEquals(listOf("/anime/24", "/anime/north"), stub.requests.map { it.url.encodedPath })
        assertTrue(stub.requests.all { it.url.queryParameter("need_videos") == "true" && it.header("Authorization") == null })
    }

    @Test
    fun titleRatingsParseNumericStringsAndDiscardOnlyUnusableScores() = runBlocking {
        val api = AnimeApiStub().api {
            """
            {"anime_id":24,"rating":{"average":"8.45","counters":"3456789012","kp_rating":7.8,
              "shikimori_rating":0,"myanimelist_rating":"bad","worldart_rating":-1,"anidub_rating":"7.25"},
              "user":{"rating":8.5}}
            """
        }
        val details = api.getAnime(24)
        assertEquals(8.45, details.rating)
        assertNull(details.userRating)
        assertEquals(
            RatingDetails(average = 8.45, counters = 3_456_789_012L, kinopoisk = 7.8, aniDub = 7.25),
            details.ratingDetails,
        )
        val partial = AnimeApiStub().api {
            """{"rating":{"average":null,"counters":-2,"shikimori_rating":8,"myanimelist_rating":7,"worldart_rating":9}}"""
        }.getAnime(24)
        assertNull(partial.rating)
        assertEquals(RatingDetails(shikimori = 8.0, myAnimeList = 7.0, worldArt = 9.0), partial.ratingDetails)
    }

    @Test
    fun incompleteFilterLinksDoNotDiscardTheRestOfTheTitleMetadata() {
        val details = AnimeDto(
            animeId = 24,
            genres = listOf(GenreDto("Unlinked"), GenreDto("Drama", id = 4)),
            creators = listOf(CatalogLinkDto("Anonymous", url = "/creators/"), CatalogLinkDto("Author", id = 9)),
            viewingOrder = listOf(
                ViewingOrderDto(
                    animeId = 26, title = "After", type = NamedDto(shortname = "OVA"),
                    data = ViewingOrderDataDto(index = 2, text = "Sequel"),
                ),
            ),
            minAge = AgeDto("16+", "Ages 16 and up"),
            translates = listOf(TranslateDto("Original")),
        ).toDetails(Locale.ROOT)
        assertEquals(listOf(FilterOption("Drama", "4")), details.genreTags)
        assertEquals(listOf(FilterOption("Author", "9")), details.creators)
        assertEquals("16+", details.minAge)
        assertEquals(listOf("Original"), details.translations)
        assertEquals("OVA", details.relatedAnime.single().type)
        assertEquals("Sequel", details.relatedAnime.single().relation)
    }

    @Test
    fun repeatedScreenshotsKeepTheirFirstFallbackAndDiscardUnsafeOriginals() {
        val details = AnimeDto(
            randomScreenshots = listOf(
                ScreenshotDto(ScreenshotSizesDto("//cdn.test/a.jpg", "//cdn.test/a-small.jpg")),
                ScreenshotDto(ScreenshotSizesDto("//cdn.test/a.jpg", "//cdn.test/other.jpg")),
                ScreenshotDto(ScreenshotSizesDto("file:///private/b.jpg", "//cdn.test/b-small.jpg")),
            ),
        ).toDetails(Locale.ROOT)
        assertEquals(listOf("https://cdn.test/a.jpg", "https://cdn.test/b-small.jpg"), details.screenshots)
        assertEquals(mapOf("https://cdn.test/a.jpg" to "https://cdn.test/a-small.jpg"), details.screenshotFallbacks)
    }

    @Test
    fun releaseCountdownOmitsEmptyUnitsAndExpiredDates() {
        val now = System.currentTimeMillis() / 1000L
        fun countdown(minutes: Long) =
            AnimeDto(episodes = EpisodesDto(nextDate = now + minutes * 60)).toDetails(Locale.ROOT).nextEpisodeText

        assertEquals("", countdown(-30))
        assertEquals("less than 1h", countdown(30))
        assertEquals("3h", countdown(210))
        assertEquals("2d", countdown(2 * 1_440L + 30))
        assertEquals("2d 3h", countdown(2 * 1_440L + 210))
    }

    @Test
    fun scheduleDistinguishesUnreportedProgressFromAnUnairedPremiere() = runBlocking {
        val api = AnimeApiStub().replyWith(
            listOf(
                ScheduleAnimeDto(animeId = 11, title = "Unknown", episodes = EpisodesDto(nextDate = 1_900_000_000)),
                ScheduleAnimeDto(animeId = 12, title = "Premiere", episodes = EpisodesDto(count = 12, aired = 0)),
                ScheduleAnimeDto(animeId = 13, title = " "),
            ),
        )
        val schedule = api.getSchedule()
        assertEquals(listOf(11L, 12L), schedule.map { it.anime.id })
        assertNull(schedule.first().airedEpisodes)
        assertEquals(1_900_000_000L, schedule.first().nextEpisodeAtSeconds)
        assertEquals(0, schedule.last().airedEpisodes)
        assertEquals(12, schedule.last().totalEpisodes)
    }

    @Test
    fun catalogUsesGenreLinksAndTypeAliasesEvenWhenLabelsMatch() {
        val filters = CatalogDto(
            genres = CatalogGenresDto(listOf(CatalogGenreDto("Drama", href = "drama", value = 27))),
            types = listOf("tv", "film").map { CatalogTypeEntryDto(CatalogTypeDto(name = "Feature", alias = it)) },
        ).toFilterCatalog(Locale.ROOT)
        assertEquals(listOf(FilterOption("Drama", "drama")), filters.genres)
        assertEquals(listOf(FilterOption("Feature", "film"), FilterOption("Feature", "tv")), filters.types)
    }

    @Test
    fun loginOmitsAbsentCaptchaAndRequiresATokenEvenAfterReportedSuccess() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.replyWith(LoginResponseDto(success = true, token = " "))
        val error = assertFailsWith<IOException> { api.login("reader", "local-fixture") }
        assertEquals("Could not sign in", error.message)
        val login = stub.requests.single()
        assertNull(login.header("Authorization"))
        assertEquals(
            YUMMY_ANIME_API_JSON.parseToJsonElement("""{"login":"reader","password":"local-fixture","need_json":true}"""),
            YUMMY_ANIME_API_JSON.parseToJsonElement(login.bodyText()),
        )
    }

    @Test
    fun tokenRenewalAuthenticatesWithTheExistingSession() = runBlocking {
        val stub = AnimeApiStub()
        val refresh = stub.replyWith(TokenResponseDto("renewed"))
        assertEquals("renewed", refresh.refreshToken("previous"))
        assertEquals("Bearer previous", stub.requests.single().header("Authorization"))
        assertEquals("/profile/token", stub.requests.single().url.encodedPath)
    }

    @Test
    fun profileAndAlertsKeepDifferentUnreadCountsAndOriginalNotificationTargets() = runBlocking {
        val stub = AnimeApiStub()
        val profile = stub.replyWith(
            ProfileDto(
                id = 45, nickname = "Pat", avatars = AvatarDto(big = "//cdn.test/pat.png"),
                notifications = ProfileNotificationsDto(6), messages = ProfileMessagesDto(2),
            ),
        ).getProfile("session")
        assertEquals(UserProfile(45, "Pat", "https://cdn.test/pat.png", unreadNotifications = 6, unreadMessages = 2), profile)
        val notification = stub.replyWith(
            listOf(NotificationDto(id = 3, titleHtml = "<br>", clickUri = "//example.test/anime/north", viewed = true)),
        ).getProfileNotifications("session", types = listOf("anime", "video")).single()
        assertEquals("New episode", notification.title)
        assertEquals("https://example.test/anime/north", notification.clickUrl)
        assertTrue(notification.viewed)
        assertEquals(listOf("anime", "video"), stub.requests.last().url.queryParameterValues("type"))
    }

    @Test
    fun unknownListStatusDoesNotEraseAFavoriteInLibraryOrTitle() = runBlocking {
        val stub = AnimeApiStub()
        val user = AnimeUserDto(list = AnimeUserListWrapperDto(isFavorite = true, list = AnimeUserListDto(999)))
        val marks = stub.replyWith(listOf(UserListAnimeDto(24, user))).getUserAnimeMarks(45, "session")
        val title = stub.replyWith(UserAnimeMarkDto(list = 999, isFavorite = true)).getAnimeMark(24, "session")
        assertEquals(UserAnimeMark(list = null, isFavorite = true), title)
        assertEquals(mapOf(24L to title), marks)
    }

    @Test
    fun defaultHistoryWindowRejectsPartialSnapshotsAndConvertsValidRowsToMilliseconds() = runBlocking {
        val stub = AnimeApiStub()
        val row = WatchHistoryDto(animeId = 24, videoId = 49, episodeTitle = " 3 ", endTime = 87, duration = 1400, date = 1234)
        val progress = stub.replyWith(listOf(row)).getWatchHistory("session").single()
        assertEquals("100", stub.requests.single().url.queryParameter("limit"))
        assertEquals("0", stub.requests.single().url.queryParameter("offset"))
        assertEquals("3", progress.episode)
        assertEquals(87_000L, progress.positionMs)
        assertEquals(1_400_000L, progress.durationMs)
        assertEquals(1_234_000L, progress.updatedAtMs)

        val partial = stub.replyWith(listOf(row, row.copy(date = 0)))
        val error = assertFailsWith<IOException> { partial.getWatchHistory("session") }
        assertEquals("Invalid watch history page", error.message)
    }

    @Test
    fun titleCollectionsShowReportedSizeAndPreviewEvenWithOnlyOneEmbeddedEntry() = runBlocking {
        val stub = AnimeApiStub()
        val collection = CollectionDto(
            id = 55, title = "Favorites", count = 8, owner = CollectionOwnerDto(7, nickname = "Ren"),
            likes = CollectionLikesDto(likes = 10, dislikes = -1),
            posterPreviews = listOf(PosterDto(big = "//cdn.test/preview.jpg")),
            animes = listOf(AnimeDto(animeId = 24, poster = PosterDto(big = "//cdn.test/title.jpg"))),
        )
        val summary = stub.replyWith(listOf(collection)).getAnimeCollections(24).single()
        assertEquals("/anime/24/collections", stub.requests.single().url.encodedPath)
        assertEquals("12", stub.requests.single().url.queryParameter("limit"))
        assertEquals("0", stub.requests.single().url.queryParameter("offset"))
        assertEquals(8, summary.animeCount)
        assertEquals("Ren", summary.ownerName)
        assertEquals("https://cdn.test/preview.jpg", summary.posterUrl)
        assertEquals(10L, summary.likes)
        assertNull(summary.dislikes)
    }

    @Test
    fun discussionUsesTheNestedAuthorAndClampsUnexpectedViewerVotes() = runBlocking {
        val comment = CommentDto(
            id = 35, user = CommentUserDto(id = 7, nickname = "<b>Ren</b>", avatars = AvatarDto(big = "//cdn.test/a.jpg")),
            name = "Legacy", text = "One<br>Two", vote = -7,
        )
        val result = AnimeApiStub().replyWith(CommentsResponseDto(listOf(comment))).getAnimeComments(24).single()
        assertEquals(7L, result.userId)
        assertEquals("Ren", result.userName)
        assertEquals("https://cdn.test/a.jpg", result.avatarUrl)
        assertEquals("One\nTwo", result.text)
        assertEquals("One<br>Two", result.rawText)
        assertEquals(-1, result.vote)
    }

    @Test
    fun invalidRatingBucketsCannotInflateVoteCountOrWeightedAverage() = runBlocking {
        val api = AnimeApiStub().replyWith(
            listOf(RatingBucketDto(8, 3), RatingBucketDto(10, 1), RatingBucketDto(11, 50), RatingBucketDto(1, -3)),
        )
        val summary = api.getAnimeRatingSummary(24)
        assertEquals(listOf(8, 10, 1), summary.buckets.map { it.rating })
        assertEquals(4L, summary.votes)
        assertEquals(8.5, summary.average)
    }

    @Test
    fun statusOnlyWritesAcceptEmptyResponsesButRejectHttpFailures() = runBlocking {
        val transport = YummyAnimeApiTransport(client { request ->
            when (request.method) {
                "PUT" -> {
                    assertEquals("Bearer session", request.header("Authorization"))
                    assertEquals("", request.bodyText())
                    code(204)
                }
                "DELETE" -> {
                    assertEquals("/video/49/subscribe", request.url.encodedPath)
                    code(403)
                    body("""{"error_title":"Access denied"}""".toResponseBody())
                }
                else -> error("Unexpected request")
            }
        }, ContentLanguage.Russian)
        assertTrue(transport.putEmptySuccess("/video/49/subscribe", "session"))
        val failure = assertFailsWith<ApiHttpException> {
            transport.deleteSuccess("/video/49/subscribe", authToken = "session")
        }
        assertEquals(403, failure.statusCode)
        assertEquals("Access denied", failure.message)
    }

    @Test
    fun malformedSuccessfulEnvelopeIsDifferentFromAnEmptyCatalogPage() = runBlocking {
        val http = client { request ->
            val payload = if (request.url.queryParameter("offset") == "0") {
                YUMMY_ANIME_API_JSON.encodeToString(ApiEnvelope(emptyList<AnimeDto>()))
            } else {
                """{"items":[]}"""
            }
            body(payload.toResponseBody())
        }
        val api = YummyAnimeApi(http)
        assertFailsWith<SerializationException> { api.featuredAnime(36, 36, BrowseFilters()) }
        assertTrue(api.featuredAnime(36, 0, BrowseFilters()).isEmpty())
    }

    @Test
    fun snapshotKeepsRepeatedHeadersAndDecodesTheDeclaredCharacterSet() = runBlocking {
        val http = client {
            addHeader("Vary", "Accept")
            addHeader("Vary", "Origin")
            body("café".toByteArray(Charsets.ISO_8859_1).toResponseBody("text/plain; charset=ISO-8859-1".toMediaType()))
        }
        val snapshot = http.readResponseSnapshot("https://example.test/subtitles", emptyMap())
        assertEquals("Accept, Origin", snapshot.headers["Vary"])
        assertEquals("text/plain", snapshot.mimeType)
        assertEquals("café", snapshot.bodyString())
    }

    @Test
    fun requiredBodyReportsTheStatusForBothBlankSuccessAndNonemptyErrors() = runBlocking {
        for ((status, content) in listOf(200 to " \n ", 503 to "Service unavailable")) {
            val http = client { code(status).body(content.toResponseBody()) }
            val failure = assertFailsWith<IOException> {
                http.awaitRequiredResponseBody("https://example.test/video", emptyMap()) { "Unavailable ($it)" }
            }
            assertEquals("Unavailable ($status)", failure.message)
        }
    }

    private fun client(reply: Response.Builder.(Request) -> Unit): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody())
                .apply { reply(request) }
                .build()
        }.build()
}
