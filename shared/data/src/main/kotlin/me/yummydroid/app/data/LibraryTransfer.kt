package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class LibraryFormat(internal val query: String) {
    MyAnimeList("mal_ids"),
    Shikimori("shikimori_ids"),
}

data class LibraryEntry(
    val animeId: Long,
    val externalId: Long?,
    val title: String,
    val status: UserAnimeListMark?,
)

data class LibraryChange(
    val entry: LibraryEntry,
    val requested: UserAnimeListMark,
)

@Serializable
private data class LibraryIdsDto(
    @SerialName("myanimelist_id") val mal: Long? = null,
    @SerialName("shikimori_id") val shikimori: Long? = null,
)

@Serializable
private data class LibraryEntryDto(
    @SerialName("anime_id") val id: Long,
    val title: String = "",
    @SerialName("remote_ids") val ids: LibraryIdsDto? = null,
    val user: AnimeUserDto? = null,
) {
    fun entry(format: LibraryFormat): LibraryEntry {
        val external = when (format) {
            LibraryFormat.MyAnimeList -> ids?.mal
            LibraryFormat.Shikimori -> ids?.shikimori
        }
        return LibraryEntry(
            id, external?.takeIf { it > 0 }, title.cleanApiText(),
            UserAnimeListMark.fromId(user?.list?.list?.id),
        )
    }
}

suspend fun YummyAnimeApi.libraryForExport(profileId: Long, format: LibraryFormat, token: String): List<LibraryEntry> =
    transport.get<List<LibraryEntryDto>>("/users/$profileId/lists", authToken = token).map { it.entry(format) }

private fun LibraryEntry.matchesBatch(batch: List<Long>): Boolean =
    animeId > 0 && externalId != null && externalId in batch

suspend fun YummyAnimeApi.findLibraryEntries(
    format: LibraryFormat,
    externalIds: Set<Long>,
    token: String,
    checkOwner: suspend () -> Unit,
): List<LibraryEntry> {
    val matches = mutableListOf<LibraryEntry>()
    for (batch in externalIds.chunked(50)) {
        var offset = 0
        val seen = mutableSetOf<Long>()
        do {
            checkOwner()
            // Like other catalog filters, ID arrays are repeated query parameters.
            val params = batch.map { format.query to it.toString() } +
                listOf("limit" to "100", "offset" to offset.toString())
            val rows = transport.get<List<LibraryEntryDto>>("/anime", params, token)
            val entries = rows.map { it.entry(format) }.filter { it.matchesBatch(batch) }
            matches += entries
            offset += rows.size
            // Never assume a partial or unfiltered response is a unique match.
            if (rows.size < 100) break
            check(seen.addAll(entries.map(LibraryEntry::animeId)))
        } while (true)
    }
    checkOwner()
    return matches
}
