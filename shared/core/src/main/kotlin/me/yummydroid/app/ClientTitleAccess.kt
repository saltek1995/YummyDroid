package me.yummydroid.app

import me.yummydroid.app.data.AnimeDetails

/** A local visit follows the canonical title into the player without changing the viewer's context. */
data class TitleAccess(val offlineOnly: Boolean, val localTitleId: Long?)

fun ContentContext.titleAccess(
    animeId: Long,
    offlineContent: Boolean,
    savedTitleId: Long? = null,
): TitleAccess {
    val localVisit = savedTitleId == animeId || (offlineContent && !offline)
    return TitleAccess(offlineOnly = offline || localVisit, localTitleId = animeId.takeIf { localVisit })
}

fun AnimeDetails.localTitleMetadata(): AnimeDetails {
    fun local(url: String) = url.startsWith("file:", ignoreCase = true) || url.startsWith("content:", ignoreCase = true)
    return copy(
        posterUrl = posterUrl.takeIf(::local).orEmpty(), backdropUrl = backdropUrl?.takeIf(::local),
        screenshots = screenshots.filter(::local), screenshotFallbacks = emptyMap(), relatedAnime = emptyList(),
    )
}
