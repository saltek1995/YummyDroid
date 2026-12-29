package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import kotlin.random.Random
import me.yummydroid.app.data.AnimeDetails

@Composable
internal fun rememberDetailsBackdrop(details: AnimeDetails, enabled: Boolean): String? {
    if (!enabled) return null
    // Store only the roll, so rotation and a new layout keep the same frame.
    val seed = rememberSaveable(details.id) { Random.nextLong() }
    return remember(seed, details.screenshots, details.posterUrl, details.backdropUrl) {
        selectDetailsBackdrop(details.screenshots, details.posterUrl, details.backdropUrl, Random(seed))
    }
}

internal fun selectDetailsBackdrop(
    screenshots: List<String>,
    posterUrl: String,
    backdropUrl: String?,
    random: Random = Random.Default,
): String? {
    val poster = posterUrl.trim()
    fun usable(url: String) = url.isNotEmpty() && url != poster
    val frames = screenshots.map { it.trim() }.filter(::usable).distinct()
    return frames.randomOrNull(random) ?: backdropUrl?.trim()?.takeIf(::usable)
}
