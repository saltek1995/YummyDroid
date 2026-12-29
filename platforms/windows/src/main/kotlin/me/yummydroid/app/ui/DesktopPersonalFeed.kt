package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import java.util.prefs.Preferences
import me.yummydroid.app.LoadState
import me.yummydroid.app.PersonalFeedStore
import me.yummydroid.app.data.PersonalFeedSource

internal class DesktopFeedStorage(private val store: Preferences?) : PersonalFeedStore() {
    private val memory = mutableMapOf<String, Record>()

    override fun read(name: String): Record {
        if (store == null) return memory[name] ?: Record("", emptySet(), false)
        return Record(
            store.get("feed_${name}_order", ""),
            store.get("feed_${name}_hidden", "").split(',').toSet(),
            store.getBoolean("feed_${name}_launch", false),
        )
    }

    override fun write(name: String, record: Record) {
        if (store == null) {
            memory[name] = record
            return
        }
        store.put("feed_${name}_order", record.order)
        store.put("feed_${name}_hidden", record.hidden.joinToString(","))
        store.putBoolean("feed_${name}_launch", record.onLaunch)
    }
}

@Composable
internal fun DesktopPersonalFeed(state: DesktopState, navigation: DesktopNavigation) {
    val viewer = state.profile?.id
    val revision = state.sessionRevision
    key(viewer, revision) {
        val source = remember(state) {
            PersonalFeedSource(viewer, state.catalog.api, tokenForProfile = { owner ->
                state.token?.takeIf { state.sessionRevision == revision && state.profile?.id == owner }
            })
        }
        val rows = state.history
        val titles = remember(rows) { rows.map { it.anime } }
        val progress = remember(rows) { rows.associate { it.anime.id to it.asProgress() } }
        val history = when {
            titles.isNotEmpty() -> LoadState.Ready(titles)
            state.historyLoading -> LoadState.Loading
            state.historyError != null -> LoadState.Error(state.historyError.orEmpty())
            else -> LoadState.Ready(emptyList())
        }
        Box(Modifier.fillMaxSize().focusRequester(navigation.content)) {
            PersonalFeedScreen(
                state.feed, source, state.preferences.feed, LocalUiLanguage.current.locale,
                cachedSchedule = state.feedScheduleRows, history = history, progress = progress, loadHistory = state::loadFeedHistory,
                onOpenAnime = { state.open(it) },
                onOpenCollection = { state.openFeedCollection(it.id) },
                onOpenSection = state::openFeedSection,
            )
        }
    }
}
