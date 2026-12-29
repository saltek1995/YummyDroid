package me.yummydroid.app.ui

import me.yummydroid.app.data.SimilarTitlesResult
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AppRoute
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.hideAppSystemBars
import me.yummydroid.app.withReadyCardMarks
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class DetailsFrameSampleTest {
    // -e detailsTransitions true measures the app's retained catalog and exit fade.
    // Keep the isolated scroll/teardown run available for comparisons with older APKs.
    private val transitions = InstrumentationRegistry.getArguments().getString("detailsTransitions") == "true"
    // Some TV firmwares never deliver completed frames to FrameMetrics. Measure UI
    // callbacks separately on those devices, without treating them as presented frames.
    private val probePulses = InstrumentationRegistry.getArguments().getString("detailsUiPulses") == "true"
    private val probeMemory = InstrumentationRegistry.getArguments().getString("detailsMemorySample") == "true"

    // Detailed snapshots perturb frame timing, so collect them only when requested
    // and never during the five measured visits. Keep units consistent with getPss.
    private fun recordMemory(phase: String) {
        if (!probeMemory) return
        val stats = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val runtime = Runtime.getRuntime()
        val counters = listOf("java-heap", "native-heap", "code", "stack", "graphics", "private-other", "system")
            .joinToString(" ") { key -> "${key.replace("-", "_")}=${stats.getMemoryStat("summary.$key")}" }
        Log.i(
            "DetailsMemorySample",
            "phase=$phase pss=${stats.totalPss} $counters usedJava=${(runtime.totalMemory() - runtime.freeMemory()) / 1024} " +
                "usedNative=${Debug.getNativeHeapAllocatedSize() / 1024}",
        )
    }

    @Test fun openScrollAndReturn() {
        // Use the display's frame clock. A Compose test clock can run many scroll steps in one draw.
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var window: Window
            var screen by mutableStateOf<DetailsScreenUiState?>(null)
            recordMemory("activity")
            scenario.onActivity { activity ->
                window = activity.window
                val (card, state) = fixture(activity.packageName)
                recordMemory("fixture")
                if (transitions) {
                    window.hideAppSystemBars()
                    val home = state.copy(
                        featured = LoadState.Ready(List(24) { index ->
                            if (index == 0) card else card.copy(id = index + 1L, title = "Fixture ${index + 1}")
                        }),
                        featuredPaging = PagingUiState(canLoadMore = false),
                        schedule = LoadState.Ready(emptyList()),
                        offlineEntries = LoadState.Ready(emptyList()),
                        cardAnimeMarksReady = true,
                    ).withReadyCardMarks()
                    check(home.featured is LoadState.Ready && home.details is LoadState.Ready)
                    val details = home.copy(route = AppRoute.Details(card.id))
                    val actions = noOpActions()
                    activity.setContent {
                        YummyDroidTheme {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = MaterialTheme.colorScheme.background,
                                contentColor = MaterialTheme.colorScheme.onBackground,
                            ) {
                                YummyDroidApp(if (screen == null) home else details, false, false, 0, actions)
                            }
                        }
                    }
                    return@onActivity
                }
                val client = OkHttpClient.Builder().addInterceptor { error("Offline fixture") }.build()
                recordMemory("client")
                val repository = YummyAnimeRepository(api = YummyAnimeApi(client))
                recordMemory("repository")
                val community = CommunityContext(repository, state.auth.profile) { _, _ -> }
                activity.setContent {
                    CompositionLocalProvider(
                        LocalCommunity provides community,
                        LocalImageNetworkAllowed provides false,
                        LocalAppNavigationController provides remember { AppNavigationController() },
                    ) {
                        ShelfTheme {
                            val current = screen
                            if (current == null) {
                                Box(Modifier.width(136.dp)) {
                                    AdaptiveAnimeCard(card, card.meta, null, focused = false, expanded = false)
                                }
                            } else {
                                DetailsScreenModern(
                                    state, current, interactive = true, activeFocusRequestNonce = 0L,
                                    onRefresh = {}, onOpenAnime = {}, onOpenLogin = {},
                                    onTitleCatalog = { _, _ -> },
                                    onSelectVideoGroup = {}, onPlayVideo = {}, onPlayVideoAt = { _, _ -> },
                                    onSelectAnimeListMark = {},
                                    onToggleFavorite = {}, onSetAnimeRating = {}, onAddAnimeComment = {},
                                    onToggleVideoSubscription = {},
                                    onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
                                    onDownloadAllVideos = {}, onResetAnimeWatchProgress = {},
                                    onRegisterModalInputActionHandler = {},
                                )
                            }
                        }
                    }
                }
            }
            runBlocking(AndroidUiDispatcher.Main) {
                withTimeout(60_000L) { sample(window) { screen = it } }
            }
        }
    }

    private data class Frame(
        val vsync: Long, val duration: Long, val late: Boolean,
        val measure: Long, val draw: Long, val sync: Long, val command: Long, val gpu: Long,
        val delay: Long, val animation: Long, val input: Long, val vsyncLag: Long, val budget: Long,
    )

    private suspend fun sample(window: Window, show: (DetailsScreenUiState?) -> Unit) {
        // The listener may run several frames late. Attribute work by vsync, never by
        // the UI state at callback time. API 24/25 only report the aggregate.
        val phases = mutableListOf<Pair<Long, String>>()
        var lastPulse = 0L
        val pulses = ArrayList<Long>(if (probePulses) 400 else 0)
        suspend fun pulse() = withFrameNanos { time ->
            if (probePulses) pulses.add(time)
            time
        }
        suspend fun settle() = repeat(6) { lastPulse = pulse() }
        suspend fun settleTransition(durationMs: Int) {
            // Count time from first composition. Leave extra frames for disposal and
            // for metrics delivery, including on high-refresh screens.
            val start = pulse()
            do {
                lastPulse = pulse()
            } while (lastPulse - start < durationMs * 1_000_000L)
            settle()
        }
        // In the full app the layer host creates its own UI state. Only signal a route change here.
        val detailRoute = if (transitions) DetailsScreenUiState() else null
        suspend fun visit() {
            if (transitions) {
                phases.add(lastPulse + 1 to "reveal")
                show(null)
                settleTransition(YUMMY_FADE_OUT_MS)
                phases.add(lastPulse + 1 to "enter")
                show(detailRoute)
                settleTransition(YUMMY_FADE_IN_MS)
                return
            }
            phases.add(lastPulse + 1 to "return")
            show(null)
            settle()
            val details = DetailsScreenUiState()
            phases.add(lastPulse + 1 to "open")
            show(details)
            settle()
            val scroll = details.scrollState
            val distance = scroll.maxValue
            check(distance in 24 until Int.MAX_VALUE) { "Expected scrollable phone details, max=$distance" }
            // Fixed steps also work when the device has disabled animations.
            for (step in 1..48) {
                val pulse = pulse()
                if (step == 1) phases.add(pulse to "scroll")
                scroll.scrollTo(distance * minOf(step, 48 - step) / 24)
            }
            settle()
        }

        if (probeMemory) {
            settle()
            withContext(Dispatchers.IO) { recordMemory("catalog") }
        }
        repeat(2) { visit() }
        if (probeMemory) withContext(Dispatchers.IO) { recordMemory("warm") }
        val refreshHz = checkNotNull(window.decorView.display).refreshRate
        val periodNs = (1_000_000_000.0 / refreshHz).toLong()
        val durations = ArrayList<Long>(350)
        val frames = ArrayList<Frame>(350)
        var jank = 0
        var dropped = 0
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
            dropped += lost
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            // TCL can return Long.MAX_VALUE minus the frame timestamp for unfinished GPU work.
            if (duration in 1 until Long.MAX_VALUE / 2) {
                val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 0L
                val late = duration > (deadline.takeIf { it in 1 until Long.MAX_VALUE / 2 } ?: periodNs)
                if (late) jank++
                if (Build.VERSION.SDK_INT >= 26) {
                    frames.add(Frame(
                        metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP), duration, late,
                        metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION), metrics.getMetric(FrameMetrics.DRAW_DURATION),
                        metrics.getMetric(FrameMetrics.SYNC_DURATION), metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),
                        if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.GPU_DURATION) else -1L,
                        metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION),
                        metrics.getMetric(FrameMetrics.ANIMATION_DURATION),
                        metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION),
                        metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP) -
                            metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                        deadline.takeIf { it in 1 until Long.MAX_VALUE / 2 } ?: periodNs,
                    ))
                }
                durations.add(duration)
            }
        }
        // Both snapshots are taken at the top of the same detail screen, outside frame collection.
        val before = withContext(Dispatchers.IO) { Debug.getPss() }
        phases.clear()
        pulses.clear()
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        try {
            repeat(5) { visit() }
        } finally {
            window.removeOnFrameMetricsAvailableListener(listener)
        }
        val after = withContext(Dispatchers.IO) { Debug.getPss() }
        if (probeMemory) withContext(Dispatchers.IO) { recordMemory("after") }
        if (probePulses) {
            check(pulses.size > 1)
            val gaps = pulses.zipWithNext { start, end ->
                phases.lastOrNull { it.first <= start }?.second to end - start
            }
            for (name in phases.map { it.second }.distinct()) {
                val samples = gaps.filter { it.first == name }.map { it.second }.sorted()
                check(samples.isNotEmpty()) { "Missing UI callbacks for $name" }
                val long = samples.count { it > periodNs * 3 / 2 }
                val missed = samples.sumOf { ((it + periodNs / 2) / periodNs - 1).coerceAtLeast(0) }
                Log.i(
                    "DetailsUiPulse",
                    "phase=$name intervals=${samples.size} overBudget=$long skipped=$missed " +
                        "p95Ms=${samples[(samples.size * 95 - 1) / 100] / 1e6} maxMs=${samples.last() / 1e6} " +
                        "refreshHz=$refreshHz frameMetrics=${durations.size}",
                )
            }
            if (durations.isEmpty()) return
        }
        check(durations.isNotEmpty()) { "No hardware-rendered frames reported" }
        if (transitions && Build.VERSION.SDK_INT >= 26) {
            for ((index, phase) in phases.withIndex()) {
                val end = phases.getOrNull(index + 1)?.first ?: Long.MAX_VALUE
                check(frames.any { it.vsync in phase.first until end }) { "No frame for ${phase.second} at $index" }
            }
        }
        for ((phase, group) in frames.groupBy { frame -> phases.lastOrNull { it.first <= frame.vsync }?.second }) {
            if (phase == null) continue
            fun percentile(f: (Frame) -> Long, p: Int = 95) =
                group.map(f).sorted()[(group.size * p - 1) / 100] / 1_000_000.0
            Log.i(
                "DetailsFramePhase",
                "phase=$phase frames=${group.size} late=${group.count { it.late }} " +
                    "p50=${percentile(Frame::duration, 50)} p95=${percentile(Frame::duration)} " +
                    "measure=${percentile(Frame::measure)} draw=${percentile(Frame::draw)} " +
                    "sync=${percentile(Frame::sync)} command=${percentile(Frame::command)} gpu=${percentile(Frame::gpu)} " +
                    "delay=${percentile(Frame::delay)} animation=${percentile(Frame::animation)} input=${percentile(Frame::input)} " +
                    "vsyncLag=${percentile(Frame::vsyncLag)} budget=${percentile(Frame::budget)}",
            )
        }
        durations.sort()
        fun percentileMs(p: Int) = durations[(durations.size * p - 1) / 100] / 1_000_000.0
        Log.i(
            "DetailsFrameSample",
            "warmups=2 visits=5 transitions=$transitions refreshHz=$refreshHz frames=${durations.size} droppedCallbacks=$dropped " +
                "p50Ms=${percentileMs(50)} p95Ms=${percentileMs(95)} jankFrames=$jank " +
                "jankPct=${100.0 * jank / durations.size} pssBeforeKiB=$before pssAfterKiB=$after",
        )
    }

    private fun fixture(packageName: String): Pair<Anime, YummyDroidUiState> {
        fun art(id: Int) = "android.resource://$packageName/$id"
        val card = Anime(
            id = 1, title = "Beyond the Sky", description = "A team searches for a lost observatory. ".repeat(9),
            posterUrl = art(R.drawable.app_logo_foreground), animeUrl = "", year = 2025, rating = 8.5,
            views = 154000, status = "", type = "TV", genres = listOf("Adventure", "Drama"), blockedIn = emptyList(),
        )
        val details = AnimeDetails(
            id = card.id, title = card.title, otherTitles = listOf("По ту сторону неба"),
            description = card.description, posterUrl = card.posterUrl, backdropUrl = art(R.drawable.app_banner_full),
            year = card.year, rating = card.rating, views = card.views, status = card.status, type = card.type,
            minAge = "12+", genreTags = card.genres.map { FilterOption(it, it) }, genres = card.genres,
            episodeSummary = "24 / 24", episodeAired = 24, episodeCount = 24, nextEpisodeText = "",
            durationSeconds = 1440, ratingDetails = RatingDetails(), studios = listOf(FilterOption("Studio", "1")),
            creators = emptyList(), original = "", commentsCount = 0, listsCount = 5200,
            translations = emptyList(), relatedAnime = emptyList(), blockedIn = emptyList(),
            screenshots = listOf(art(R.drawable.app_banner_full), art(R.drawable.app_wordmark)),
        )
        val videos = (1..24).map { number ->
            VideoVariant(
                id = number.toLong(), animeId = card.id, player = "Fixture", dubbing = "Voice",
                episode = number.toString(), url = "file:///fixture/$number.mp4", index = number,
                durationSeconds = 1440, views = 0,
            )
        }
        val recommendations = (2L..9L).map { card.copy(id = it, title = "Fixture $it") }
        return card to YummyDroidUiState(
            details = LoadState.Ready(details), auth = AuthUiState(profile = UserProfile(1, "Local", "")),
            videos = LoadState.Ready(videos), selectedVideoGroup = videos.first().groupKey,
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(recommendations))),
        )
    }
}
