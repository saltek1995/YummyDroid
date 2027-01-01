package me.yummydroid.app

import me.yummydroid.app.data.playbackRequest
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.offlineDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.ui.playerEpisodeOrder
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.ui.matchingVoiceKeyForGroup
import me.yummydroid.app.ui.preferredEpisodeVariant
import me.yummydroid.app.ui.sortedForPlayer

internal data class LoadedAnimeDetails(
    val details: AnimeDetails,
    val videos: List<VideoVariant>,
    val offlineMode: Boolean = false,
    val selectedVideoGroup: String? = null,
    val restoredVideoGroup: String? = null,
    val cacheAfterLoad: (() -> Unit)? = null,
)

internal fun LoadedAnimeDetails.forTitleAccess(access: TitleAccess): LoadedAnimeDetails {
    if (!access.offlineOnly) return this
    return copy(
        details = details.localTitleMetadata(),
        videos = videos.filter { it.animeId == details.id && it.isOfflineAvailable },
        offlineMode = true,
    )
}

/** Keep the current title visible on network loss without making it an explicit local visit. */
internal fun LoadedAnimeDetails.localView(saved: OfflineTitle?): LoadedAnimeDetails =
    saved?.takeIf { it.anime.id == details.id }?.prepareSavedTitle(details)
        ?: forTitleAccess(TitleAccess(offlineOnly = true, localTitleId = null))

/** Both clients enter the same title screen with committed local variants only. */
internal fun OfflineTitle.prepareSavedTitle(metadata: AnimeDetails? = null): LoadedAnimeDetails {
    val source = metadata?.takeIf { it.id == anime.id } ?: anime.offlineDetails()
    return LoadedAnimeDetails(
        details = source.localTitleMetadata(),
        videos = downloadedVariants,
        offlineMode = true,
    )
}

data class NextTitleSuggestion(
    val requestId: Long,
    val fromAnimeId: Long,
    val nextAnimeId: Long,
    val title: String,
)

internal fun VideoVariant.hasFollowingEpisodeIn(allVideos: List<VideoVariant>): Boolean {
    // A voice can have its own source index. Compare one representative per episode.
    val episodes = allVideos.asSequence()
        .filter { it.animeId == animeId }
        .groupingBy { it.matchingEpisodeKey }
        .reduce { _, first, candidate -> minOf(first, candidate, playerEpisodeOrder) }
    val current = episodes[matchingEpisodeKey] ?: this
    return episodes.values.any { playerEpisodeOrder.compare(it, current) > 0 }
}

internal class CompletedTitle(
    val session: Any,
    val viewerContext: Any,
    val details: AnimeDetails?,
    val videos: List<VideoVariant>,
    val offline: Boolean,
)

private fun LoadedAnimeDetails.firstPlayableEpisode(
    offline: Boolean,
    hasLocal: (VideoVariant) -> Boolean,
    acceptsUrl: (String) -> Boolean,
): VideoVariant? {
    val localOnly = offline || offlineMode
    val eligible = videos.filter {
        it.animeId == details.id && (!localOnly || hasLocal(it))
    }
    val earliest = eligible.sortedForPlayer().firstOrNull() ?: return null
    val preferred = restoredVideoGroup ?: selectedVideoGroup
    return eligible.filter {
        it.matchingEpisodeKey == earliest.matchingEpisodeKey &&
            (restoredVideoGroup == null || it.groupKey == restoredVideoGroup) &&
            (hasLocal(it) || it.playbackRequest()?.url?.let(acceptsUrl) == true)
    }.preferredEpisodeVariant(preferred, eligible.matchingVoiceKeyForGroup(preferred))
}

/** Only an actual end event may suggest the immediate successor. Opening it always takes confirmation. */
internal class ClientNextTitle(
    private val scope: CoroutineScope,
    private val loadAnime: suspend (Long, Boolean) -> LoadedAnimeDetails,
    private val startPlayback: (LoadedAnimeDetails, VideoVariant) -> Unit,
    private val onUnavailable: (Long) -> Unit,
    private val current: (VideoVariant) -> CompletedTitle?,
    private val publish: (NextTitleSuggestion?) -> Unit,
    private val hasLocal: (VideoVariant) -> Boolean = { it.isOfflineAvailable },
    private val acceptsUrl: (String) -> Boolean = { true },
) {
    private class Request(
        val id: Long,
        val origin: CompletedTitle,
        val video: VideoVariant,
    ) {
        fun matches(value: CompletedTitle) =
            value.session === origin.session && value.viewerContext == origin.viewerContext
    }

    private var nextRequestId = 0L
    private var request: Request? = null
    private var lookup: Job? = null
    private var candidate: Pair<LoadedAnimeDetails, VideoVariant>? = null
    private var handled: Request? = null

    fun onPlaybackCompleted(video: VideoVariant): Boolean {
        val state = current(video) ?: return false
        if (state.videos.none { it.animeId == video.animeId } || video.hasFollowingEpisodeIn(state.videos)) return false
        if (handled?.let { it.matches(state) && it.video.isSameEpisodeAs(video) } == true) return true
        clearActiveSuggestion()
        lookup?.cancel()
        val started = Request(++nextRequestId, state, video)
        request = started
        handled = started
        lookup = scope.launch {
            try {
                withTimeout(LookupTimeoutMs) { findSuggestion(started) }
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                unavailableIfCurrent(started)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unavailableIfCurrent(started)
            }
        }
        return true
    }

    fun confirm(requestId: Long) {
        val active = request?.takeIf { it.id == requestId } ?: return
        val selected = candidate ?: run {
            clearRequest(active)
            return
        }
        if (!isCurrent(active)) {
            clearRequest(active)
            return
        }
        clearRequest(active)
        startPlayback(selected.first, selected.second)
    }

    fun dismiss(requestId: Long) {
        val active = request?.takeIf { it.id == requestId } ?: return
        lookup?.cancel()
        clearRequest(active)
    }

    fun cancel() {
        lookup?.cancel()
        request = null
        lookup = null
        candidate = null
        handled = null
        publish(null)
    }

    private suspend fun findSuggestion(active: Request) {
        if (!isCurrent(active)) return
        val next = active.immediateSuccessor() ?: return unavailableIfCurrent(active)
        if (!isCurrent(active)) return
        val loaded = loadAnime(next.id, active.origin.offline)
        if (loaded.details.id != next.id) return unavailableIfCurrent(active)
        val first = loaded.firstPlayableEpisode(active.origin.offline, hasLocal, acceptsUrl)
            ?: return unavailableIfCurrent(active)
        if (!isCurrent(active)) return
        candidate = loaded to first
        publish(NextTitleSuggestion(active.id, active.video.animeId, next.id, loaded.details.title.ifBlank { next.title }))
    }

    private suspend fun Request.immediateSuccessor(): RelatedAnime? {
        val animeId = video.animeId
        val details = origin.details?.takeIf { it.id == animeId }
            ?: loadAnime(animeId, origin.offline).details.takeIf { it.id == animeId }
            ?: return null
        val index = details.relatedAnime.indexOfFirst { it.id == animeId }
        if (index < 0) return null
        return details.relatedAnime.getOrNull(index + 1)?.takeIf { it.id > 0L && it.id != animeId }
    }

    private fun unavailableIfCurrent(active: Request) {
        if (!isCurrent(active)) return
        clearRequest(active)
        onUnavailable(active.video.animeId)
    }

    private fun isCurrent(active: Request): Boolean =
        request === active && current(active.video)?.let(active::matches) == true

    private fun clearActiveSuggestion() {
        candidate = null
        publish(null)
    }

    private fun clearRequest(active: Request) {
        if (request !== active) return
        request = null
        lookup = null
        clearActiveSuggestion()
    }

    private companion object {
        const val LookupTimeoutMs = 10_000L
    }
}
