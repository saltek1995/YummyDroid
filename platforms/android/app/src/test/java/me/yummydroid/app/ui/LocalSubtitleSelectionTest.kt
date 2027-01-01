package me.yummydroid.app.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.Subtitle
import androidx.media3.ui.SubtitleView
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.R
import me.yummydroid.app.data.SubtitleAppearance
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@androidx.annotation.OptIn(UnstableApi::class)
class LocalSubtitleSelectionTest : RobolectricComposeFixture() {
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver
    private val document = Uri.parse("content://subtitles.test/document/42")
    private val captions = "WEBVTT\n\n00:00:34.000 --> 00:00:36.000\nHello\n\n".encodeToByteArray()

    @Test
    fun importTrimsAndBoundsTheDisplayLabelAndClosesBothProviderResources() = runBlocking {
        val label = "title".repeat(34) + ".vtt"
        val provider = documentProvider("  $label  ")
        val input = DocumentStream(captions)
        shadowOf(resolver).registerInputStreamSupplier(document) { input }

        val file = resolver.readSubtitleDocument(document)

        assertEquals(label.take(160), file.label)
        assertEquals("Hello", file.subtitle.getCues(35_000_000L).single().text.toString())
        assertTrue(provider.cursor.isClosed)
        assertTrue(input.closed)
    }

    @Test
    fun absentMetadataStillAllowsRecognizableCaptionsWithoutUsingTheUriAsALabel() = runBlocking {
        documentProvider(null)
        shadowOf(resolver).registerInputStreamSupplier(document) { captions.inputStream() }

        val file = resolver.readSubtitleDocument(document)

        assertEquals("", file.label)
        assertTrue(file.subtitle.getCues(33_000_000L).isEmpty())
        assertEquals("Hello", file.subtitle.getCues(34_000_000L).single().text.toString())
        assertTrue(file.subtitle.getCues(36_000_000L).isEmpty())
    }

    @Test
    fun onlyContentSelectionsCanOpenAStreamAndExpiredAccessIsReported() = runBlocking {
        for (scheme in listOf("file", "https")) {
            val uri = document.buildUpon().scheme(scheme).build()
            shadowOf(resolver).registerInputStreamSupplier(uri) { error("Opened a non-content URI") }
            assertFailsWith<IllegalArgumentException> { resolver.readSubtitleDocument(uri) }
        }
        val provider = documentProvider("episode.vtt")
        shadowOf(resolver).registerInputStreamSupplier(document) { throw FileNotFoundException("Expired selection") }
        assertFailsWith<FileNotFoundException> { resolver.readSubtitleDocument(document) }
        assertTrue(provider.cursor.isClosed)
    }

    @Test
    fun invalidAndOversizedSelectionsReleaseTheStreamBeforeRetry() = runBlocking {
        val provider = documentProvider("episode.vtt")
        val shadow = shadowOf(resolver)
        for (bytes in listOf(byteArrayOf(), "WEBVTT\n\n".encodeToByteArray(), ByteArray(MAX_LOCAL_SUBTITLE_BYTES + 1))) {
            val input = DocumentStream(bytes)
            shadow.registerInputStreamSupplier(document) { input }
            assertFailsWith<IllegalArgumentException> { resolver.readSubtitleDocument(document) }
            assertTrue(provider.cursor.isClosed)
            assertTrue(input.closed)
        }
        shadow.registerInputStreamSupplier(document) { captions.inputStream() }
        assertEquals("episode.vtt", resolver.readSubtitleDocument(document).label)
    }

    @Test
    fun delayWhilePausedUpdatesTheSameLayerAndDeselectingRemovesOnlyThatLayer() {
        val player = TestTransportPlayer()
        val subtitle = CueProbe(parseLocalSubtitle(captions, "episode.vtt"))
        val file = LocalSubtitleFile("episode.vtt", subtitle)
        val visible = mutableStateOf(true)
        val delay = mutableStateOf(0)
        val appearance = SubtitleAppearance(sizePercent = 140)
        lateinit var host: SubtitleView
        var initialChildren = 0

        compose.setContent {
            val context = LocalContext.current
            val view = remember(context) {
                inflateYummyPlayerView(context).also {
                    host = requireNotNull(it.subtitleView)
                    initialChildren = host.childCount
                }
            }
            AndroidView(factory = { view })
            if (visible.value) LocalSubtitleOverlay(player, view, file, appearance, delay.value)
        }
        val layer = compose.runOnIdle {
            assertEquals(initialChildren + 1, host.childCount)
            val added = host.getChildAt(initialChildren) as SubtitleView
            assertEquals(appearance, added.getTag(R.id.yummy_subtitle_appearance))
            assertEquals("Hello", subtitle.text)
            player.pause()
            delay.value = 2_000
            added
        }
        compose.runOnIdle {
            assertSame(layer, host.getChildAt(initialChildren))
            assertEquals(33_000_000L, subtitle.positionUs)
            assertNull(subtitle.text)
            visible.value = false
        }
        compose.runOnIdle {
            assertEquals(initialChildren, host.childCount)
            assertNull(layer.parent)
            player.release()
        }
    }

    private fun documentProvider(name: String?) = Robolectric.buildContentProvider(SubtitleDocuments::class.java)
        .create(requireNotNull(document.authority)).get().apply { displayName = name }

    class SubtitleDocuments : ContentProvider() {
        var displayName: String? = null
        lateinit var cursor: MatrixCursor
            private set

        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/vtt"

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor {
            val columns = requireNotNull(projection)
            assertEquals(listOf(OpenableColumns.DISPLAY_NAME), columns.toList())
            cursor = MatrixCursor(columns).apply {
                displayName?.let { addRow(listOf(it)) }
            }
            return cursor
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri = error("Read-only document")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Read-only document")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Read-only document")
    }

    private class DocumentStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class CueProbe(private val source: Subtitle) : Subtitle by source {
        var positionUs = -1L
        var text: String? = null
        override fun getCues(timeUs: Long): List<Cue> = source.getCues(timeUs).also { cues ->
            positionUs = timeUs
            text = cues.singleOrNull()?.text?.toString()
        }
    }
}
