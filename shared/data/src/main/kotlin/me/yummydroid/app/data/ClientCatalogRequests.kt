package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

// The cache and the network must use the same search text, scope and page window.
// A null query selects the catalog. An explicit search keeps the submitted text.
data class CatalogPageRequest(
    val query: String?,
    val filters: BrowseFilters,
    val offset: Int,
    val limit: Int,
    val includedIds: Set<Long>? = null,
) {
    companion object { const val DEFAULT_LIMIT = 36 }

    init {
        require(offset >= 0 && limit > 0)
    }

    suspend fun load(api: YummyAnimeApi, token: String?, cached: List<Anime>? = null): List<Anime> {
        // Omitting ids requests the whole catalog. An empty selection has no results.
        if (includedIds != null && includedIds.isEmpty()) return emptyList()
        val titles = cached ?: if (query == null) {
            api.featuredAnime(limit, offset, filters, token, includedIds.orEmpty())
        } else {
            api.search(query, limit, offset, filters, token, includedIds.orEmpty())
        }
        // A truncated or ignored ids parameter must not populate a personal or public library.
        if (includedIds != null && titles.any { it.id !in includedIds }) throw IOException("Unexpected library response.")
        return titles
    }
}

// Never include the credential in a generated string representation.
class ClientAuthSession(val token: String, val profile: UserProfile)

suspend fun YummyAnimeApi.authenticatedSession(token: String): ClientAuthSession {
    if (token.isBlank() || token.any { it !in '!'..'~' }) throw IOException("Could not sign in")
    return ClientAuthSession(token, accountProfile(token))
}

suspend fun YummyAnimeApi.signInWithPassword(
    login: String, password: String, captchaResponse: String? = null,
): ClientAuthSession {
    require(login.isNotBlank() && password.isNotBlank())
    return authenticatedSession(login(login.trim(), password, captchaResponse))
}

suspend fun YummyAnimeApi.accountProfile(token: String, expectedProfileId: Long? = null): UserProfile =
    when (val result = validateSession(token, expectedProfileId)) {
        is SessionValidation.Valid -> result.profile
        is SessionValidation.Invalid -> throw result.failure
        is SessionValidation.Uncertain -> throw result.failure
    }

suspend fun YummyAnimeApi.titleWithVideos(
    id: Long, token: String?,
): Pair<AnimeDetails, List<VideoVariant>> {
    val result = getAnimeWithVideos(id, token)
    if (result.first.id != id || result.first.title.isBlank()) throw IOException("Unexpected title response.")
    return result
}

suspend fun YummyAnimeApi.accountMarks(userId: Long, token: String): Map<Long, UserAnimeMark> {
    require(userId > 0 && token.isNotBlank())
    return getUserAnimeMarks(userId, token)
}

/** Rebuild the viewer's order across bounded requests, skipping titles unavailable on the site. */
suspend fun YummyAnimeApi.libraryTitlesById(ids: Collection<Long>, token: String?): List<Anime> =
    ids.chunked(100).flatMap { batch ->
        val page = CatalogPageRequest(null, BrowseFilters(), 0, batch.size, batch.toSet()).load(this, token)
        val byId = page.associateBy { it.id }
        batch.mapNotNull(byId::get)
    }

data class UserMarkFilterIds(
    val includedIds: Set<Long>?,
    val excludedIds: Set<Long>,
)

suspend fun YummyAnimeApi.resolveUserMarkAnimeIds(
    filters: BrowseFilters,
    token: String?,
    userId: Long?,
): UserMarkFilterIds? {
    if (!filters.dependsOnUserMarks) return null
    if (userId == null) return UserMarkFilterIds(emptySet(), emptySet())
    val authToken = token?.takeIf { it.isNotBlank() }
        ?: return UserMarkFilterIds(emptySet(), emptySet())
    val selectedMarkIds = filters.userMarks.mapNotNull { it.toIntOrNull() }.toSet()
    val excludedMarkIds = filters.excludedUserMarks.mapNotNull { it.toIntOrNull() }.toSet()

    suspend fun resolve(markIds: Set<Int>): Set<Long> = buildSet {
        markIds.filterNot { it == FAVORITES_FILTER_ID }
            .forEach { listId -> addAll(getUserListAnimeIds(userId, listId, authToken)) }

        if (FAVORITES_FILTER_ID in markIds) {
            addAll(getUserFavoriteAnimeIds(userId, authToken))
        }
    }

    val includedIds = if (selectedMarkIds.isNotEmpty()) resolve(selectedMarkIds) else null
    val excludedIds = if (excludedMarkIds.isNotEmpty()) resolve(excludedMarkIds) else emptySet()
    return UserMarkFilterIds(
        includedIds = includedIds,
        excludedIds = excludedIds,
    )
}

suspend fun YummyAnimeApi.viewerCatalogPage(
    first: CatalogPageRequest,
    token: String?,
    owner: Long?,
    restrictToMarks: Boolean = false,
    readCache: (CatalogPageRequest) -> List<Anime>? = { null },
    saveCache: (CatalogPageRequest, List<Anime>) -> Unit = { _, _ -> },
): RepositoryContent<List<Anime>> {
    val scope = viewerCatalogScope(first, token, owner, restrictToMarks)
    if (scope.included?.isEmpty() == true) {
        return RepositoryContent(emptyList(), page = AnimePageCursor(0, false), libraryMarks = scope.index)
    }
    var page = first.copy(includedIds = scope.included)
    while (true) {
        currentCoroutineContext().ensureActive()
        val cached = readCache(page)
        val raw = page.load(this, token, cached)
        if (cached == null) saveCache(page, raw)

        val cursor = scope.cursor(page, raw)
        val visible = raw.filterNot { it.id in scope.excluded }
        if (visible.isNotEmpty() || !cursor.canLoadMore) {
            return RepositoryContent(visible, page = cursor, libraryMarks = scope.index)
        }
        // A wholly excluded page must not leave the UI with no item from which to request the next page.
        page = page.copy(offset = cursor.nextOffset)
    }
}

private class ViewerCatalogScope(
    val included: Set<Long>?,
    val excluded: Set<Long>,
    val index: Map<Long, UserAnimeMark>? = null,
) {
    private val consumedIds = mutableSetOf<Long>()

    fun cursor(page: CatalogPageRequest, raw: List<Anime>): AnimePageCursor {
        val nextOffset = (page.offset.toLong() + raw.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val madeProgress = consumedIds.addAll(raw.map { it.id })
        val canLoadMore = raw.size >= page.limit && nextOffset > page.offset && madeProgress &&
            (index == null || nextOffset < index.size)
        return AnimePageCursor(nextOffset, canLoadMore)
    }
}

private val CatalogPageRequest.coversAllLists: Boolean
    get() = filters.userMarks == userMarkFilterOptions.mapTo(mutableSetOf()) { it.value } &&
        filters.excludedUserMarks.isEmpty() && includedIds == null

private suspend fun YummyAnimeApi.viewerCatalogScope(
    first: CatalogPageRequest, token: String?, owner: Long?, restrictToMarks: Boolean,
): ViewerCatalogScope {
    // A single account index covers every list and carries both the list and the heart.
    val needsAllMarks = restrictToMarks && first.coversAllLists
    if (needsAllMarks && owner != null && !token.isNullOrBlank()) {
        val index = accountMarks(owner, token)
        return ViewerCatalogScope(index.keys, emptySet(), index)
    }
    val marks = resolveUserMarkAnimeIds(first.filters, token, owner)
    val selected = if (restrictToMarks) marks?.includedIds.orEmpty() else marks?.includedIds
    val included = when {
        first.includedIds == null -> selected
        selected == null -> first.includedIds
        else -> first.includedIds.intersect(selected)
    }
    return ViewerCatalogScope(included, marks?.excludedIds.orEmpty())
}

data class ViewerHistoryFilter(
    val ids: Set<Long>,
    val query: String,
    val filters: BrowseFilters,
    val connected: Boolean,
)

suspend fun YummyAnimeApi.filterViewerHistory(
    request: ViewerHistoryFilter,
    token: String?,
    owner: Long?,
    saved: suspend () -> List<OfflineAnimeEntry>,
): List<Anime> {
    val (ids, query, filters, connected) = request
    if (ids.isEmpty()) return emptyList()
    if (filters.offlineOnly || !connected) {
        val entries = saved()
        return withContext(Dispatchers.Default) {
            entries.filter { it.anime.id in ids }.filteredOfflineAnime(query, filters)
        }
    }
    return withContext(Dispatchers.IO) {
        val marks = resolveUserMarkAnimeIds(filters, token, owner)
        val included = ids.intersect(marks?.includedIds ?: ids) - marks?.excludedIds.orEmpty()
        searchHistory(query, filters, token, included)
    }
}
