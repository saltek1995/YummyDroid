package me.yummydroid.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.tv.TvContract
import android.media.tv.TvContract.WatchNextPrograms as Programs
import android.net.Uri
import android.provider.BaseColumns
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "television")
class TvArtworkRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val language = ContentLanguage.English
    private val episode = watchHistoryProgress(10, 5, "2", updatedAtMs = 100)

    @Test
    fun replacingAnEpisodeWithAMovieClearsStaleFieldsInTheSameWatchNextRow() {
        val provider = Robolectric.buildContentProvider(WatchNextProvider::class.java).create(TvContract.AUTHORITY).get()
        publishWatchNext(app, episode, language)
        val initial = assertNotNull(provider.row)
        assertEquals("2", initial.getAsString(Programs.COLUMN_EPISODE_DISPLAY_NUMBER))
        assertNotNull(initial.getAsString(Programs.COLUMN_EPISODE_TITLE))
        assertEquals(2_000, initial.getAsInteger(Programs.COLUMN_DURATION_MILLIS))

        val movie = episode.copy(animeId = 32, videoId = 73, episode = "", durationMs = 0, updatedAtMs = 200)
        publishWatchNext(app, movie, language)
        val updated = assertNotNull(provider.row)
        assertSame(initial, updated)
        assertEquals(Programs.TYPE_MOVIE, updated.getAsInteger(Programs.COLUMN_TYPE))
        assertEquals("32/73", updated.getAsString(Programs.COLUMN_CONTENT_ID))
        assertNull(updated[Programs.COLUMN_EPISODE_DISPLAY_NUMBER])
        assertNull(updated[Programs.COLUMN_EPISODE_TITLE])
        assertNull(updated[Programs.COLUMN_DURATION_MILLIS])
        val intent = Intent.parseUri(updated.getAsString(Programs.COLUMN_INTENT_URI), Intent.URI_INTENT_SCHEME)
        assertEquals(AnimeOpenTarget(32L), intent.toMainActivityRequest().animeTarget)

        publishWatchNext(app, null, language)
        assertNull(provider.row)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun offlineCardCropsTheCachedPosterAndReleasesItsSnapshot() {
        val entry = episode.copy(posterUrl = "https://private.invalid/poster")
        val loader = ImageLoader.Builder(app)
            .diskCache { DiskCache.Builder().directory(app.cacheDir.resolve("offline-posters")).build() }
            .okHttpClient { error("Offline artwork must not request an HTTP client") }
            .build()
        Coil.setImageLoader(loader)
        try {
            val cache = assertNotNull(loader.diskCache)
            val editor = assertNotNull(cache.openEditor(entry.posterUrl))
            val poster = Bitmap.createBitmap(1_600, 800, Bitmap.Config.ARGB_8888)
            try {
                poster.eraseColor(Color.BLUE)
                Canvas(poster).drawRect(400f, 0f, 1_200f, 800f, Paint().apply { color = Color.MAGENTA })
                editor.data.toFile().outputStream().use {
                    assertTrue(poster.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                editor.commit()
            } finally {
                poster.recycle()
            }

            val card = TvChannelArtwork(app).render(entry, language)
            try {
                assertEquals(Color.MAGENTA, card.getPixel(5, 5))
                assertEquals(Color.MAGENTA, card.getPixel(175, 265))
            } finally {
                card.recycle()
            }
            assertTrue(cache.remove(entry.posterUrl))
            assertNull(cache.openSnapshot(entry.posterUrl))
        } finally {
            Coil.reset()
            loader.shutdown()
        }
    }

    @Test
    @Config(shadows = [CacheFileProviderShadow::class])
    fun failedPosterWriteAndRenameUseTheBannerUntilTheCacheIsWritableAgain() {
        app.installTvLauncher()
        val art = TvChannelArtwork(app)
        val directory = app.cacheDir.resolve("tv_channel")
        val banner = "android.resource://${app.packageName}/drawable/app_banner_full"
        directory.writeText("cache path occupied")
        assertEquals(banner, art.poster(episode, language))
        assertTrue(directory.delete())

        val published = art.poster(episode, language)
        assertEquals("content", Uri.parse(published).scheme)
        val target = directory.listFiles().orEmpty().single()
        assertTrue(target.delete())
        assertTrue(target.mkdir())
        assertEquals(banner, art.poster(episode, language))
        assertFalse(directory.listFiles().orEmpty().any { it.extension == "tmp" })
        assertTrue(target.delete())
        assertEquals(published, art.poster(episode, language))
        assertTrue(target.isFile && target.length() > 0L)
    }

    class WatchNextProvider : ContentProvider() {
        private val rowUri = TvContract.buildWatchNextProgramUri(17L)
        var row: ContentValues? = null
            private set

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor {
            assertEquals(Programs.CONTENT_URI, uri)
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply {
                row?.let { values -> addRow(columns.map { values[it] }) }
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            assertEquals(Programs.CONTENT_URI, uri)
            assertNull(row)
            row = ContentValues(requireNotNull(values)).apply {
                put(BaseColumns._ID, 17L)
                put(TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, requireNotNull(context).packageName)
                putNull(Programs.COLUMN_BROWSABLE)
            }
            return rowUri
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            assertEquals(rowUri, uri)
            assertNotNull(row).putAll(requireNotNull(values))
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            assertEquals(rowUri, uri)
            assertNotNull(row)
            row = null
            return 1
        }
    }
}
