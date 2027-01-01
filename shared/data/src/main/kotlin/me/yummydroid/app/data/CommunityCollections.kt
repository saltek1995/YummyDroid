package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Incomplete credentials can read public collections only. Never log the token through a data-class dump. */
class CollectionAccess(viewerId: Long?, token: String?) {
    val viewerId = viewerId?.takeIf { it > 0 && !token.isNullOrBlank() }
    val token = token?.takeIf { this.viewerId != null }
}

data class CollectionEntry(val id: Long, val title: String)

data class CollectionDraft(
    val title: String = "",
    val description: String = "",
    val isPublic: Boolean? = false,
    val language: ContentLanguage?,
    val entries: List<CollectionEntry> = emptyList(),
    val unknownLanguage: String? = null,
) {
    fun withEntry(entry: CollectionEntry): CollectionDraft =
        if (entry.id <= 0 || entries.any { it.id == entry.id }) this else copy(entries = entries + entry)

    fun withoutEntry(id: Long): CollectionDraft = copy(entries = entries.filterNot { it.id == id })

    fun canSaveOver(original: CollectionDraft?): Boolean =
        title.isNotBlank() && (original == null || changesFrom(original).isNotEmpty())

    /** Apply local edits over fresh data. Replacing a conflicting field requires an explicit user choice. */
    fun rebase(
        original: CollectionDraft,
        latest: CollectionDraft,
        keepLocalConflicts: Boolean = false,
    ): CollectionDraft? {
        // A field already saved with the same value no longer needs a local edit.
        val changes = patch(original).keys.intersect(patch(latest).keys)
        if (!keepLocalConflicts && original.conflictsWith(latest, changes)) return null
        return applyChangesTo(latest, changes)
    }

    private fun applyChangesTo(latest: CollectionDraft, changes: Set<String>): CollectionDraft =
        latest.copy(
            title = if ("title" in changes) title else latest.title,
            description = if ("description" in changes) description else latest.description,
            isPublic = if ("public" in changes) isPublic else latest.isPublic,
            language = if ("language" in changes) language else latest.language,
            unknownLanguage = if ("language" in changes) null else latest.unknownLanguage,
            entries = if ("anime_ids" in changes) entries else latest.entries,
        )

    private val languageCode: String? get() = language?.apiCode ?: unknownLanguage

    internal fun conflictsWith(latest: CollectionDraft, changes: Set<String>): Boolean = changes.any { field ->
        when (field) {
            "title" -> title.trim() != latest.title.trim()
            "description" -> description != latest.description
            "public" -> isPublic != latest.isPublic
            "language" -> languageCode != latest.languageCode
            "anime_ids" -> entries.map(CollectionEntry::id) != latest.entries.map(CollectionEntry::id)
            else -> false
        }
    }

    internal fun changesFrom(original: CollectionDraft?): JsonObject {
        require(title.isNotBlank())
        val ids = entries.map(CollectionEntry::id)
        require(ids.all { it > 0 } && ids.distinct().size == ids.size)
        return patch(original, ids)
    }

    private fun patch(original: CollectionDraft?, ids: List<Long> = entries.map(CollectionEntry::id)): JsonObject {
        return buildJsonObject {
            if (title.trim() != original?.title?.trim()) put("title", title.trim())
            if (description != original?.description) put("description", description)
            if (isPublic != null && isPublic != original?.isPublic) put("public", isPublic)
            if (language != null && language != original?.language) put("language", language.apiCode)
            if (ids != original?.entries?.map(CollectionEntry::id)) {
                putJsonArray("anime_ids") { ids.forEach { add(JsonPrimitive(it)) } }
            }
        }
    }
}

class CollectionConflictException(val latest: ViewedCollection) : IllegalStateException("Collection has changed")

data class ViewedCollection(
    val summary: AnimeCollectionSummary,
    val viewerId: Long? = null,
    val vote: Int = 0,
    val editable: CollectionDraft? = null,
) {
    val voteRevision = nextVoteRevision()

    fun canEdit(profileId: Long?): Boolean =
        profileId != null && profileId > 0 && profileId == viewerId && profileId == summary.ownerId &&
            summary.id > 0 && editable != null && editable.entries.size == summary.animeCount

    fun nextVote(action: Int): Int {
        require(action == 1 || action == -1)
        return if (vote == action) 0 else action
    }
}

suspend fun YummyAnimeApi.ownerCollections(
    ownerId: Long,
    viewerId: Long?,
    token: String?,
    page: PageWindow,
): RepositoryContent<List<AnimeCollectionSummary>> = withContext(Dispatchers.IO) {
    val (offset, limit) = page
    require(ownerId > 0 && offset in 0..100_000_000 && limit in 1..100)
    val authenticated = viewerId == ownerId
    require(!authenticated || !token.isNullOrBlank())
    val result = transport.get<List<CollectionDto>>(
        path = "/collection",
        params = listOf("owner_id" to ownerId.toString(), "offset" to offset.toString(), "limit" to limit.toString()),
        authToken = if (authenticated) token else null,
    )
    val visible = result.filter { it.owner?.id == ownerId && (authenticated || it.isPublic != false) }
        .map { it.toAnimeCollectionSummary() }
    // Filtering a private or unrelated row must not shorten the server page.
    RepositoryContent(visible, page = AnimePageCursor(offset + result.size, result.size >= limit))
}

suspend fun YummyAnimeApi.readCollection(
    id: Long,
    viewerId: Long?,
    token: String?,
): ViewedCollection = withContext(Dispatchers.IO) {
    require(id > 0 && (viewerId == null || (viewerId > 0 && !token.isNullOrBlank())))
    val dto = getCollectionDto(id, if (viewerId != null) token else null)
    dto.viewedBy(id, viewerId)
}

private fun CollectionDto.viewedBy(requestedId: Long, viewerId: Long?): ViewedCollection {
    val isOwner = viewerId != null && viewerId == owner?.id
    check(id == requestedId && (isOwner || isPublic != false))
    val summary = toAnimeCollectionSummary()
    if (viewerId == null) return ViewedCollection(summary)
    val draft = if (isOwner) toDraft(summary) else null
    return ViewedCollection(summary, viewerId, likes?.vote ?: 0, draft)
}

private fun CollectionDto.toDraft(summary: AnimeCollectionSummary): CollectionDraft? {
    val entries = summary.animes.filter { it.id > 0 }.distinctBy(Anime::id).map { CollectionEntry(it.id, it.title) }
    // Saving anime_ids replaces the entire list. A truncated page must never become an editable draft.
    if (!entriesComplete || entries.size != summary.animeCount) return null
    val recognizedLanguage = ContentLanguage.entries.find { it.apiCode == language }
    return CollectionDraft(
        title = title,
        // Preserve the author's formatting codes instead of the cleaned display text.
        description = description,
        isPublic = isPublic,
        language = recognizedLanguage,
        entries = entries,
        unknownLanguage = language.takeIf { recognizedLanguage == null && it.isNotBlank() },
    )
}

suspend fun YummyAnimeApi.writeCollection(
    viewerId: Long,
    token: String,
    original: ViewedCollection?,
    draft: CollectionDraft,
    checkSession: () -> Unit = {},
): Long = withContext(Dispatchers.IO) {
    require(viewerId > 0 && token.isNotBlank() && (original == null || original.canEdit(viewerId)))
    val body = draft.changesFrom(original?.editable)
    require(body.isNotEmpty())
    if (original == null) {
        currentCoroutineContext().ensureActive()
        checkSession()
        val created = transport.post<CreatedCollection, JsonObject>("/collection", body, token)
        check(created.id > 0)
        created.id
    } else {
        val id = original.summary.id
        // The service replaces anime_ids as a whole and has no revision parameter.
        // Compare only the fields in our patch to avoid overwriting a concurrent edit.
        val latest = readCollection(id, viewerId, token)
        currentCoroutineContext().ensureActive()
        checkSession()
        if (latest.editable == null || checkNotNull(original.editable).conflictsWith(latest.editable, body.keys)) {
            throw CollectionConflictException(latest)
        }
        check(transport.patch<Boolean, JsonObject>("/collection/$id", body, token))
        id
    }
}

suspend fun YummyAnimeApi.removeCollection(viewerId: Long, token: String, original: ViewedCollection) {
    require(token.isNotBlank() && original.canEdit(viewerId))
    check(transport.delete<Boolean>("/collection/${original.summary.id}", token))
}

suspend fun YummyAnimeApi.rateCollection(
    viewerId: Long,
    token: String,
    original: ViewedCollection,
    action: Int,
): ViewedCollection {
    require(token.isNotBlank())
    return original.submitVote(viewerId, action) { target, vote -> sendCommunityVote(token, target, vote) }
}

suspend fun ViewedCollection.submitVote(
    profileId: Long,
    action: Int,
    send: suspend (VoteTarget, Int) -> ReadingVotes?,
): ViewedCollection {
    require(profileId > 0 && profileId == viewerId && summary.id > 0)
    val vote = nextVote(action)
    val result = send(VoteTarget(VoteKind.Collection, summary.id), vote) ?: return this
    return copy(
        vote = vote,
        summary = summary.copy(likes = result.likes, dislikes = result.dislikes),
    )
}

@Serializable
private data class CreatedCollection(val id: Long)
