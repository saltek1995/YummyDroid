package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun YummyAnimeRepository.getHomeRecommendations(
    viewerId: Long?,
    similarTo: Long? = null,
    onPreview: ((List<Anime>) -> Unit)? = null,
): List<Anime> {
    val token = viewerId?.let {
        withContext(Dispatchers.IO) { authStorage?.tokenForProfile(it) ?: error("No active session for this profile") }
    }
    return api.getHomeRecommendations(token, similarTo, onPreview)
}
