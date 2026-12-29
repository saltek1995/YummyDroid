package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Read-only access to the lists exposed by a public profile. The owner is the
// subject of the request, never the identity used to authenticate it.
class PublicTitleLists(
    private val api: YummyAnimeApi,
    private val session: Any?,
    private val credential: () -> String?,
) {
    constructor(api: YummyAnimeApi, token: String?) : this(api, token, { token })

    fun sameSession(other: PublicTitleLists): Boolean = api === other.api && session == other.session

    private suspend fun <T> read(request: suspend (String?) -> T): T = withContext(Dispatchers.IO) {
        val token = credential()
        val result = request(token)
        check(credential() == token) { "Profile session changed" }
        result
    }

    suspend fun marks(owner: Long): Map<Long, UserAnimeMark> {
        require(owner > 0)
        return read { api.getUserAnimeMarks(owner, it.orEmpty()) }
    }

    suspend fun titles(ids: List<Long>): List<Anime> = read { api.libraryTitlesById(ids, it) }
}
