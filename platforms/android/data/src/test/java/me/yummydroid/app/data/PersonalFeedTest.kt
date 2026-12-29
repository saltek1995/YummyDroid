package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class PersonalFeedTest {
    @Test
    fun oneRequestPerViewerKeepsTheTwoListsSeparateAndRejectsMismatchedAccounts() = runBlocking {
        val tokens = mutableListOf<String?>()
        val account = AuthStorage(InMemoryPlaybackPreferences()).apply {
            saveSession("fixture", UserProfile(13, "Reader", ""))
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            tokens.add(request.header("Authorization"))
            val fixture = """{"response":{
                "recommends":[{"anime_id":4,"title":"Pick"},{"anime_id":4,"title":"Duplicate"},{"title":"No id"}],
                "announcements":[{"anime_id":7,"title":"Later"},{"anime_id":8,"title":" "}]
            }}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(fixture.toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = account)
        assertFailsWith<IllegalStateException> { repository.getPersonalFeedPicks(14) }
        val picks = repository.getPersonalFeedPicks(13)
        assertEquals(listOf("Pick"), picks.recommendations.map { it.title })
        assertEquals(listOf("Later"), picks.upcoming.map { it.title })
        repository.getPersonalFeedPicks(null)
        assertEquals(listOf("Bearer fixture", null), tokens)
    }
}
