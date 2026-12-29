package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The host supplies its session and brackets the batch with viewer cache invalidation. */
class LibraryTransferClient(
    private val api: YummyAnimeApi,
    private val tokenForProfile: (Long) -> String?,
    private val mutate: suspend (Long, suspend (String) -> Int) -> Int,
) {
    private suspend fun checkOwner(profileId: Long, token: String) {
        currentCoroutineContext().ensureActive()
        check(tokenForProfile(profileId) == token)
    }

    suspend fun isLibraryOwner(profileId: Long): Boolean =
        withContext(Dispatchers.IO) { tokenForProfile(profileId) != null }

    suspend fun libraryForExport(profileId: Long, format: LibraryFormat): List<LibraryEntry> =
        withContext(Dispatchers.IO) {
            val token = checkNotNull(tokenForProfile(profileId))
            val entries = api.libraryForExport(profileId, format, token)
            checkOwner(profileId, token)
            entries
        }

    suspend fun findLibraryEntries(
        profileId: Long,
        format: LibraryFormat,
        externalIds: Set<Long>,
    ): List<LibraryEntry> = withContext(Dispatchers.IO) {
        val token = checkNotNull(tokenForProfile(profileId))
        api.findLibraryEntries(format, externalIds, token) { checkOwner(profileId, token) }
    }

    suspend fun applyLibraryChanges(
        profileId: Long,
        changes: List<LibraryChange>,
        beforeWrite: suspend () -> Unit = {},
        shouldStop: () -> Boolean = { false },
        onChanged: suspend (Long, UserAnimeMark) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        mutate(profileId) { token ->
            var stale = 0
            for ((entry, requested) in changes) {
                if (shouldStop()) break
                api.editMark {
                    checkOwner(profileId, token)
                    val current = getAnimeMark(entry.animeId, token)
                    if (current.list != entry.status) {
                        stale++
                        return@editMark
                    }
                    beforeWrite()
                    checkOwner(profileId, token)
                    if (shouldStop()) return@editMark
                    val saved = try {
                        setAnimeListMark(entry.animeId, requested, token)
                    } catch (_: CommittedMutationRefreshException) {
                        // The site committed the PUT. Never resend it after a failed follow-up GET.
                        current.copy(list = requested)
                    }
                    checkOwner(profileId, token)
                    check(saved.list == requested)
                    onChanged(entry.animeId, saved)
                }
            }
            stale
        }
    }
}
