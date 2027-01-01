package me.yummydroid.app.data

import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertNull
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class SubtitleTrackMaterializerValidationTest {
    @Test
    fun consecutiveTracksShareOneSweepAndManualClearInvalidatesPendingWrites() {
        val directory = Files.createTempDirectory("subtitle-sweep").toFile()
        val cache = directory.resolve("subtitle_streams").apply { mkdirs() }
        var now = System.currentTimeMillis()
        val materializer = SubtitleTrackMaterializer(
            context = null, client = OkHttpClient(), cacheDir = directory, currentTimeMs = { now },
            cacheFileUri = { it.toURI().toString() },
        )
        fun save(name: String, generation: Long = materializer.generation) = materializer.materializeCapturedBody(
            "https://example.test/$name.vtt", "text/vtt", "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nCaption.\n", generation,
        )
        try {
            val old = cache.resolve("subtitle_old.vtt")
            fun expire() {
                old.writeText("obsolete")
                assertTrue(old.setLastModified(now - 7 * 60 * 60 * 1000L))
            }
            expire()
            checkNotNull(save("first"))
            assertTrue(!old.exists())
            expire()
            checkNotNull(save("second"))
            assertTrue(old.exists())
            now += 10 * 60 * 1000L
            checkNotNull(save("third"))
            assertTrue(!old.exists())

            val generation = materializer.generation
            clearSubtitleCache(directory)
            assertNull(save("late", generation))
            assertTrue(cache.listFiles()!!.isEmpty())
            checkNotNull(save("fresh"))
            assertEquals(1, cache.listFiles()!!.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun freshCapturedSubtitlesReplaceCachedTextAtTheSameUrl() {
        val directory = Files.createTempDirectory("subtitle-refresh").toFile()
        val materializer = SubtitleTrackMaterializer(
            context = null, client = OkHttpClient(), cacheDir = directory,
            cacheFileUri = { it.toURI().toString() },
        )
        val url = "https://example.test/subtitle.vtt"
        val original = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nOriginal.\n"
        val corrected = original.replace("Original.", "Corrected.")
        try {
            materializer.materializeCapturedBody(url, "text/vtt", original)
            val updated = materializer.materializeCapturedBody(url, "text/vtt", corrected)!!
            assertEquals(corrected.trim(), java.io.File(java.net.URI(updated.uri)).readText().trim())
        } finally {
            clearSubtitleCache(directory)
            directory.deleteRecursively()
        }
    }

    @Test
    fun freshDownloadedSubtitlesReplaceCachedTextAtTheSameUrl() = runBlocking {
        val directory = Files.createTempDirectory("subtitle-download-refresh").toFile()
        var body = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nOriginal.\n"
        val materializer = SubtitleTrackMaterializer(
            context = null,
            client = OkHttpClient.Builder().addInterceptor { response(it.request(), body) }.build(),
            cacheDir = directory,
            cacheFileUri = { it.toURI().toString() },
        )
        val tracks = listOf(ResolvedSubtitleTrack("https://example.test/subtitle.vtt"))
        try {
            materializer.validateTracks(tracks, emptyMap())
            body = body.replace("Original.", "Corrected.")
            val updated = materializer.validateTracks(tracks, emptyMap()).single()
            assertEquals(body.trim(), java.io.File(java.net.URI(updated.uri)).readText().trim())
        } finally {
            clearSubtitleCache(directory)
            directory.deleteRecursively()
        }
    }

    @Test
    fun subtitleResponseStartedBeforeCleanupCannotRecreateTheCache() = runBlocking {
        val directory = Files.createTempDirectory("subtitle-publication").toFile()
        val body = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello.\n"
        val generation = SubtitleCacheAccess.generation()
        val materializer = SubtitleTrackMaterializer(
            context = null,
            cacheDir = directory,
            client = OkHttpClient.Builder().addInterceptor { chain ->
                clearSubtitleCache(directory)
                response(chain.request(), body)
            }.build(),
        )
        try {
            assertTrue(materializer.validateTracks(listOf(ResolvedSubtitleTrack("https://example.test/subtitle.vtt")), emptyMap()).isEmpty())
            assertNull(materializer.materializeCapturedBody("https://example.test/subtitle.vtt", "text/vtt", body, generation))
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            clearSubtitleCache(directory)
            directory.deleteRecursively()
        }
    }

    @Test
    fun cancelledSubtitleRequestPropagatesInsteadOfReportingMissingTracks() = runBlocking {
        val materializer = SubtitleTrackMaterializer(
            context = null,
            client = OkHttpClient.Builder().addInterceptor { throw CancellationException("cancelled") }.build(),
        )
        assertFailsWith<CancellationException> {
            materializer.validateTracks(
                listOf(ResolvedSubtitleTrack(uri = "https://cdn.example.test/subtitles.vtt")),
                emptyMap(),
            )
        }
        Unit
    }

    @Test
    fun unnamedTrackWithCueTextIsKept() = runBlocking {
        val trackUrl = "https://cdn.example.test/track?id=ru"
        val materializer = materializer(
            responseBody = """
                WEBVTT

                00:00:01.000 --> 00:00:02.000
                Hello.
            """.trimIndent(),
        )

        val tracks = materializer.validateTracks(
            tracks = listOf(ResolvedSubtitleTrack(uri = trackUrl)),
            headers = emptyMap(),
        )

        assertEquals(1, tracks.size)
        assertEquals(trackUrl, tracks.single().uri)
        assertEquals("", tracks.single().label)
        assertEquals("text/vtt", tracks.single().mimeType)
    }

    @Test
    fun placeholderTrackWithoutCueTextIsRejected() = runBlocking {
        val materializer = materializer(
            responseBody = """
                WEBVTT

                NOTE subtitles are available
            """.trimIndent(),
        )

        val tracks = materializer.validateTracks(
            tracks = listOf(ResolvedSubtitleTrack(uri = "https://cdn.example.test/track?id=empty")),
            headers = emptyMap(),
        )

        assertTrue(tracks.isEmpty())
    }

    private fun materializer(responseBody: String): SubtitleTrackMaterializer {
        return SubtitleTrackMaterializer(
            context = null,
            client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    response(chain.request(), responseBody)
                })
                .build(),
        )
    }

    private fun response(request: Request, body: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("text/vtt".toMediaTypeOrNull()))
            .build()
    }
}
