package me.yummydroid.app

import android.app.Application
import android.app.KeyguardManager
import android.app.appfunctions.AppFunctionException
import android.app.appfunctions.ExecuteAppFunctionRequest
import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.content.ComponentName
import android.content.Context
import android.content.pm.SigningInfo
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.ScheduleAnime
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AppFunctionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun params() = GenericDocument.Builder<GenericDocument.Builder<*>>("", "", "")
    private fun router(
        search: suspend (String, Int) -> List<Anime> = { _, _ -> error("Unexpected search") },
        details: suspend (Long) -> Anime = { error("Unexpected details") },
        schedule: suspend () -> List<ScheduleAnime> = { error("Unexpected schedule") },
        viewer: () -> Long? = { error("Unexpected profile lookup") },
        latest: (Long) -> PlaybackProgress? = { error("Unexpected history lookup") },
    ) = AppFunctionRouter(search, details, schedule, viewer, latest) { 100L }

    private fun ExecuteAppFunctionResponse.cards() =
        assertNotNull(resultDocument.getPropertyDocumentArray(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE))

    @Test
    fun searchAndCardReturnOnlyCatalogFieldsAndSafeLinks() = runBlocking {
        fun anime(id: Long) = watchHistoryAnime(id).copy(
            description = "Public synopsis", userRating = 9, posterUrl = "file:///private", animeUrl = "intent://private",
        )
        val functions = router(
            search = { query, limit ->
                assertEquals("Space", query)
                assertEquals(8, limit)
                listOf(anime(0), anime(1).copy(title = ""), anime(2)) + (2L..15L).map(::anime)
            },
            details = ::anime,
        )
        val results = functions.execute(APP_FUNCTION_SEARCH, params().setPropertyString("query", "  Space  ").build()).cards()
        assertEquals((2L..9L).toList(), results.map { it.getPropertyLong("animeId") })
        results.forEach {
            assertEquals(setOf("title", "animeId", "meta", "url"), it.propertyNames)
            val link = assertNotNull(it.getPropertyString("url"))
            assertEquals(AnimeOpenTarget(it.getPropertyLong("animeId")), link.yummyAnimeOpenTarget())
        }
        val card = functions.execute(APP_FUNCTION_DETAILS, params().setPropertyLong("animeId", 42).build()).cards().single()
        assertEquals("Public synopsis", card.getPropertyString("description"))
        assertEquals("Anime 42", card.getPropertyString("title"))
        assertEquals(setOf("title", "animeId", "meta", "url", "description"), card.propertyNames)
    }

    @Test
    fun detailsBoundReturnedTextAndRejectADifferentCatalogEntry() = runBlocking {
        val request = params().setPropertyLong("animeId", 42).build()
        val anime = watchHistoryAnime(42).copy(title = "  " + "A".repeat(300), description = "D".repeat(1501))
        val functions = router(details = { anime })
        val card = functions.execute(APP_FUNCTION_DETAILS, request).cards().single()
        assertEquals("A".repeat(256), card.getPropertyString("title"))
        assertEquals("D".repeat(1500), card.getPropertyString("description"))
        val mismatch = router(details = { anime.copy(id = it + 1) })
        assertFailsWith<IllegalStateException> { mismatch.execute(APP_FUNCTION_DETAILS, request) }
        val blank = router(details = { anime.copy(description = "  ") })
        assertFalse("description" in blank.execute(APP_FUNCTION_DETAILS, request).cards().single().propertyNames)
    }

    @Test
    fun serviceErrorsHideProviderDetailsAndDistinguishTimeoutFromCancellation() = runBlocking {
        val provider = IllegalStateException("private response body").asAppFunctionError()
        assertEquals(AppFunctionException.ERROR_APP_UNKNOWN_ERROR, provider.errorCode)
        assertEquals("Unavailable", provider.message)
        val timeout = assertFailsWith<TimeoutCancellationException> { withTimeout(0L) { Unit } }
        assertEquals("Timed out", timeout.asAppFunctionError().message)
        assertEquals(AppFunctionException.ERROR_CANCELLED, CancellationException().asAppFunctionError().errorCode)
    }

    @Test
    fun scheduleSkipsPastReleasesAndKeepsTheEarliestPerTitle() = runBlocking {
        fun item(id: Long, time: Long) = ScheduleAnime(watchHistoryAnime(id), 1, 3, 0, time)
        val functions = router(schedule = { listOf(item(6, 90), item(7, 150), item(8, 120), item(7, 101)) })
        val cards = functions.execute(APP_FUNCTION_SCHEDULE, params().build()).cards()
        assertEquals(listOf(7L, 8L), cards.map { it.getPropertyLong("animeId") })
        assertEquals(listOf(101L, 120L), cards.map { it.getPropertyLong("nextEpisodeAtSeconds") })
    }

    @Test
    fun rejectsMalformedArgumentsAndForeignProfileSelectorsBeforeReadingAnything() = runBlocking {
        val functions = router()
        val invalid = listOf(
            APP_FUNCTION_SEARCH to params().setPropertyString("query", "a").build(),
            APP_FUNCTION_SEARCH to params().setPropertyString("query", "a\nb").build(),
            APP_FUNCTION_SEARCH to params().setPropertyString("query", "A".repeat(129)).build(),
            APP_FUNCTION_SEARCH to params().setPropertyString("query", "one", "two").build(),
            APP_FUNCTION_DETAILS to params().setPropertyLong("animeId", -1).build(),
            APP_FUNCTION_DETAILS to params().setPropertyString("animeId", "42").build(),
            APP_FUNCTION_CONTINUE to params().setPropertyLong("profileId", 7).build(),
            APP_FUNCTION_SCHEDULE to params().setPropertyString("url", "file:///private").build(),
        )
        for ((id, args) in invalid) {
            val error = assertFailsWith<AppFunctionException> { functions.execute(id, args) }
            assertEquals(AppFunctionException.ERROR_INVALID_ARGUMENT, error.errorCode)
        }
        val error = assertFailsWith<AppFunctionException> { functions.execute("play", params().build()) }
        assertEquals(AppFunctionException.ERROR_FUNCTION_NOT_FOUND, error.errorCode)
    }

    @Test
    fun continueChecksPermissionBeforeAndAfterReadingAndNeverReturnsPlaybackData() = runBlocking {
        var owner: Long? = null
        var switch = false
        val functions = router(
            viewer = { owner },
            latest = {
                assertEquals(7L, it)
                if (switch) owner = 8
                watchHistoryProgress(9, 1, "4", updatedAtMs = 5).copy(posterUrl = "file:///private")
            },
        )
        suspend fun read() = functions.execute(APP_FUNCTION_CONTINUE, params().build()).cards()
        assertEquals(AppFunctionException.ERROR_DISABLED, assertFailsWith<AppFunctionException> { read() }.errorCode)
        owner = 7
        val card = read().single()
        assertEquals(setOf("title", "animeId", "episode", "url"), card.propertyNames)
        assertEquals("4", card.getPropertyString("episode"))
        switch = true
        assertEquals(AppFunctionException.ERROR_DISABLED, assertFailsWith<AppFunctionException> { read() }.errorCode)
        val empty = router(viewer = { 7L }, latest = { null })
        assertTrue(empty.execute(APP_FUNCTION_CONTINUE, params().build()).cards().isEmpty())
    }

    @Test
    fun localConsentDoesNotFollowProfilesAndLockedOrHiddenHistoryStaysPrivate() {
        val history = AppFunctionHistory(app)
        val keyguard = shadowOf(assertNotNull(app.getSystemService(KeyguardManager::class.java)))
        keyguard.setIsDeviceLocked(false)
        keyguard.setKeyguardLocked(false)
        assertNull(history.allowedViewer())
        assertTrue(history.setEnabled(0L, true))
        assertEquals(0L, history.allowedViewer())
        keyguard.setIsDeviceLocked(true)
        assertNull(history.allowedViewer())
        keyguard.setIsDeviceLocked(false)
        keyguard.setKeyguardLocked(true)
        assertNull(history.allowedViewer())
        keyguard.setKeyguardLocked(false)
        val storage = PlaybackProgressStorage(app)
        storage.save(watchHistoryProgress(1, 1, updatedAtMs = 20))
        app.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE).edit()
            .putLong("profile_id", 9L).putString("profile_nickname", "Nine").apply()
        assertNull(history.allowedViewer())
        assertFalse(history.setEnabled(0L, true))
        assertTrue(history.setEnabled(9L, true))
        assertEquals(9L, history.allowedViewer())
        assertNull(history.latest(9L))
        storage.switchProfile(9L)
        val episode = watchHistoryProgress(7, 2, updatedAtMs = 15)
        storage.save(episode)
        assertEquals(7L, history.latest(9L)?.animeId)
        HomeContinueStorage(app).hide(9L, episode)
        assertNull(history.latest(9L))
        assertTrue(history.setEnabled(9L, false))
        assertNull(history.allowedViewer())
    }

    @Test
    fun serviceReturnsTheConsentingGuestsUnfinishedEpisode() {
        val keyguard = shadowOf(assertNotNull(app.getSystemService(KeyguardManager::class.java)))
        keyguard.setIsDeviceLocked(false)
        keyguard.setKeyguardLocked(false)
        assertTrue(AppFunctionHistory(app).setEnabled(0L, true))
        val progress = watchHistoryProgress(7, 2, "3", updatedAtMs = 20).copy(animeTitle = "")
        val storage = PlaybackProgressStorage(app)
        storage.save(progress)
        HistoryAnimeCacheStorage(app).save(hostAnime(7).copy(title = "Cached title"))
        val request = ExecuteAppFunctionRequest.Builder(app.packageName, APP_FUNCTION_CONTINUE).build()
        val response = CompletableFuture<ExecuteAppFunctionResponse>()
        val controller = Robolectric.buildService(AppFunctionService::class.java).create()
        try {
            controller.get().onExecuteFunction(
                request, "", SigningInfo(), CancellationSignal(),
                object : OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException> {
                    override fun onResult(result: ExecuteAppFunctionResponse) {
                        response.complete(result)
                    }

                    override fun onError(error: AppFunctionException) {
                        response.completeExceptionally(error)
                    }
                },
            )
            val card = response.get(5, TimeUnit.SECONDS).cards().single()
            assertEquals(7L, card.getPropertyLong("animeId"))
            assertEquals("Cached title", card.getPropertyString("title"))
            assertEquals(progress, storage.read(7))
            assertEquals("3", card.getPropertyString("episode"))
            assertEquals(setOf("title", "animeId", "episode", "url"), card.propertyNames)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun serviceHonorsCancellationAndDeniesPersonalRequestsBeforeConsent() {
        val controller = Robolectric.buildService(AppFunctionService::class.java).create()
        try {
            fun execute(signal: CancellationSignal, function: String = APP_FUNCTION_CONTINUE): Int {
                val request = ExecuteAppFunctionRequest.Builder(app.packageName, function).build()
                val code = CompletableFuture<Int>()
                controller.get().onExecuteFunction(
                    request, "", SigningInfo(), signal,
                    object : OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException> {
                        override fun onResult(result: ExecuteAppFunctionResponse) {
                            code.completeExceptionally(AssertionError("Unexpected history response"))
                        }

                        override fun onError(error: AppFunctionException) {
                            code.complete(error.errorCode)
                        }
                    },
                )
                return code.get(5, TimeUnit.SECONDS)
            }
            assertEquals(AppFunctionException.ERROR_CANCELLED, execute(CancellationSignal().apply { cancel() }))
            assertEquals(AppFunctionException.ERROR_DISABLED, execute(CancellationSignal()))
            assertEquals(AppFunctionException.ERROR_INVALID_ARGUMENT, execute(CancellationSignal(), APP_FUNCTION_DETAILS))
            assertEquals(AppFunctionException.ERROR_FUNCTION_NOT_FOUND, execute(CancellationSignal(), "unknown"))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun serviceRequiresTheSystemBinderAndBothIndexesDisableHistoryByDefault() {
        val info = app.packageManager.getServiceInfo(ComponentName(app, AppFunctionService::class.java), 0)
        assertTrue(info.enabled)
        assertTrue(info.exported)
        assertEquals("android.permission.BIND_APP_FUNCTION_SERVICE", info.permission)
        for (file in listOf("app_functions.xml", "app_functions_v2.xml")) {
            val functions = app.assets.open(file).use {
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).getElementsByTagName("appfunction")
            }
            val definitions = (0 until functions.length).associate { index ->
                val element = functions.item(index) as Element
                fun tag(name: String) = element.getElementsByTagName(name).item(0)?.textContent
                val id = assertNotNull(tag("id"))
                if (id == APP_FUNCTION_CONTINUE) assertEquals("system", tag("accessLevel"))
                if (file == "app_functions.xml") {
                    assertEquals(id, tag("function_id"))
                    assertEquals(tag("enabledByDefault"), tag("enabled_by_default"))
                }
                id to tag("enabledByDefault")
            }
            assertEquals(
                mapOf(
                    APP_FUNCTION_SEARCH to "true", APP_FUNCTION_DETAILS to "true",
                    APP_FUNCTION_SCHEDULE to "true", APP_FUNCTION_CONTINUE to "false",
                ),
                definitions,
            )
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppFunctionLegacyTest {
    @Test
    fun olderDevicesKeepThePlatformServiceDisabled() {
        assertFalse(RuntimeEnvironment.getApplication().resources.getBoolean(R.bool.app_functions_enabled))
    }
}
