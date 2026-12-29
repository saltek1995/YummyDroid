package me.yummydroid.app.data

import java.util.Locale

/** Search suggestions and filters are private to both the viewer and the active list. */
abstract class ClientSearchPreferences {
    protected abstract fun readString(key: String): String?
    protected abstract fun writeString(key: String, value: String?)

    // The original unscoped catalog key belongs to the guest. Profiles never fall back to it.
    private fun key(profileId: Long?, catalog: Boolean, name: String): String = buildString {
        if (profileId != null) append("profile_${profileId}_")
        if (!catalog) append("watch_")
        append(name)
    }

    fun read(profileId: Long? = null, catalog: Boolean = true): List<String> =
        readString(key(profileId, catalog, "history"))?.decodeAppJsonOrNull<List<String>>()
            .orEmpty()
            .asSequence()
            .map { it.normalizedSearchQuery() }
            .filter { it.isNotEmpty() && (!catalog || isValidCatalogQuery(it)) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(MAX_HISTORY_ENTRIES)
            .toList()

    fun add(query: String, index: Int = 0, profileId: Long? = null, catalog: Boolean = true): List<String> =
        edit(query, profileId, catalog, restoreAt = index)

    fun remove(query: String, profileId: Long? = null, catalog: Boolean = true): List<String> =
        edit(query, profileId, catalog, restoreAt = null)

    fun edit(query: String, profileId: Long?, catalog: Boolean, restoreAt: Int?): List<String> {
        val current = read(profileId, catalog)
        val updated = current.editedSearchHistory(query, catalog, restoreAt)
        if (updated != current) writeString(key(profileId, catalog, "history"), updated.encodeAppJson())
        return updated
    }

    fun readFilters(profileId: Long?, catalog: Boolean = true): BrowseFilters {
        val filters = readString(key(profileId, catalog, "filters"))?.decodeAppJsonOrNull<BrowseFilters>()
            ?: return BrowseFilters()
        return if (catalog) filters.normalizedForCatalog() else filters
    }

    // Guest catalog filters live in AppSettings and may contain marks from older app versions.
    fun restoreCatalogFilters(profileId: Long?, guestFilters: BrowseFilters): BrowseFilters =
        if (profileId != null) readFilters(profileId)
        else guestFilters.normalizedForCatalog().copy(userMarks = emptySet(), excludedUserMarks = emptySet())

    fun saveFilters(profileId: Long?, filters: BrowseFilters, catalog: Boolean = true) {
        val value = if (catalog) filters.normalizedForCatalog() else filters
        writeString(key(profileId, catalog, "filters"), value.takeUnless { it == BrowseFilters() }?.encodeAppJson())
    }
}

/** The visible list can apply the same edit before the persisted list has finished loading. */
fun List<String>.editedSearchHistory(query: String, catalog: Boolean, restoreAt: Int?): List<String> {
    val normalized = query.normalizedSearchQuery()
    if (normalized.isEmpty() || catalog && !isValidCatalogQuery(normalized)) return this
    val entries = filterNot { it.equals(normalized, ignoreCase = true) }.toMutableList()
    if (restoreAt != null) entries.add(restoreAt.coerceIn(0, entries.size), normalized)
    return entries.take(MAX_HISTORY_ENTRIES)
}

private const val MAX_HISTORY_ENTRIES = 8
private val whitespace = Regex("\\s+")

private fun String.normalizedSearchQuery(): String =
    trim().split(whitespace).filter { it.isNotBlank() }.joinToString(" ")
