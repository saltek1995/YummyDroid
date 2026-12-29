package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ClientSessionValidationTest {
    private val complete = """{"response":{"id":7,"nickname":"Fixture viewer"}}"""

    @Test
    fun aFailedSwitchCannotUseTheCachedViewerOrRevokeTheActiveLogin() = runBlocking {
        suspend fun finish(result: ClientSessionResolution?): String? = checkNotNull(result).finish(
            reject = { _, _ -> "rejected" },
            unavailable = { "retry" },
        ) { _, verified -> if (verified) "verified" else null }
        val server = api { 503 to "{}" }
        val active = UserProfile(7L, "Viewer", "")
        assertNull(finish(server.resolveClientSession("fixture", 7L, active)))
        assertEquals("retry", finish(server.resolveClientSession("fixture", 8L, active)))
        assertEquals("retry", finish(server.resolveClientSession("fixture", 8L)))
        assertEquals("rejected", finish(api { 401 to "{}" }.resolveClientSession("fixture", 7L, active)))
        assertEquals("verified", finish(api { 200 to complete }.resolveClientSession("fixture", 7L)))
    }

    @Test
    fun activeRecheckOnlyRevokesTheExactLoginOnConfirmedFailure() = runBlocking {
        var calls = 0
        for (code in listOf(200, 403, 503, 401)) {
            api { code to complete }.recheckClientSession("fixture", 7) { rejected, reason ->
                calls++
                assertEquals(401, code)
                assertIs<SessionValidation.Rejected>(reason)
                assertTrue(rejected.matches(7, "fixture"))
                assertFalse(rejected.matches(8, "fixture"))
                assertFalse(rejected.matches(7, "new"))
                assertFalse(rejected.matches(7, null))
                assertFalse(rejected.toString().contains("fixture"))
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun profileMustBeCompleteAndMatchTheKnownOwner() = runBlocking {
        val api = api { 200 to complete }
        val result = assertIs<SessionValidation.Valid>(api.validateSession("fixture", 7))
        assertEquals(7L, result.profile.id)
        assertFalse(result.toString().contains(result.profile.nickname))
        assertEquals(result.profile, api.accountProfile("fixture"))
        val mismatch = assertIs<SessionValidation.IdentityMismatch>(api.validateSession("fixture", 8))
        assertTrue(mismatch.failure.isSessionRejected())
    }

    @Test
    fun forbiddenAndServerFailuresDoNotInvalidateACredential() = runBlocking {
        val rejected = api { 401 to "{}" }.validateSession("fixture", 7)
        assertTrue(assertIs<SessionValidation.Rejected>(rejected).failure.isSessionRejected())
        for (code in listOf(403, 420, 429, 503)) {
            val result = api { code to "{}" }.validateSession("fixture", 7)
            assertFalse(assertIs<SessionValidation.Uncertain>(result).failure.isSessionRejected())
        }
    }

    @Test
    fun malformedOrPartialRepliesAndOfflineErrorsAreInconclusive() = runBlocking {
        for (body in listOf(
            "malformed",
            """{"response":{}}""",
            """{"response":{"id":0,"nickname":"Fixture viewer"}}""",
            """{"response":{"id":8,"nickname":"  "}}""",
        )) {
            assertIs<SessionValidation.Uncertain>(api { 200 to body }.validateSession("fixture", 7))
        }
        val offline = api { throw IOException("offline") }.validateSession("fixture", 7)
        assertFalse(assertIs<SessionValidation.Uncertain>(offline).failure.isSessionRejected())
        val missing = api { error("Blank credentials must not be sent") }.validateSession(" ", 7)
        assertTrue(missing is SessionValidation.Uncertain)
    }

    @Test
    fun onlyThePreviouslyActiveIdentitySurvivesAnUncertainCheck() = runBlocking {
        val viewer = UserProfile(7, "Cached", "")
        val unavailable = api { 503 to "{}" }
        assertEquals(viewer, unavailable.resolveClientSession("fixture", 7, viewer)?.viewer)
        assertNull(unavailable.resolveClientSession("fixture", 8, viewer)?.viewer)
        assertNull(unavailable.resolveClientSession("fixture", 7)?.viewer)
        assertNull(unavailable.resolveClientSession("fixture", null, viewer)?.viewer)
        assertNull(api { 401 to "{}" }.resolveClientSession("fixture", 7, viewer)?.viewer)
        assertNull(api { 200 to complete }.resolveClientSession("fixture", 8, viewer.copy(id = 8))?.viewer)
    }

    @Test
    fun offlineStartupUsesOnlyTheActiveLoginAndSkipsRotationAndProfileRequests() = runBlocking {
        val viewer = UserProfile(7, "Cached", "")
        val offline = api { throw AssertionError("Unexpected network request") }
        offline.recheckClientSession("fixture", 7, connected = { false }) { _, _ ->
            error("Offline recheck rejected the active viewer")
        }
        suspend fun restore(owner: Long?, cached: UserProfile?, token: String = "fixture") =
            checkNotNull(offline.resolveClientSession(token, owner, cached, connected = { false }) { _, _ ->
                throw AssertionError("Unexpected credential update")
            })
        val session = restore(7, viewer)
        assertEquals("fixture", session.token)
        assertEquals(viewer, session.finish(
            reject = { _, _ -> error("Offline is not a rejection") },
            unavailable = { throw it },
        ) { profile, verified ->
            assertFalse(verified)
            profile
        })
        assertNull(restore(8, viewer).viewer)
        assertNull(restore(7, null).viewer)
        assertNull(restore(null, viewer).viewer)
        assertNull(restore(7, viewer, " ").viewer)
        assertNull(restore(7, viewer.copy(nickname = " ")).viewer)
        assertNull(restore(0, viewer.copy(id = 0)).viewer)
    }

    @Test
    fun losingTheNetworkAfterRotationRetainsTheNewTokenWithoutAnotherRequest() = runBlocking {
        var connected = true
        val viewer = UserProfile(7, "Cached", "")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/profile/token", request.url.encodedPath)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body("""{"response":{"token":"new"}}""".toResponseBody()).build()
        }.build()
        val restored = checkNotNull(YummyAnimeApi(client).resolveClientSession(
            "fixture", 7, viewer, connected = { connected },
        ) { old, new ->
            assertEquals("fixture", old)
            assertEquals("new", new)
            connected = false
            true
        })
        assertIs<SessionValidation.Uncertain>(restored.validation)
        assertEquals(viewer, restored.viewer)
        assertEquals("new", restored.token)
    }

    @Test
    fun rotatingASupersededSessionNeverRequestsTheProfile() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/profile/token", request.url.encodedPath)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body("""{"response":{"token":"new"}}""".toResponseBody()).build()
        }.build()
        val restored = YummyAnimeApi(client).resolveClientSession("fixture", 7, UserProfile(7, "Cached", "")) { old, new ->
            assertEquals("fixture", old)
            assertEquals("new", new)
            false
        }
        assertNull(restored)
    }

    @Test
    fun cancelledValidationNeverPublishesARejection() = runBlocking {
        var delivered = false
        val validation = launch {
            val operation = this
            api {
                operation.cancel()
                401 to "{}"
            }.validateSession("fixture", 7)
            delivered = true
        }
        validation.join()
        assertTrue(validation.isCancelled)
        assertFalse(delivered)
    }

    private fun api(reply: () -> Pair<Int, String>): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/profile", request.url.encodedPath)
            assertEquals("Bearer fixture", request.header("Authorization"))
            val (code, body) = reply()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }
}
