package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ApiResponseCompatibilityTest {
    private fun response(json: String) = AnimeApiStub().api { json }

    @Test
    fun catalogUsesStableFilterValuesAndMergesCreditsFromOlderListings() = runBlocking {
        val api = response(
            """
            {
              "genres":{"genres":[{"title":"Drama","href":"drama","value":12},{"title":"No link"}]},
              "types":[{"type":{"shortname":"TV","alias":"series"}},{"type":{"alias":"film"}},{}],
              "studios":[{"id":7,"title":"Studio A"}],
              "creators":[{"id":8,"title":"Artist"}],
              "directors":[{"url":"/directors/9","title":"Director"}],
              "data":[{
                "studios":[{"id":7,"title":"Old studio name"},{"url":"/studios/11","title":"Studio B"}],
                "creators":[{"id":9,"title":"Duplicate"},{"id":10,"title":"Writer"}]
              }]
            }
            """,
        )
        val filters = api.getFilterCatalog()
        assertEquals(listOf(FilterOption("Drama", "drama")), filters.genres)
        assertEquals(listOf(FilterOption("film", "film"), FilterOption("TV", "series")), filters.types)
        assertEquals(listOf(FilterOption("Studio A", "7"), FilterOption("Studio B", "11")), filters.studios)
        assertEquals(
            listOf(FilterOption("Artist", "8"), FilterOption("Director", "9"), FilterOption("Writer", "10")),
            filters.creators,
        )
    }

    @Test
    fun titleKeepsActionableTagsAndUsesShortAgeAndTypeLabels() = runBlocking {
        val details = response(
            """
            {
              "anime_id":17,"title":"Series","min_age":{"title":"12+","title_long":"Ages 12 and up"},
              "type":{"name":null,"shortname":"TV"},"other_titles":["Alternate"],
              "translates":[{"title":"Dub"},{"title":" "},{},{"title":"Subtitles"}],
              "genres":[{"title":"Drama","alias":"drama","id":9},{"title":"Comedy","url":"/genre/comedy"},{}],
              "remote_ids":{"myanimelist_id":"420"},"unrecognized_field":true
            }
            """,
        ).getAnime(17)
        assertEquals("12+", details.minAge)
        assertEquals("TV", details.type)
        assertEquals(listOf("Dub", "Subtitles"), details.translations)
        assertEquals(listOf(FilterOption("Drama", "drama"), FilterOption("Comedy", "comedy")), details.genreTags)
        assertEquals(420L, details.myAnimeListId)
        assertEquals(listOf("Alternate"), details.otherTitles)
    }

    @Test
    fun explicitViewingOrderWinsOverYearAndDuplicateOrMissingRelations() = runBlocking {
        val items = response(
            """
            {
              "anime_id":32,"viewing_order":[
                {"anime_id":33,"title":"Special","year":2000},
                {"anime_id":32,"title":"Current","year":2010,"data":{"index":2}},
                {"anime_id":31,"title":"First","year":2020,"data":{"index":1,"text":"Prequel"}},
                {"anime_id":31,"title":"Duplicate","data":{"index":4}},
                {"title":"No target","data":{"index":0}}
              ]
            }
            """,
        ).getAnime(32).relatedAnime
        assertEquals(listOf(31L, 32L, 33L), items.map { it.id })
        assertEquals("Prequel", items.first().relation)
        assertEquals(32L, items.single { it.isCurrent }.id)
        assertEquals("", items.last().relation)
    }

    @Test
    fun skipDurationAndAbsoluteEndFormatsMapToTheSamePlaybackTimeline() = runBlocking {
        val videos = response(
            """
            {
              "anime_id":17,"videos":[
                {"video_id":1,"number":"1","skips":{"opening":{"time":"0","length":85},"ending":[1200,1260]}},
                {"video_id":2,"number":"2","skips":{"opening":[0,85],"ending":{"time":1200,"length":"60"}}},
                {"video_id":3,"number":"3","skips":{"opening":[10,5],"ending":{"time":40}}}
              ]
            }
            """,
        ).getVideos(17)
        val expected = listOf(
            VideoSkipSegment(VideoSkipKind.Opening, 0, 85_000),
            VideoSkipSegment(VideoSkipKind.Ending, 1_200_000, 1_260_000),
        )
        assertEquals(expected, videos.single { it.id == 1L }.skipSegments)
        assertEquals(expected, videos.single { it.id == 2L }.skipSegments)
        assertTrue(videos.single { it.id == 3L }.skipSegments.isEmpty())
    }

    @Test
    fun missingMessageCountersAreIndependentOfNotificationsAndAvatarFallbacks() = runBlocking {
        val full = response(
            """
            {"id":5,"nickname":"Reader","avatars":{"full":"","small":"//example.test/avatar.jpg"},
             "messages":{"unread_count":7},"notifications":{"count":3}}
            """,
        ).getProfile("fixture")
        val partial = response(
            """{"id":5,"nickname":"Reader","messages":null,"notifications":{"count":2}}""",
        ).getProfile("fixture")
        assertEquals(7, full.unreadMessages)
        assertEquals(3, full.unreadNotifications)
        assertEquals("https://example.test/avatar.jpg", full.avatarUrl)
        assertEquals(UserProfile(5, "Reader", "", unreadNotifications = 2), partial)
    }

    @Test
    fun separateFavoriteAndStatusRowsAgreeWithTheSingleTitleMark() = runBlocking {
        val library = response(
            """
            [
              {"anime_id":42,"user":{"list":{"list":{"id":0}}}},
              {"anime_id":42,"user":{"list":{"is_fav":true}}},
              {"anime_id":43,"user":{"list":{"is_sub":true}}},
              {"anime_id":44,"user":null}
            ]
            """,
        ).getUserAnimeMarks(5, "fixture")
        val title = response("""{"list":0,"is_favorite":true}""").getAnimeMark(42, "fixture")
        assertEquals(UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true), title)
        assertEquals(mapOf(42L to title), library)
    }

    @Test
    fun deletedLegacyCommentKeepsItsAuthorAndThreadWithoutExposingTheBody() = runBlocking {
        val comments = response(
            """
            {"comments":[
              {"id":3,"user":{"id":9,"user_name":"Reader"},"author":"Old","body":"[spoiler]Plot[/spoiler]","time":10},
              {"id":4,"user_id":8,"author_name":"Writer","comment":"Removed","deleted_at":30,"date":20,"children_count":2}
            ]}
            """,
        ).getAnimeComments(17)
        assertEquals("Reader", comments.first().userName)
        assertTrue(comments.first().spoiler)
        assertEquals("Plot", comments.first().text)
        val deleted = comments.last()
        assertEquals("Writer", deleted.userName)
        assertEquals(20L, deleted.createdAtSeconds)
        assertEquals(2, deleted.childrenCount)
        assertTrue(deleted.deleted)
        assertEquals("", deleted.rawText)
        assertEquals("", deleted.text)
    }

    @Test
    fun collectionDateAliasesAndUnknownCountsSurviveAnEmptyPreview() = runBlocking {
        val collections = response(
            """
            [
              {"id":1,"date_create":10,"owner":{"nickname":"","login":"Author"},"animes":[],"likes":{"likes":0}},
              {"id":2,"date_create":10,"created_at":20,"count":0,"likes":{"dislikes":-1}},
              {"id":3,"date_create":10,"created_at":20,"create_date":30,"count":5,"animes":[]}
            ]
            """,
        ).getCollections()
        assertEquals(listOf(10L, 20L, 30L), collections.map { it.createdAtSeconds })
        assertEquals(listOf(null, 0, 5), collections.map { it.animeCount })
        assertEquals("Author", collections.first().ownerName)
        assertEquals(0L, collections.first().likes)
        assertNull(collections[1].dislikes)
    }

    @Test
    fun malformedNotificationsStillCountTowardOffsetAndValidRowsKeepTheClickTarget() = runBlocking {
        val page = response(
            """
            [
              {"id":0,"title_html":"Invalid"},
              {"id":7,"title_html":"<b>Reply</b>","text_html":"A &amp; B","click_uri":"//example.test/post/2",
               "sub_type":"reply","object_id":2}
            ]
            """,
        ).getProfileNotificationPage("fixture", offset = 0, limit = 2)
        assertEquals(2, page.received)
        val notification = page.notifications.single()
        assertEquals("Reply", notification.title)
        assertEquals("A & B", notification.text)
        assertEquals("https://example.test/post/2", notification.clickUrl)
        assertEquals("reply", notification.subType)
        assertEquals(2L, notification.objectId)
        assertFalse(notification.viewed)
    }
}
