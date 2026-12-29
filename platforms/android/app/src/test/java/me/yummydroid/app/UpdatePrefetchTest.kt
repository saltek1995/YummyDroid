package me.yummydroid.app

import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class UpdatePrefetchTest {
    private val request = UpdateApk(
        "https://example.test/update",
        "v2.0",
        prerelease = false,
        size = 3,
        sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
    )

    @Test
    fun optInSurvivesReopeningAndDisablingCancelsTheScheduledWork() {
        val storage = InMemorySharedPreferences()
        val scheduling = mutableListOf<Boolean>()
        fun open(preview: Boolean = false) = UpdatePrefetchPreference(storage, preview) { scheduling += it }

        assertFalse(open().enabled)
        assertTrue(scheduling.isEmpty())
        val worker = open()
        open().enabled = true
        assertTrue(worker.enabled)
        assertFalse(open(preview = true).enabled)
        assertEquals(listOf(true), scheduling)
        open().enabled = false
        assertFalse(worker.enabled)
        assertEquals(listOf(true, false), scheduling)
    }

    @Test
    fun requiresAnUnmeteredNonCellularTransport() {
        assertTrue(allowsPrefetchTransport(wifi = true, ethernet = false, cellular = false, unmetered = true))
        assertTrue(allowsPrefetchTransport(wifi = false, ethernet = true, cellular = false, unmetered = true))
        assertFalse(allowsPrefetchTransport(wifi = false, ethernet = false, cellular = true, unmetered = true))
        assertFalse(allowsPrefetchTransport(wifi = true, ethernet = false, cellular = true, unmetered = true))
        assertFalse(allowsPrefetchTransport(wifi = true, ethernet = false, cellular = false, unmetered = false))
        assertFalse(allowsPrefetchTransport(wifi = false, ethernet = false, cellular = false, unmetered = true))
    }

    @Test
    fun requiresTheExactNonEmptySetOfInstalledSigners() {
        assertTrue(matchingUpdateSigners(setOf("a", "b"), setOf("b", "a")))
        assertFalse(matchingUpdateSigners(emptySet(), emptySet()))
        assertFalse(matchingUpdateSigners(setOf("a"), setOf("b")))
        assertFalse(matchingUpdateSigners(setOf("a"), setOf("a", "b")))
        assertFalse(matchingUpdateSigners(setOf("a", "b"), setOf("a")))
    }

    @Test
    fun downloadAndManualReuseBothValidateTheSamePayload() = runBlocking {
        val directory = Files.createTempDirectory("update-prefetch").toFile()
        val target = directory.resolve("payload")
        var calls = 0
        var validations = 0
        val client = mockClient { calls++; "abc" }
        try {
            suspend fun load() = cachedOrDownloadUpdate(client, request, target, validate = { file ->
                assertEquals("abc", file.readText())
                validations++
                42L
            }) { _, _ -> }
            assertEquals(42L, load())
            assertEquals(42L, load())
            assertEquals(1, calls)
            assertEquals(2, validations)
            target.writeText("bad")
            assertEquals(42L, load())
            assertEquals(2, calls)
            assertEquals(3, validations)
            assertEquals("abc", target.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun checksumLengthOrPolicyFailurePreservesTheExistingCacheEntry() = runBlocking {
        val directory = Files.createTempDirectory("update-prefetch-reject").toFile()
        val target = directory.resolve("payload").apply { writeText("previous") }
        try {
            for (bad in listOf("bad", "ab")) {
                assertFailsWith<IOException> {
                    cachedOrDownloadUpdate(mockClient { bad }, request, target, validate = { error("Invalid payload") }) { _, _ -> }
                }
            }
            var allowed = true
            assertFailsWith<IOException> {
                cachedOrDownloadUpdate(
                    mockClient { "abc" },
                    request,
                    target,
                    validate = { allowed = false; 42L },
                    checkAllowed = { if (!allowed) throw IOException("Disabled") },
                ) { _, _ -> }
            }
            assertEquals("previous", target.readText())
            assertEquals(listOf(target), directory.listFiles().orEmpty().toList())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun deferredInstallKeepsTheExpectedDigestAcrossThePermissionPrompt() {
        val settings = InMemorySharedPreferences()
        PendingUpdateInstallStore.save(settings, "update", request.version, false, 42L, request.sha256)
        assertEquals(request.sha256, PendingUpdateInstallStore.read(settings)?.sha256)
        PendingUpdateInstallStore.clear(settings)
        assertEquals(null, PendingUpdateInstallStore.read(settings))
    }

    private fun mockClient(payload: () -> String): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(payload().toResponseBody()).build()
        }.build()
}
