package me.yummydroid.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.commitChanges
import me.yummydroid.app.data.uiLanguage

internal const val TV_CHANNEL_SIZE = 10
internal const val TV_CHANNEL_ID = "yummydroid.continue.channel"
private const val PREFS = "continue_tv_channel"
private const val MANAGED = "managed"
private const val OWNER = "owner"
private const val PUBLISHED = "published"
private const val DISMISSED = "dismissed"

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
internal fun Context.supportsTvHomePrograms(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isTelevisionDevice()

internal data class TvChannelRow(
    val id: Long,
    val packageName: String?,
    val providerId: String?,
    val type: String?,
    val visible: Boolean,
    val name: String?,
)

internal data class TvPreviewRow(
    val id: Long,
    val channelId: Long,
    val packageName: String?,
    val providerId: String?,
    val contentId: String?,
    val visible: Boolean,
)

internal interface TvChannelGateway {
    fun channels(): List<TvChannelRow>?
    fun createChannel(values: ContentValues): Long?
    fun updateChannel(id: Long, values: ContentValues)
    fun writeLogo(id: Long): Boolean
    fun deleteChannel(id: Long): Boolean
    fun programs(channelId: Long): List<TvPreviewRow>?
    fun putProgram(id: Long?, values: ContentValues): Boolean
    fun deleteProgram(id: Long): Boolean
    fun poster(entry: PlaybackProgress, language: ContentLanguage): String
    fun retainPosters(uris: Set<String>)
}

@RequiresApi(Build.VERSION_CODES.O)
private fun TvChannelGateway.ownedChannels(context: Context) = channels()?.filter {
    it.packageName == context.packageName && it.providerId == TV_CHANNEL_ID && it.type == Channels.TYPE_PREVIEW
}

private fun Context.tvChannelName(language: ContentLanguage) =
    getString(R.string.app_name) + " · " + localizedString(R.string.continue_widget_title, language)

// Only an explicit settings action may create a channel or prompt the user to show it.
internal suspend fun prepareTvChannelAccess(context: Context, gateway: TvChannelGateway? = null): Intent? =
    withContext(ContinueWidgetProvider.dispatcher) {
        if (!context.supportsTvHomePrograms()) return@withContext null
        val settings = AppSettingsStorage(context).read()
        if (!settings.tvChannelEnabled) return@withContext null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tv = gateway ?: AndroidTvChannelGateway(context)
        try {
            val owned = tv.ownedChannels(context) ?: return@withContext null
            // Persist cleanup responsibility before handing any data to the external provider.
            if (!prefs.getBoolean(MANAGED, false) && !prefs.commitChanges { putBoolean(MANAGED, true) }) {
                return@withContext null
            }
            val current = owned.firstOrNull { it.visible } ?: owned.firstOrNull()
            val id = current?.id ?: tv.createChannel(ContentValues().apply {
                put(Channels.COLUMN_TYPE, Channels.TYPE_PREVIEW)
                put(Channels.COLUMN_INTERNAL_PROVIDER_ID, TV_CHANNEL_ID)
                put(Channels.COLUMN_DISPLAY_NAME, context.tvChannelName(settings.uiLanguage))
                put(Channels.COLUMN_APP_LINK_INTENT_URI, context.continueAnimeIntent(null).toUri(Intent.URI_INTENT_SCHEME))
            }) ?: return@withContext null
            if (!tv.writeLogo(id) || !AppSettingsStorage(context).read().tvChannelEnabled) return@withContext null
            if (current?.visible == true) {
                refreshTvChannel()
                return@withContext null
            }
            Intent(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE).putExtra(TvContract.EXTRA_CHANNEL_ID, id)
        } catch (_: RuntimeException) {
            null // Some TV launchers expose neither preview channels nor the visibility chooser.
        }
    }

internal fun refreshTvChannel() = ContinueWidgetHistory.updates.update { it + 1 }

// Called on the same IO dispatcher as preparation, Watch Next publication and session cleanup.
internal fun syncTvChannel(
    context: Context,
    enabled: Boolean,
    profileId: Long?,
    entries: List<PlaybackProgress>,
    gateway: TvChannelGateway?,
    language: ContentLanguage = ContentLanguage.Russian,
    isCurrent: () -> Boolean = { true },
) {
    if (!context.supportsTvHomePrograms()) return
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (!prefs.getBoolean(MANAGED, false)) return
    val tv = gateway ?: AndroidTvChannelGateway(context)
    try {
        if (!enabled || entries.isEmpty()) tv.retainPosters(emptySet())
        val owned = tv.ownedChannels(context) ?: return
        if (!enabled || owned.isEmpty()) {
            // Deleting an owned channel also removes its preview programs from TvProvider.
            if (owned.all { tv.deleteChannel(it.id) }) prefs.edit { clear() }
            tv.retainPosters(emptySet())
            return
        }
        val channel = owned.firstOrNull { it.visible } ?: owned.first()
        val programs = tv.programs(channel.id)?.filter {
            it.channelId == channel.id && it.packageName == context.packageName &&
                it.providerId?.startsWith("$TV_CHANNEL_ID/") == true
        } ?: return
        if (!isCurrent()) return
        val owner = profileId ?: 0L
        val sameOwner = prefs.getLong(OWNER, -1L) == owner
        val previous = if (sameOwner) prefs.getStringSet(PUBLISHED, null).orEmpty() else emptySet()
        val dismissed = if (sameOwner) prefs.getStringSet(DISMISSED, null).orEmpty().toMutableSet() else mutableSetOf()
        if (channel.visible && sameOwner) {
            // A launcher may mark a preview unbrowsable or delete it. Both indicate a dismissal.
            dismissed += previous - programs.mapNotNull { it.contentId }.toSet()
            programs.filterNot { it.visible }.mapNotNullTo(dismissed) { it.contentId }
        }
        fun PlaybackProgress.key() = "$animeId/${episode.ifBlank { videoId.toString() }}"
        val desired = if (channel.visible) entries.filterNot { it.key() in dismissed }.take(TV_CHANNEL_SIZE) else emptyList()
        val wanted = desired.mapTo(mutableSetOf()) { it.key() }
        val keep = mutableMapOf<String, Long>()
        for (row in programs) {
            val key = row.contentId
            if (sameOwner && row.visible && key != null && key in wanted && key !in keep) keep[key] = row.id
            else if (!tv.deleteProgram(row.id)) return
        }
        val name = context.tvChannelName(language)
        if (channel.visible && channel.name != name) {
            tv.updateChannel(channel.id, ContentValues().apply { put(Channels.COLUMN_DISPLAY_NAME, name) })
        }
        val published = mutableSetOf<String>()
        val artwork = mutableSetOf<String>()
        desired.forEachIndexed { index, entry ->
            if (!isCurrent()) return
            val key = entry.key()
            val poster = tv.poster(entry, language)
            val values = context.continueProgramValues(entry, key, language, "$TV_CHANNEL_ID/${entry.animeId}", poster).apply {
                put(PreviewPrograms.COLUMN_CHANNEL_ID, channel.id)
                put(PreviewPrograms.COLUMN_WEIGHT, TV_CHANNEL_SIZE - index)
            }
            if (!isCurrent()) return
            if (tv.putProgram(keep[key], values)) {
                published += key
                artwork += poster
            }
        }
        tv.retainPosters(artwork)
        prefs.edit {
            putLong(OWNER, owner)
            putStringSet(PUBLISHED, published)
            putStringSet(DISMISSED, dismissed.toList().takeLast(32).toSet())
        }
    } catch (_: RuntimeException) {
        // Keep the durable cleanup marker so the next refresh can retry a partial operation.
    }
}
