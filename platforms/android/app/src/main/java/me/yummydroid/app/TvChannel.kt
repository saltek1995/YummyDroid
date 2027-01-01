package me.yummydroid.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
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
            tv.prepareChannel(context, prefs, settings.uiLanguage)
        } catch (_: RuntimeException) {
            null // Some TV launchers expose neither preview channels nor the visibility chooser.
        }
    }

@RequiresApi(Build.VERSION_CODES.O)
private fun TvChannelGateway.prepareChannel(
    context: Context,
    prefs: SharedPreferences,
    language: ContentLanguage,
): Intent? {
    val owned = ownedChannels(context) ?: return null
    // Persist cleanup responsibility before handing any data to the external provider.
    if (!prefs.getBoolean(MANAGED, false) && !prefs.commitChanges { putBoolean(MANAGED, true) }) return null
    val current = owned.firstOrNull { it.visible } ?: owned.firstOrNull()
    val id = current?.id ?: createChannel(context.newChannelValues(language)) ?: return null
    if (!writeLogo(id) || !AppSettingsStorage(context).read().tvChannelEnabled) return null
    if (current?.visible == true) {
        refreshTvChannel()
        return null
    }
    return Intent(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE).putExtra(TvContract.EXTRA_CHANNEL_ID, id)
}

@RequiresApi(Build.VERSION_CODES.O)
private fun Context.newChannelValues(language: ContentLanguage) = ContentValues().apply {
    put(Channels.COLUMN_TYPE, Channels.TYPE_PREVIEW)
    put(Channels.COLUMN_INTERNAL_PROVIDER_ID, TV_CHANNEL_ID)
    put(Channels.COLUMN_DISPLAY_NAME, tvChannelName(language))
    put(Channels.COLUMN_APP_LINK_INTENT_URI, continueAnimeIntent(null).toUri(Intent.URI_INTENT_SCHEME))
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
        val channel = tv.channelToSync(context, prefs, enabled, entries) ?: return
        val programs = tv.ownedPrograms(context, channel.id) ?: return
        if (!isCurrent()) return
        val owner = profileId ?: 0L
        val sameOwner = prefs.getLong(OWNER, -1L) == owner
        val dismissed = prefs.channelDismissals(sameOwner, channel, programs)
        val desired = if (channel.visible) entries.filterNot { it.channelKey() in dismissed }.take(TV_CHANNEL_SIZE) else emptyList()
        val keep = tv.prunePrograms(programs, desired, sameOwner) ?: return
        val name = context.tvChannelName(language)
        if (channel.visible && channel.name != name) {
            tv.updateChannel(channel.id, ContentValues().apply { put(Channels.COLUMN_DISPLAY_NAME, name) })
        }
        val published = tv.publishPrograms(context, channel.id, desired, keep, language, isCurrent) ?: return
        prefs.edit {
            putLong(OWNER, owner)
            putStringSet(PUBLISHED, published)
            putStringSet(DISMISSED, dismissed.toList().takeLast(32).toSet())
        }
    } catch (_: RuntimeException) {
        // Keep the durable cleanup marker so the next refresh can retry a partial operation.
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private fun TvChannelGateway.channelToSync(
    context: Context,
    prefs: SharedPreferences,
    enabled: Boolean,
    entries: List<PlaybackProgress>,
): TvChannelRow? {
    if (!enabled || entries.isEmpty()) retainPosters(emptySet())
    val owned = ownedChannels(context) ?: return null
    if (enabled && owned.isNotEmpty()) return owned.firstOrNull { it.visible } ?: owned.first()
    // Deleting an owned channel also removes its preview programs from TvProvider.
    if (owned.all { deleteChannel(it.id) }) prefs.edit { clear() }
    retainPosters(emptySet())
    return null
}

private fun TvChannelGateway.ownedPrograms(context: Context, channelId: Long) =
    programs(channelId)?.filter {
        it.channelId == channelId && it.packageName == context.packageName &&
            it.providerId?.startsWith("$TV_CHANNEL_ID/") == true
    }

private fun SharedPreferences.channelDismissals(
    sameOwner: Boolean,
    channel: TvChannelRow,
    programs: List<TvPreviewRow>,
): Set<String> {
    if (!sameOwner) return emptySet()
    val previous = getStringSet(PUBLISHED, null).orEmpty()
    val dismissed = getStringSet(DISMISSED, null).orEmpty().toMutableSet()
    if (channel.visible) {
        // A launcher may mark a preview unbrowsable or delete it. Both indicate a dismissal.
        dismissed += previous - programs.mapNotNull { it.contentId }.toSet()
        programs.filterNot { it.visible }.mapNotNullTo(dismissed) { it.contentId }
    }
    return dismissed
}

private fun PlaybackProgress.channelKey() = "$animeId/${episode.ifBlank { videoId.toString() }}"

private fun TvChannelGateway.prunePrograms(
    programs: List<TvPreviewRow>,
    desired: List<PlaybackProgress>,
    sameOwner: Boolean,
): Map<String, Long>? {
    val wanted = desired.mapTo(mutableSetOf()) { it.channelKey() }
    val keep = mutableMapOf<String, Long>()
    for (row in programs) {
        val key = row.contentId
        if (sameOwner && row.visible && key != null && key in wanted && key !in keep) keep[key] = row.id
        else if (!deleteProgram(row.id)) return null
    }
    return keep
}

@RequiresApi(Build.VERSION_CODES.O)
private fun TvChannelGateway.publishPrograms(
    context: Context,
    channelId: Long,
    desired: List<PlaybackProgress>,
    keep: Map<String, Long>,
    language: ContentLanguage,
    isCurrent: () -> Boolean,
): Set<String>? {
    val published = mutableSetOf<String>()
    val artwork = mutableSetOf<String>()
    desired.forEachIndexed { index, entry ->
        if (!isCurrent()) return null
        val key = entry.channelKey()
        val poster = poster(entry, language)
        val values = context.continueProgramValues(entry, key, language, "$TV_CHANNEL_ID/${entry.animeId}", poster).apply {
            put(PreviewPrograms.COLUMN_CHANNEL_ID, channelId)
            put(PreviewPrograms.COLUMN_WEIGHT, TV_CHANNEL_SIZE - index)
        }
        if (!isCurrent()) return null
        if (putProgram(keep[key], values)) {
            published += key
            artwork += poster
        }
    }
    retainPosters(artwork)
    return published
}
