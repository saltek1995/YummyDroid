package me.yummydroid.app.data

class PersonalFeedSource(
    val viewer: Long?,
    private val api: YummyAnimeApi,
    private val tokenForProfile: (Long) -> String?,
    val schedule: suspend () -> List<ScheduleAnime> = { api.getSchedule() },
    private val cachedPage: (suspend (CatalogPageRequest, Long?) -> List<Anime>)? = null,
) {
    private fun token() = viewer?.let {
        tokenForProfile(it)?.takeIf(String::isNotBlank) ?: error("No active session for this profile")
    }

    suspend fun picks(): PersonalFeedPicks {
        val credential = token()
        return api.getPersonalFeedPicks(credential).also { check(token() == credential) }
    }

    suspend fun collections(limit: Int) = api.getCollections(limit = limit).filter { it.isPublic != false }

    suspend fun titles(filters: BrowseFilters, limit: Int): List<Anime> {
        val owner = if (filters.userMarks.isEmpty()) null else checkNotNull(viewer)
        val request = CatalogPageRequest(null, filters, offset = 0, limit = limit)
        val credential = token()
        val titles = if (cachedPage != null) {
            cachedPage.invoke(request, owner)
        } else {
            // An empty set of marks is an empty library, never an unfiltered catalog.
            val ids = owner?.let { api.accountMarks(it, checkNotNull(credential)).keys }
            request.copy(includedIds = ids).load(api, credential)
        }
        check(token() == credential)
        return titles
    }
}
