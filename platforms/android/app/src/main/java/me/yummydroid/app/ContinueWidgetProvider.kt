package me.yummydroid.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.hasInternetConnection
import me.yummydroid.app.data.uiLanguage

class ContinueWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                refresh(app, PlaybackProgressStorage(app), HistoryAnimeCacheStorage(app))
                // A running app also has the latest watch marks and forced-offline state.
                ContinueWidgetHistory.updates.update { it + 1 }
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        private const val PREFS = "continue_widget"
        private const val REFERENCES = "entries"

        // Serialize launcher writes on IO. AuthStorage can hold its session lock while queuing a clear.
        internal val dispatcher = Dispatchers.IO.limitedParallelism(1)
        private val scope = CoroutineScope(SupervisorJob() + dispatcher)

        internal fun clear(
            context: Context,
            gateway: WatchNextGateway? = null,
            channel: TvChannelGateway? = null,
        ): Job {
            val expected = ContinueWidgetHistory.history.value
            return scope.launch {
                // A new login may already have replaced the invalidated session while work was queued.
                if (AuthStorage(context).readProfile() == null) clearNow(context, gateway, channel, expected)
            }
        }

        private fun clearNow(
            context: Context,
            gateway: WatchNextGateway?,
            channel: TvChannelGateway?,
            expected: WidgetHistory?,
        ) {
            ContinueWidgetHistory.history.compareAndSet(expected, null)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { clear() }
            publish(context, null, AppSettingsStorage(context).read().uiLanguage, false, gateway)
            syncTvChannel(context, false, null, emptyList(), channel)
        }

        internal suspend fun refresh(
            context: Context,
            storage: PlaybackProgressStorage,
            summaries: HistoryAnimeCacheStorage,
            request: WidgetRequest? = null,
            gateway: WatchNextGateway? = null,
            channel: TvChannelGateway? = null,
            isCurrent: () -> Boolean = { true },
        ) = withContext(dispatcher) {
            if (!isCurrent()) return@withContext
            val auth = AuthStorage(context)
            val profileId = auth.readProfile()?.id
            if (request != null && request.context.profileId != profileId) {
                // Logout publishes the guest UI before clearing credentials. A request from a
                // previous authenticated profile, however, must never erase the new profile's state.
                if (request.isCurrentLogout(isCurrent)) clearNow(context, gateway, channel, request.history)
                return@withContext
            }
            fun stillCurrent() = isCurrent() && auth.readProfile()?.id == profileId
            val candidates = context.saveReferences(profileId, request, ::stillCurrent) ?: return@withContext
            val options = context.widgetOptions(request)
            publishEligible(context, candidates, options, storage, summaries, gateway, channel, ::stillCurrent)
        }

        private fun publishEligible(
            context: Context,
            candidates: WidgetCandidates,
            options: WidgetOptions,
            storage: PlaybackProgressStorage,
            summaries: HistoryAnimeCacheStorage,
            gateway: WatchNextGateway?,
            channel: TvChannelGateway?,
            stillCurrent: () -> Boolean,
        ) {
            if (!options.channel) syncTvChannel(context, false, null, emptyList(), channel)
            if (!options.hasDestination(context)) {
                publishWatchNext(context, null, options.language, gateway)
                return
            }
            val eligible = options.eligibleEntries(context, candidates, storage, summaries)
            if (!stillCurrent()) return
            publish(context, eligible.firstOrNull(), options.language, options.watchNext, gateway)
            if (options.channel && stillCurrent()) {
                syncTvChannel(context, true, candidates.profileId, eligible, channel, options.language, stillCurrent)
            }
        }

        private fun WidgetRequest.isCurrentLogout(isCurrent: () -> Boolean) =
            context.profileId == null && isCurrent() && history == ContinueWidgetHistory.history.value

        private data class WidgetCandidates(
            val profileId: Long?,
            val request: WidgetRequest?,
            val known: WidgetHistory?,
            val refs: Set<String>,
        )

        private fun Context.saveReferences(
            profileId: Long?,
            request: WidgetRequest?,
            stillCurrent: () -> Boolean,
        ): WidgetCandidates? {
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val known = request?.history?.takeIf { it.profileId == profileId }
            val refs = prefs.widgetReferences(profileId, request, known)
            if (!stillCurrent()) return null
            if (request?.history != null && request.history.profileId != profileId) {
                ContinueWidgetHistory.history.compareAndSet(request.history, null)
            }
            // Store only references, so a launcher restart must revalidate them against local history.
            if (refs != prefs.getStringSet(REFERENCES, null)) prefs.edit { putStringSet(REFERENCES, refs) }
            return WidgetCandidates(profileId, request, known, refs)
        }

        private fun SharedPreferences.widgetReferences(
            profileId: Long?,
            request: WidgetRequest?,
            known: WidgetHistory?,
        ): Set<String> {
            val marks = request?.marks.orEmpty()
            if (known != null) {
                return known.entries.asSequence()
                    .filterNot { marks[it.animeId]?.list == UserAnimeListMark.Watched }
                    .map { it.widgetReference(profileId) }.toSet()
            }
            // A standalone launcher broadcast has no watch marks. Reuse the app's filtered references
            // instead of reintroducing watched titles from the in-memory playback snapshot.
            return getStringSet(REFERENCES, null).orEmpty().filterTo(mutableSetOf()) { reference ->
                val id = reference.substringAfter('/').substringBefore('/').toLongOrNull()
                reference.startsWith("${profileId ?: 0L}/") && id != null && marks[id]?.list != UserAnimeListMark.Watched
            }
        }

        private data class WidgetOptions(
            val watchNext: Boolean,
            val channel: Boolean,
            val language: ContentLanguage,
            val watchedPolicy: WatchedPolicy,
        )

        private fun Context.widgetOptions(request: WidgetRequest?): WidgetOptions {
            if (request != null) {
                val tvHome = supportsTvHomePrograms()
                return WidgetOptions(
                    tvHome && request.watchNextEnabled, tvHome && request.tvChannelEnabled, request.uiLanguage, request.watchedPolicy,
                )
            }
            val settings = AppSettingsStorage(this).read()
            val tvHome = supportsTvHomePrograms()
            return WidgetOptions(
                tvHome && settings.watchNextEnabled, tvHome && settings.tvChannelEnabled, settings.uiLanguage, settings.watchedPolicy,
            )
        }

        private fun WidgetOptions.hasDestination(context: Context) =
            watchNext || channel || context.continueWidgetIds().isNotEmpty()

        private fun WidgetOptions.eligibleEntries(
            context: Context,
            candidates: WidgetCandidates,
            storage: PlaybackProgressStorage,
            summaries: HistoryAnimeCacheStorage,
        ) = runCatching {
            val (profileId, request, known, refs) = candidates
            val downloads = if (request != null) request.downloads
            else if (context.hasInternetConnection()) null else OfflineAnimeStorage(context).readAll()
            val history = known?.entries ?: storage.readForProfile(profileId).latestHistoryByAnime()
            history.asSequence()
                .filter { it.widgetReference(profileId) in refs }
                .filter { known == null || it == storage.read(it.animeId) }
                .filter {
                    listOf(it).latestUnfinishedAnime(request?.marks.orEmpty(), downloads, watchedPolicy, readSummary = summaries::read) != null
                }
                .distinctBy { it.animeId }
                .take(if (channel) TV_CHANNEL_SIZE else 1)
                .map { it.withWidgetMetadata(summaries, channel) }
                .toList()
        }.getOrDefault(emptyList())

        private fun PlaybackProgress.withWidgetMetadata(
            summaries: HistoryAnimeCacheStorage,
            channel: Boolean,
        ): PlaybackProgress {
            if (animeTitle.isNotBlank() && (!channel || posterUrl.isNotBlank())) return this
            val summary = summaries.read(animeId)
            return copy(
                animeTitle = animeTitle.ifBlank { summary?.title.orEmpty() },
                posterUrl = posterUrl.ifBlank { summary?.posterUrl.orEmpty() },
            )
        }

        private fun Context.continueWidgetIds(): IntArray = try {
            AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, ContinueWidgetProvider::class.java))
        } catch (_: RuntimeException) {
            intArrayOf()
        }

        private fun publish(
            context: Context,
            progress: PlaybackProgress?,
            language: ContentLanguage,
            watchNext: Boolean,
            gateway: WatchNextGateway?,
        ) {
            publishWatchNext(context, progress.takeIf { watchNext }, language, gateway)
            val ids = context.continueWidgetIds()
            if (ids.isEmpty()) return
            try {
                AppWidgetManager.getInstance(context).updateAppWidget(ids, context.continueWidgetViews(progress, language))
            } catch (_: RuntimeException) {
                // A host can disappear or deny updates between the lookup and publication.
            }
        }
    }
}

internal fun PlaybackProgress.widgetReference(profileId: Long?): String =
    "${profileId ?: 0L}/$animeId/$videoId/$updatedAtMs/$positionMs"

internal fun Context.continueAnimeIntent(animeId: Long?): Intent =
    Intent(this, MainActivity::class.java).apply {
        action = "$packageName.CONTINUE_WATCHING"
        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra("anime_id", animeId ?: 0L)
    }

// Keep a single identity so an update also replaces the old link held by the launcher.
internal fun Context.continueWidgetTap(animeId: Long?): PendingIntent =
    PendingIntent.getActivity(this, 0, continueAnimeIntent(animeId), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

private fun Context.continueWidgetViews(progress: PlaybackProgress?, language: ContentLanguage): RemoteViews {
    return RemoteViews(packageName, R.layout.continue_widget).apply {
        setOnClickPendingIntent(R.id.continue_widget_card, continueWidgetTap(progress?.animeId))
        setTextViewText(R.id.continue_widget_header, localizedString(R.string.continue_widget_title, language))
        val title = progress?.animeTitle?.takeIf(String::isNotBlank)
            ?: localizedString(if (progress == null) R.string.app_name else R.string.ui_anime, language)
        setTextViewText(R.id.continue_widget_anime, title)
        val position = if (progress == null) localizedString(R.string.continue_widget_empty, language) else {
            val time = formatPlaybackTime(progress.positionMs)
            if (progress.episode.isBlank()) time
            else localizedString(R.string.ux_history_position, language, progress.episode, time)
        }
        setTextViewText(R.id.continue_widget_position, position)
        val showProgress = progress != null && progress.durationMs > 0
        setViewVisibility(R.id.continue_widget_progress, if (showProgress) View.VISIBLE else View.GONE)
        if (progress != null && showProgress) {
            val percent = (100.0 * progress.positionMs / progress.durationMs).toInt().coerceIn(0, 100)
            setProgressBar(R.id.continue_widget_progress, 100, percent, false)
        }
    }
}
