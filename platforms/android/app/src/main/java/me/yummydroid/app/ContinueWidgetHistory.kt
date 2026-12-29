package me.yummydroid.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.uiLanguage

// The playback cache can contain a previous login's history, including after logout.
// Only a local save or an accepted profile snapshot establishes ownership for the launcher.
internal data class WidgetHistory(val profileId: Long?, val entries: List<PlaybackProgress>)

internal object ContinueWidgetHistory {
    val history = MutableStateFlow<WidgetHistory?>(null)
    val updates = MutableStateFlow(0L)

    fun saved(profileId: Long?, progress: PlaybackProgress) {
        history.update { current ->
            val older = current?.takeIf { it.profileId == profileId }?.entries.orEmpty()
                .filterNot { it.animeId == progress.animeId }
            WidgetHistory(profileId, (listOf(progress) + older).take(MAX_TITLES))
        }
    }

    fun synced(profileId: Long?, latestByAnime: List<PlaybackProgress>) {
        history.value = WidgetHistory(profileId, latestByAnime.take(MAX_TITLES))
    }

    private const val MAX_TITLES = 32
}

internal data class WidgetRequest(
    val context: ContentContext,
    val marks: Map<Long, UserAnimeMark>,
    val downloads: List<OfflineAnimeEntry>?,
    val history: WidgetHistory?,
    val revision: Long,
    val update: Long,
    val watchNextEnabled: Boolean = false,
    val tvChannelEnabled: Boolean = false,
    val watchedPolicy: WatchedPolicy = WatchedPolicy.Percent(),
    val uiLanguage: ContentLanguage = context.language,
)

internal suspend fun observeContinueWidget(
    context: Context,
    state: StateFlow<YummyDroidUiState>,
    storage: PlaybackProgressStorage,
    summaries: HistoryAnimeCacheStorage,
) {
    combine(state, storage.historyRevisions, ContinueWidgetHistory.history, ContinueWidgetHistory.updates) {
        current, revision, history, update ->
        if (current.auth.loading && current.auth.profile == null) return@combine null
        WidgetRequest(
            current.contentContext(), current.cardAnimeMarks,
            if (current.forcedOfflineMode) current.offlineEntries.readyListOrEmpty() else null,
            history, revision, update, current.settings.watchNextEnabled, current.settings.tvChannelEnabled,
            current.settings.watchedPolicy,
            current.settings.uiLanguage,
        )
    }.distinctUntilChanged().collect { request ->
        if (request == null) return@collect
        ContinueWidgetProvider.refresh(context, storage, summaries, request) {
            val current = state.value
            current.contentContext() == request.context &&
                current.settings.watchNextEnabled == request.watchNextEnabled &&
                current.settings.tvChannelEnabled == request.tvChannelEnabled &&
                current.settings.watchedPolicy == request.watchedPolicy &&
                current.settings.uiLanguage == request.uiLanguage
        }
    }
}
