package me.yummydroid.app

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import java.io.IOException
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress

// A null cursor means the provider could not be read. An empty list means no rows matched.
internal inline fun <T : Any> ContentResolver.queryTvRows(
    uri: Uri,
    columns: Array<String>,
    read: (Cursor) -> T?,
): List<T>? = query(uri, columns, null, null, null)?.use { cursor ->
    buildList {
        while (cursor.moveToNext()) read(cursor)?.let { add(it) }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal class AndroidTvChannelGateway(context: Context) : TvChannelGateway {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val artwork = TvChannelArtwork(app)

    override fun channels(): List<TvChannelRow>? {
        val projection = arrayOf(
            BaseColumns._ID, TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, Channels.COLUMN_INTERNAL_PROVIDER_ID,
            Channels.COLUMN_TYPE, Channels.COLUMN_BROWSABLE, Channels.COLUMN_DISPLAY_NAME,
        )
        return resolver.queryTvRows(Channels.CONTENT_URI, projection) { cursor ->
            val owner = cursor.getString(1)
            if (owner != app.packageName) return@queryTvRows null
            val provider = cursor.getString(2)
            if (provider != TV_CHANNEL_ID) return@queryTvRows null
            TvChannelRow(
                cursor.getLong(0), owner, provider, cursor.getString(3), cursor.getInt(4) == 1, cursor.getString(5),
            )
        }
    }

    override fun createChannel(values: ContentValues): Long? =
        resolver.insert(Channels.CONTENT_URI, values)?.let(ContentUris::parseId)?.takeIf { it > 0L }

    override fun updateChannel(id: Long, values: ContentValues) {
        resolver.update(TvContract.buildChannelUri(id), values, null, null)
    }

    override fun writeLogo(id: Long): Boolean {
        val logo = BitmapFactory.decodeResource(app.resources, R.drawable.app_logo_foreground) ?: return false
        val scaled = logo.scale(128, 128, filter = true)
        return try {
            resolver.openOutputStream(TvContract.buildChannelLogoUri(id))?.use {
                scaled.compress(Bitmap.CompressFormat.PNG, 100, it)
            } == true
        } catch (_: IOException) {
            false
        } finally {
            if (scaled !== logo) scaled.recycle()
            logo.recycle()
        }
    }

    override fun deleteChannel(id: Long) = resolver.delete(TvContract.buildChannelUri(id), null, null) > 0

    override fun programs(channelId: Long): List<TvPreviewRow>? {
        val projection = arrayOf(
            BaseColumns._ID, PreviewPrograms.COLUMN_CHANNEL_ID, TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME,
            PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, PreviewPrograms.COLUMN_CONTENT_ID, PreviewPrograms.COLUMN_BROWSABLE,
        )
        val uri = TvContract.buildPreviewProgramsUriForChannel(channelId)
        return resolver.queryTvRows(uri, projection) { cursor ->
            TvPreviewRow(
                cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getString(3),
                cursor.getString(4), cursor.isNull(5) || cursor.getInt(5) != 0,
            )
        }
    }

    override fun putProgram(id: Long?, values: ContentValues): Boolean =
        if (id == null) resolver.insert(PreviewPrograms.CONTENT_URI, values) != null
        else resolver.update(TvContract.buildPreviewProgramUri(id), values, null, null) > 0

    override fun deleteProgram(id: Long) = resolver.delete(TvContract.buildPreviewProgramUri(id), null, null) > 0
    override fun poster(entry: PlaybackProgress, language: ContentLanguage) = artwork.poster(entry, language)
    override fun retainPosters(uris: Set<String>) = artwork.retain(uris)
}
