package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun YummyAnimeRepository.personalFeedSource(viewer: Long?) = PersonalFeedSource(
    viewer, api, tokenForProfile = { authStorage?.tokenForProfile(it) },
    schedule = ::getSchedule,
    cachedPage = { request, owner ->
        val page = if (owner == null) getFeatured(request.filters, request.offset, request.limit)
        else getLibraryPage(owner, request.filters, request.offset, request.limit)
        // A catalog fallback with ignored account filters can contain other people's downloads.
        check(!page.offlineFallback && OfflineFilterField.UserMarks !in page.unsupportedOfflineFilters)
        page.value
    },
)

suspend fun YummyAnimeRepository.getPersonalFeedPicks(viewer: Long?): PersonalFeedPicks =
    withContext(Dispatchers.IO) { personalFeedSource(viewer).picks() }
