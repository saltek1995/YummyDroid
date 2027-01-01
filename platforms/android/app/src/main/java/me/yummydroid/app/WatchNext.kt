package me.yummydroid.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.tv.TvContract
import android.media.tv.TvContract.WatchNextPrograms as Programs
import android.os.Build
import android.provider.BaseColumns
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.commitChanges

internal const val WATCH_NEXT_PROVIDER_ID = "yummydroid.continue"

internal data class WatchNextRow(
    val id: Long,
    val packageName: String?,
    val providerId: String?,
    val contentId: String?,
    val browsable: Boolean,
)

internal interface WatchNextGateway {
    fun rows(): List<WatchNextRow>?
    fun insert(values: ContentValues): Boolean
    fun update(id: Long, values: ContentValues): Boolean
    fun delete(id: Long): Boolean
}

@RequiresApi(Build.VERSION_CODES.O)
private class TvWatchNextGateway(private val resolver: ContentResolver) : WatchNextGateway {
    override fun rows(): List<WatchNextRow>? {
        val columns = arrayOf(
            BaseColumns._ID, TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, Programs.COLUMN_INTERNAL_PROVIDER_ID,
            Programs.COLUMN_CONTENT_ID, Programs.COLUMN_BROWSABLE,
        )
        return resolver.queryTvRows(Programs.CONTENT_URI, columns) { cursor ->
            WatchNextRow(
                cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3),
                cursor.isNull(4) || cursor.getInt(4) != 0,
            )
        }
    }

    override fun insert(values: ContentValues) = resolver.insert(Programs.CONTENT_URI, values) != null
    override fun update(id: Long, values: ContentValues) =
        resolver.update(TvContract.buildWatchNextProgramUri(id), values, null, null) > 0

    override fun delete(id: Long) = resolver.delete(TvContract.buildWatchNextProgramUri(id), null, null) > 0
}

// Called only on the same serialized IO dispatcher as the widget. No installed widget is required.
internal fun publishWatchNext(
    context: Context,
    progress: PlaybackProgress?,
    language: ContentLanguage,
    gateway: WatchNextGateway? = null,
) {
    if (!context.supportsTvHomePrograms()) return
    val prefs = context.getSharedPreferences("watch_next", Context.MODE_PRIVATE)
    val last = prefs.getString("published", null)
    val pendingInsert = prefs.getBoolean("pending_insert", false)
    if (progress == null && last == null && !pendingInsert) return
    val tv = gateway ?: TvWatchNextGateway(context.contentResolver)
    try {
        // Some launchers return other publishers' rows. Only mutate our dedicated slot by row URI.
        val owned = tv.ownedRows(context) ?: return
        if (progress == null) {
            if (tv.removeObsoleteRows(owned, current = null)) prefs.edit { clear() }
            return
        }
        val key = "${progress.animeId}/${progress.episode.ifBlank { progress.videoId.toString() }}"
        val slot = tv.prepareSlot(owned, prefs, key, last) ?: return
        val values = context.continueProgramValues(progress, key, language, WATCH_NEXT_PROVIDER_ID).apply {
            put(Programs.COLUMN_WATCH_NEXT_TYPE, Programs.WATCH_NEXT_TYPE_CONTINUE)
            put(Programs.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, progress.updatedAtMs)
        }
        slot.publish(tv, prefs, values, key, last, pendingInsert)
    } catch (_: RuntimeException) {
        // TV launchers may disable Watch Next or deny access. Retry on the next local change.
    }
}

private fun WatchNextGateway.ownedRows(context: Context) =
    rows()?.filter { it.packageName == context.packageName && it.providerId == WATCH_NEXT_PROVIDER_ID }

private fun WatchNextGateway.removeObsoleteRows(owned: List<WatchNextRow>, current: WatchNextRow?): Boolean =
    owned.all { it == current || delete(it.id) }

private class WatchNextSlot(val current: WatchNextRow?) {
    fun publish(
        tv: WatchNextGateway, prefs: SharedPreferences, values: ContentValues,
        key: String, last: String?, pendingInsert: Boolean,
    ) {
        // The provider outlives this process. Persist cleanup intent before the first insert so a
        // crash between the two stores cannot leave an invisible-to-us program after sign-out.
        val accepted = if (current == null) {
            if (!pendingInsert && !prefs.commitChanges { putBoolean("pending_insert", true) }) return
            tv.insert(values)
        } else tv.update(current.id, values)
        if (!accepted) return
        if (last != key || pendingInsert || current == null) {
            prefs.edit { putString("published", key).remove("pending_insert") }
        }
    }
}

private fun WatchNextGateway.prepareSlot(
    owned: List<WatchNextRow>, prefs: SharedPreferences, key: String, last: String?,
): WatchNextSlot? {
    // Dismissal can either hide a row or remove it outright. Never re-add that same episode.
    if (owned.isEmpty() && last == key) return null
    val hidden = owned.any { !it.browsable && it.contentId == key }
    val current = if (hidden) null else owned.firstOrNull { it.browsable }
    if (!removeObsoleteRows(owned, current)) return null
    if (!hidden) return WatchNextSlot(current)
    prefs.edit { putString("published", key) }
    return null
}

// These fields are common to Android TV PreviewPrograms and WatchNextPrograms.
@RequiresApi(Build.VERSION_CODES.O)
internal fun Context.continueProgramValues(
    progress: PlaybackProgress,
    key: String,
    language: ContentLanguage,
    providerId: String,
    poster: String = "android.resource://$packageName/drawable/app_banner_full",
) =
    ContentValues().apply {
        put(Programs.COLUMN_INTERNAL_PROVIDER_ID, providerId)
        put(Programs.COLUMN_CONTENT_ID, key)
        put(Programs.COLUMN_TYPE, if (progress.episode.isBlank()) Programs.TYPE_MOVIE else Programs.TYPE_TV_EPISODE)
        put(Programs.COLUMN_TITLE, progress.animeTitle.ifBlank { localizedString(R.string.ui_anime, language) })
        if (progress.episode.isNotBlank()) {
            put(Programs.COLUMN_EPISODE_DISPLAY_NUMBER, progress.episode)
            put(Programs.COLUMN_EPISODE_TITLE, localizedString(R.string.player_cast_episode_format, language, progress.episode))
        } else {
            putNull(Programs.COLUMN_EPISODE_DISPLAY_NUMBER)
            putNull(Programs.COLUMN_EPISODE_TITLE)
        }
        put(Programs.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, progress.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (progress.durationMs > 0L) {
            put(Programs.COLUMN_DURATION_MILLIS, progress.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        } else putNull(Programs.COLUMN_DURATION_MILLIS)
        put(Programs.COLUMN_INTENT_URI, continueAnimeIntent(progress.animeId).toUri(Intent.URI_INTENT_SCHEME))
        put(Programs.COLUMN_POSTER_ART_URI, poster)
        put(Programs.COLUMN_POSTER_ART_ASPECT_RATIO, Programs.ASPECT_RATIO_16_9)
    }
