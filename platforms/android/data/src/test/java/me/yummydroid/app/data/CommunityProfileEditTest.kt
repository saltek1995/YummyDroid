package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class CommunityProfileEditTest {
    private val current = UserProfile(42, "user", "", about = "old")
    private val storage = AuthStorage(InMemoryPlaybackPreferences()).apply { saveSession("token", current) }
    private val requests = mutableListOf<Request>()
    private val initial = EditableCommunityProfile(42, "old", ProfileListsVisibility.Everyone, emptyMap())

    @Test
    fun updatesOnlyChangedSettingsAndPublishesTheServerProfile() = runBlocking {
        val repository = repository {
            when (requests.size) {
                1 -> """{"id":42,"about":"  raw &amp; text  ","lists_privacy":"authed",
                    "privacy":{"tg_public":true,"vk_public":false,"discord_public":false,"shiki_public":true},
                    "notifications":{"vk":true},"sex":2}"""
                2 -> "true"
                else -> """{"id":42,"nickname":"user","about":"  raw &amp; text  ","notifications":{"count":5}}"""
            }
        }
        val original = repository.getEditableCommunityProfile(42)
        assertEquals("  raw &amp; text  ", original.about)
        assertEquals(ProfileListsVisibility.SignedIn, original.listsVisibility)
        assertEquals(4, original.publicLinks.size)
        val draft = original.copy(
            listsVisibility = ProfileListsVisibility.Friends,
            publicLinks = original.publicLinks + mapOf(ProfileLink.Telegram to false, ProfileLink.VK to true),
        )
        val updated = repository.saveCommunityProfile(original, draft)

        assertEquals(listOf("GET", "PATCH", "GET"), requests.map { it.method })
        assertTrue(requests.all { it.url.encodedPath == "/profile" && it.header("Authorization") == "Bearer token" })
        val buffer = Buffer()
        requests[1].body!!.writeTo(buffer)
        assertEquals(
            Json.parseToJsonElement("""{"lists_privacy":"friends","hide":{"tg":true,"vk":false}}"""),
            Json.parseToJsonElement(buffer.readUtf8()),
        )
        assertEquals(current.copy(about = original.about, unreadNotifications = 5), updated)
        assertEquals(updated, storage.readProfile())
    }

    @Test
    fun clearingAboutPreservesUnknownOrMissingPrivacySettings() = runBlocking {
        val repository = repository { request ->
            when (request.method) {
                "PATCH" -> "true"
                else -> """{"id":42,"nickname":"user","about":"remove","lists_privacy":"new_policy","privacy":{"tg_public":null,"other":true}}"""
            }
        }
        val original = repository.getEditableCommunityProfile(42)
        assertNull(original.listsVisibility)
        assertTrue(original.publicLinks.isEmpty())
        assertFailsWith<IllegalArgumentException> { repository.saveCommunityProfile(original, original) }
        assertEquals(1, requests.size)
        repository.saveCommunityProfile(original, original.copy(about = ""))
        val patch = requests.single { it.method == "PATCH" }
        val payload = Buffer().also { patch.body!!.writeTo(it) }.readUtf8()
        assertEquals(Json.parseToJsonElement("""{"about":""}"""), Json.parseToJsonElement(payload))
    }

    @Test
    fun falseResponseDoesNotRefreshOrPublish() = runBlocking {
        val repository = repository { "false" }
        assertFailsWith<IOException> { repository.saveCommunityProfile(initial, initial.copy(about = "new")) }
        assertEquals(listOf("PATCH"), requests.map { it.method })
        assertEquals(current, storage.readProfile())
    }

    @Test
    fun retryAfterCommittedPatchOnlyReadsTheProfile() = runBlocking {
        val repository = repository {
            when (requests.size) {
                1 -> "true"
                2 -> throw IOException("offline")
                else -> """{"id":42,"nickname":"user","about":"new"}"""
            }
        }
        assertFailsWith<CommittedMutationRefreshException> {
            repository.saveCommunityProfile(initial, initial.copy(about = "new"))
        }
        assertEquals(current, storage.readProfile())
        assertEquals(current.copy(about = "new"), repository.refreshEditedCommunityProfile(42))
        assertEquals(listOf("PATCH", "GET", "GET"), requests.map { it.method })
    }

    @Test
    fun replacementSessionRejectsStaleEditsAndLateRefresh() = runBlocking {
        val replacement = UserProfile(73, "other", "")
        val repository = repository {
            if (it.method == "PATCH") "true" else {
                storage.saveSession("replacement", replacement)
                """{"id":42,"nickname":"user","about":"new"}"""
            }
        }
        val draft = initial.copy(about = "new")
        assertFailsWith<CommittedMutationRefreshException> { repository.saveCommunityProfile(initial, draft) }
        assertFailsWith<IllegalStateException> { repository.getEditableCommunityProfile(42) }
        assertFailsWith<IllegalStateException> { repository.saveCommunityProfile(initial, draft) }
        assertEquals(listOf("PATCH", "GET"), requests.map { it.method })
        assertEquals(replacement, storage.readProfile())
    }

    private fun repository(respond: (Request) -> String): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"response":${respond(request)}}""".toResponseBody())
                .build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = storage)
    }
}
