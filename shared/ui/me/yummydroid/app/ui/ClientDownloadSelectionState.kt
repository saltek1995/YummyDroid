package me.yummydroid.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.DownloadPlanBuildResult
import me.yummydroid.app.R
import me.yummydroid.app.buildDownloadPlan
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadQualitySamples
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.withoutLocalPlayback

internal enum class DownloadPlanStep {
    Episodes,
    Voice,
    Quality,
}

internal data class DownloadPlanDialogUiState(
    val step: DownloadPlanStep,
    val voices: List<DownloadVoiceChoice>,
    val episodeRange: String,
    val onlyMissing: Boolean,
    val selectedQuality: PreferredQuality,
    val qualityOptions: List<PreferredQuality>,
    val qualityError: String?,
    val retryAtMs: Long,
    val planResult: DownloadPlanBuildResult?,
    val grid: DownloadEpisodeGridSelection,
) {
    val canSubmit get() = (planResult?.scheduledCount ?: 0) > 0
    val qualityUnavailable get() = qualityOptions.isNotEmpty() && selectedQuality !in qualityOptions
    val preparing get() = grid.checked.isNotEmpty() && planResult == null && qualityError == null && !qualityUnavailable
}

internal class DownloadEpisodeGridSelection(
    val source: DownloadVoiceChoice,
    val checked: Set<Long>,
    val invalidRange: Boolean,
)

internal class DownloadPlanDialogUiActions(
    val onDismiss: () -> Unit,
    val onStepChange: (DownloadPlanStep) -> Unit,
    val onOnlyMissingToggle: () -> Unit,
    val onVoiceSelected: (DownloadVoiceChoice) -> Unit,
    val onQualitySelected: (PreferredQuality) -> Unit,
    val onConfirm: () -> Unit,
    val onRangeChange: (String) -> Unit,
    val onEpisodesSelected: (Set<Long>) -> Unit,
    val retry: () -> Unit,
)

internal data class DownloadPlanBuildRequest(
    val animeId: Long,
    val animeTitle: String,
    val videos: List<VideoVariant>,
    val quality: PreferredQuality,
    val voice: String,
    val onlyMissing: Boolean,
) {
    fun build(): DownloadPlanBuildResult = buildDownloadPlan(
        animeId = animeId,
        animeTitle = animeTitle,
        videos = videos,
        acceptableQualities = listOf(quality),
        selectedVoiceKeys = setOf(voice),
        voiceOrder = listOf(voice),
        onlyMissing = onlyMissing,
        selectedSourcesByVoice = mapOf(voice to videos.mapTo(linkedSetOf()) { it.downloadSourceKey }),
    )
}

internal class DownloadPlanDialogMutableState(
    initialVoice: DownloadVoiceChoice,
    selected: PreferredQuality,
) {
    var step by mutableStateOf(DownloadPlanStep.Episodes)
    var onlyMissing by mutableStateOf(true)
    var selectedVoiceKey by mutableStateOf(initialVoice.key)
        private set
    var episodeRange by mutableStateOf("")
        private set
    // Null represents the initial selection. A single film starts checked
    // whenever it becomes available, until the viewer explicitly clears it.
    var picked by mutableStateOf<Set<Long>?>(null)
        private set
    var selectedQuality by mutableStateOf(selected)
        private set
    var probeRevision by mutableIntStateOf(0)

    fun selectVoice(voice: DownloadVoiceChoice) {
        if (voice.key != selectedVoiceKey) {
            episodeRange = ""
            picked = null
            selectedVoiceKey = voice.key
        }
        step = DownloadPlanStep.Episodes
    }

    fun selectQuality(quality: PreferredQuality) {
        selectedQuality = quality
        step = DownloadPlanStep.Episodes
    }

    fun selectEpisodes(ids: Set<Long>) {
        episodeRange = ""
        picked = ids
    }

    fun enterRange(text: String) {
        episodeRange = text
        picked = emptySet()
    }

    fun grid(source: DownloadVoiceChoice): DownloadEpisodeGridSelection {
        val typed = episodeRange.isNotBlank()
        val range = if (typed) source.range(episodeRange) else null
        val checked = when {
            typed -> range.orEmpty()
            picked != null -> picked.orEmpty().intersect(source.available)
            source.episodes.size == 1 -> source.available
            else -> emptySet()
        }
        return DownloadEpisodeGridSelection(source, checked, invalidRange = typed && range == null)
    }
}

internal fun downloadPlanQualityOptions(
    resolvedQualitiesByVoice: Map<String, List<PreferredQuality>>,
    selectedVoice: String,
): List<PreferredQuality> = listOf(PreferredQuality.Auto) + resolvedQualitiesByVoice[selectedVoice].orEmpty()
    .filter { it.height != null }.distinctBy { it.height }.sortedByDescending { it.height }

private data class DownloadPlanQualityResult(
    val options: List<PreferredQuality> = emptyList(),
    val error: Throwable? = null,
)

// Scope results to the complete selection. Two different sets of episodes can
// choose the same sample, and a late response must never enable an older plan.
@Composable
private fun rememberDownloadQualities(
    voice: String,
    variants: List<VideoVariant>,
    revision: Int,
    resolve: suspend (Set<String>, List<VideoVariant>) -> Map<String, List<PreferredQuality>>,
): DownloadPlanQualityResult? {
    var result by remember(voice, variants, revision) { mutableStateOf<DownloadPlanQualityResult?>(null) }
    LaunchedEffect(voice, variants, revision) {
        if (variants.isEmpty()) return@LaunchedEffect
        val samples = variants.downloadQualitySamples().map(VideoVariant::withoutLocalPlayback)
        result = try {
            val qualities = resolve(setOf(voice), samples)
            currentCoroutineContext().ensureActive()
            DownloadPlanQualityResult(downloadPlanQualityOptions(qualities, voice))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            DownloadPlanQualityResult(error = error)
        }
    }
    return result
}

@Composable
private fun rememberDownloadPlan(request: DownloadPlanBuildRequest?): DownloadPlanBuildResult? {
    var result by remember(request) { mutableStateOf<DownloadPlanBuildResult?>(null) }
    LaunchedEffect(request) {
        if (request != null) result = withContext(Dispatchers.Default) { request.build() }
    }
    return result
}

@Composable
internal fun DownloadPlanDialog(
    animeId: Long,
    animeTitle: String,
    videos: List<VideoVariant>,
    selectedVideo: VideoVariant?,
    selected: PreferredQuality,
    onResolveSampledQualities: suspend (Set<String>, List<VideoVariant>) -> Map<String, List<PreferredQuality>>,
    onConfirm: (DownloadPlan) -> Unit,
    onDismiss: () -> Unit,
    downloaded: Set<Long> = emptySet(),
    queued: Set<Long> = emptySet(),
) {
    val catalog = remember(animeId, videos) { videos.filter { it.animeId == animeId } }
    val group = remember(catalog, selectedVideo) {
        selectedVideo?.takeIf { it.animeId == animeId }?.let { video ->
            if (catalog.any { it.groupKey == video.groupKey }) video.groupKey else video.downloadPlanVoiceKey
        }
    }
    val initial = remember(catalog, group, downloaded, queued, selected) {
        downloadVoiceChoices(catalog, group, downloaded, queued, quality = selected)
    }
    if (initial.isEmpty()) {
        ShelfDialog(uiText(R.string.client_download_title), onDismiss) {
            Text(uiText(R.string.client_download_empty))
        }
        return
    }
    val online = remember(catalog) { catalog.map(VideoVariant::withoutLocalPlayback) }
    val state = remember(animeId, group, online) { DownloadPlanDialogMutableState(initial.first(), selected) }
    val quality = state.selectedQuality
    val voices = if (state.onlyMissing && quality == selected) initial else remember(
        catalog, group, downloaded, queued, state.onlyMissing, quality,
    ) {
        downloadVoiceChoices(catalog, group, downloaded, queued, state.onlyMissing, quality)
    }
    val source = voices.first { it.key == state.selectedVoiceKey }
    val grid = remember(source, state.picked, state.episodeRange) { state.grid(source) }
    val variants = remember(grid) { source.selectedVariants(grid.checked) }
    val probe = remember(grid, state.step) {
        when {
            variants.isNotEmpty() -> variants
            state.step != DownloadPlanStep.Quality -> emptyList()
            source.available.isNotEmpty() -> source.selectedVariants(source.available)
            else -> source.variants
        }
    }
    val sample = rememberDownloadQualities(source.key, probe, state.probeRevision, onResolveSampledQualities)
    val retryAt = (sample?.error as? DownloadSourceCoolingDown)?.retryAtMs ?: 0L
    val error = when {
        sample?.error == null -> null
        retryAt > 0L -> uiText(R.string.ui_download_source_cooldown,
            ((retryAt - System.currentTimeMillis()).coerceAtLeast(0L) + 59_999L) / 60_000L)
        else -> uiText(R.string.ui_some_sources_did_not_respond)
    }
    val options = sample?.options.orEmpty()
    val request = if (variants.isNotEmpty() && quality in options) {
        DownloadPlanBuildRequest(animeId, animeTitle, variants, quality, source.key, state.onlyMissing)
    } else null
    val result = rememberDownloadPlan(request)
    val presentation = DownloadPlanDialogUiState(
        step = state.step,
        voices = voices,
        episodeRange = state.episodeRange,
        onlyMissing = state.onlyMissing,
        selectedQuality = quality,
        qualityOptions = options,
        qualityError = error,
        retryAtMs = retryAt,
        planResult = result,
        grid = grid,
    )
    DownloadPlanDialogContent(presentation, DownloadPlanDialogUiActions(
        onDismiss = onDismiss,
        onStepChange = { state.step = it },
        retry = { state.probeRevision++ },
        onOnlyMissingToggle = { state.onlyMissing = !state.onlyMissing },
        onVoiceSelected = state::selectVoice,
        onQualitySelected = state::selectQuality,
        onRangeChange = state::enterRange,
        onEpisodesSelected = state::selectEpisodes,
        onConfirm = { if (presentation.canSubmit && result != null) onConfirm(result.plan) },
    ))
}
