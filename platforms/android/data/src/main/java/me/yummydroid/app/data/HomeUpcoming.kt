package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun YummyAnimeRepository.getUpcomingTitles(viewer: Long?): List<Anime> =
    getPersonalFeedPicks(viewer).upcoming

/** A temporary catalog selection must not overwrite the viewer's saved search or filters. */
suspend fun YummyAnimeRepository.getSiteCatalogPage(
    viewer: Long?, filters: BrowseFilters, offset: Int, limit: Int,
): List<Anime> = withContext(Dispatchers.IO) {
    val token = viewer?.let { authStorage?.tokenForProfile(it) ?: error("No active session for this profile") }
    api.featuredAnime(limit, offset, filters, token).take(limit)
}
