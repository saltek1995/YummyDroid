package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.awt.Desktop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.BloggerVideo
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.getAnimeBloggerVideos
import me.yummydroid.app.data.getBloggerVideos
import me.yummydroid.app.data.getBloggers
import me.yummydroid.app.data.setBloggerSubscription
import me.yummydroid.app.data.voteBloggerVideo

internal class DesktopBloggerSession(
    private val api: YummyAnimeApi,
    token: String?,
    private val viewerId: Long?,
    animeId: Long? = null,
    private val votes: DesktopVoteSession? = null,
) {
    private val session = token?.takeIf { it.isNotBlank() && viewerId != null && viewerId > 0 }
    val state = BloggerState(
        animeId = animeId,
        bloggers = { api.getBloggers(session, it) },
        authorVideos = { id, offset -> api.getBloggerVideos(id, offset, session) },
        animeVideos = { id, offset -> api.getAnimeBloggerVideos(id, offset, session) },
        subscribe = if (session == null) null else { id, subscribed ->
            withContext(Dispatchers.IO) { api.setBloggerSubscription(session, id, subscribed) }
        },
    )

    fun voting(video: BloggerVideo): ReadingVoting? {
        val token = session ?: return null
        if (votes != null) return votes.takeIf { it.owner == viewerId }?.readingVoting(video.voteTarget, video.votes)
        return ReadingVoting(
            choice = { video.votes?.vote },
            submit = { value -> withContext(Dispatchers.IO) { api.voteBloggerVideo(token, video.id, value) } },
        )
    }
}

@Composable
internal fun DesktopBloggerHost(
    api: YummyAnimeApi, token: String?, viewerId: Long?, animeId: Long?,
    visit: CatalogCommunitySession?, onDismiss: () -> Unit,
) {
    val votes = LocalDesktopVotes.current
    val session = remember(api, token, viewerId, animeId, votes) {
        DesktopBloggerSession(api, token, viewerId, animeId, votes)
    }
    BloggerScreen(
        visit?.bloggers { session.state } ?: session.state, onDismiss,
        open = { uri -> withContext(Dispatchers.IO) { Desktop.getDesktop().browse(uri) } },
        voting = { video, _ -> session.voting(video) },
    )
}
