package me.yummydroid.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.BitmapFactory
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms
import android.net.Uri
import android.provider.BaseColumns
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "television")
class TvChannelLocalTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val gateway by lazy { AndroidTvChannelGateway(app) }
    private val provider by lazy {
        Robolectric.buildContentProvider(LocalTvProvider::class.java).create(TvContract.AUTHORITY).get()
    }

    @Test fun failedReadIsDistinctFromNoOwnedChannels() {
        provider.readable = false
        assertNull(gateway.channels())
        provider.readable = true
        provider.channels += channel(1L, "other.app", TV_CHANNEL_ID)
        provider.channels += channel(2L, app.packageName, "other.channel")
        assertEquals(emptyList(), gateway.channels())
        provider.channels += channel(3L, app.packageName, TV_CHANNEL_ID)

        val owned = TvChannelRow(3L, app.packageName, TV_CHANNEL_ID, Channels.TYPE_PREVIEW, true, "Continue")
        assertEquals(listOf(owned), gateway.channels())
    }

    @Test fun previewReadsUseTheChannelUriAndDistinguishMissingVisibilityFromDismissal() {
        provider.programs += preview(11L, null)
        provider.programs += preview(12L, 0)
        val rows = requireNotNull(gateway.programs(7L))
        assertEquals(TvContract.buildPreviewProgramsUriForChannel(7L), provider.lastQuery)
        assertEquals(listOf(true, false), rows.map { it.visible })
        assertEquals(listOf("11/1", "12/1"), rows.map { it.contentId })
        assertTrue(rows.all { it.channelId == 7L && it.packageName == app.packageName })
    }

    @Test fun editsAndRemovalTargetOnlyTheCreatedChannelAndProgram() {
        val database = provider
        val channel = channel(7L, app.packageName, TV_CHANNEL_ID)
        val id = requireNotNull(gateway.createChannel(channel))
        val renamed = ContentValues().apply { put(Channels.COLUMN_DISPLAY_NAME, "New title") }
        gateway.updateChannel(id, renamed)
        assertEquals(renamed, database.writes[TvContract.buildChannelUri(id)])

        val program = preview(11L, 1)
        assertTrue(gateway.putProgram(null, program))
        val updated = ContentValues().apply { put(PreviewPrograms.COLUMN_TITLE, "Episode two") }
        assertTrue(gateway.putProgram(11L, updated))
        assertEquals(updated, database.writes[TvContract.buildPreviewProgramUri(11L)])
        assertFalse(gateway.deleteProgram(12L))
        assertTrue(gateway.deleteProgram(11L))
        assertTrue(gateway.deleteChannel(id))
        assertTrue(database.writes.isEmpty())
    }

    @Test fun channelLogoIsWrittenAsASquarePngToItsOwnUri() {
        val output = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(TvContract.buildChannelLogoUri(7L), output)
        assertTrue(gateway.writeLogo(7L))
        val bytes = output.toByteArray()
        val logo = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(128, logo.width)
            assertEquals(128, logo.height)
            assertEquals("PNG", bytes.copyOfRange(1, 4).decodeToString())
        } finally {
            logo.recycle()
        }
    }

    @Test fun missingHomeAppUsesTheBundledBannerWithoutCreatingACacheFile() {
        val entry = watchHistoryProgress(10, 5, updatedAtMs = 10).copy(posterUrl = "https://private.invalid/poster")

        val poster = gateway.poster(entry, ContentLanguage.English)

        assertEquals("android.resource://${app.packageName}/drawable/app_banner_full", poster)
        assertTrue(File(app.cacheDir, "tv_channel").listFiles().orEmpty().isEmpty())
    }

    @Test
    @Config(shadows = [CacheFileProviderShadow::class])
    fun localPostersAreReusedUntilTheEpisodeChangesAndOnlyPublishedArtSurvives() {
        app.installTvLauncher()
        val entry = watchHistoryProgress(10, 5, "1", updatedAtMs = 10)
        val first = gateway.poster(entry, ContentLanguage.English)
        val advanced = gateway.poster(entry.copy(positionMs = 1_500), ContentLanguage.English)
        val next = gateway.poster(entry.copy(episode = "2"), ContentLanguage.English)
        val directory = File(app.cacheDir, "tv_channel")
        assertEquals("content", Uri.parse(first).scheme)
        assertEquals("${app.packageName}.fileprovider", Uri.parse(first).authority)
        assertEquals("tv_channel", Uri.parse(first).pathSegments.first())
        assertEquals(first, advanced)
        assertNotEquals(first, next)
        assertEquals(2, directory.listFiles().orEmpty().size)
        gateway.retainPosters(setOf(next))
        val retained = directory.listFiles().orEmpty().single()
        assertEquals(Uri.parse(next).lastPathSegment, retained.name)
        assertTrue(retained.length() > 0L)
        gateway.retainPosters(emptySet())
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    private fun channel(id: Long, owner: String, providerId: String) = ContentValues().apply {
        put(BaseColumns._ID, id)
        put(TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, owner)
        put(Channels.COLUMN_INTERNAL_PROVIDER_ID, providerId)
        put(Channels.COLUMN_TYPE, Channels.TYPE_PREVIEW)
        put(Channels.COLUMN_BROWSABLE, 1)
        put(Channels.COLUMN_DISPLAY_NAME, "Continue")
    }

    private fun preview(id: Long, visible: Int?) = ContentValues().apply {
        put(BaseColumns._ID, id)
        put(PreviewPrograms.COLUMN_CHANNEL_ID, 7L)
        put(TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, app.packageName)
        put(PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, "$TV_CHANNEL_ID/$id")
        put(PreviewPrograms.COLUMN_CONTENT_ID, "$id/1")
        put(PreviewPrograms.COLUMN_BROWSABLE, visible)
    }

    class LocalTvProvider : ContentProvider() {
        val channels = mutableListOf<ContentValues>()
        val programs = mutableListOf<ContentValues>()
        val writes = mutableMapOf<Uri, ContentValues>()
        var readable = true
        var lastQuery: Uri? = null

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor? {
            lastQuery = uri
            if (!readable) return null
            val rows = if (uri == Channels.CONTENT_URI) channels else programs
            val columns = requireNotNull(projection)
            return MatrixCursor(columns).apply {
                rows.forEach { row -> addRow(columns.map { row[it] }) }
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val row = requireNotNull(values)
            val target = ContentUris.withAppendedId(uri, row.getAsLong(BaseColumns._ID))
            writes[target] = row
            return target
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            if (uri !in writes) return 0
            writes[uri] = requireNotNull(values)
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) =
            if (writes.remove(uri) == null) 0 else 1
    }
}

internal fun Context.installTvLauncher() {
    val packages = shadowOf(packageManager)
    val launcher = ComponentName("fixture.home", "fixture.home.Home")
    packages.addActivityIfNotPresent(launcher)
    packages.addIntentFilterForActivity(launcher, IntentFilter(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        addCategory(Intent.CATEGORY_DEFAULT)
    })
}
