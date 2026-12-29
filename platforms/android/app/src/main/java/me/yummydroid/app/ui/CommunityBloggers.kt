package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.R
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getAnimeBloggerVideos
import me.yummydroid.app.data.getBloggerVideos
import me.yummydroid.app.data.getBloggers
import me.yummydroid.app.data.setBloggerSubscription
import me.yummydroid.app.data.voteBloggerVideo

@Composable
internal fun CommunityBloggers(
    repository: YummyAnimeRepository,
    profileId: Long?,
    onDismiss: () -> Unit,
    session: CatalogCommunitySession? = null,
) = BloggerHost(repository, profileId, null, session, onDismiss)

@Composable
internal fun AnimeBloggerVideos(
    repository: YummyAnimeRepository,
    animeId: Long,
    profileId: Long?,
    onDismiss: () -> Unit,
    session: CatalogCommunitySession? = null,
) = BloggerHost(repository, profileId, animeId, session, onDismiss)

@Composable
private fun BloggerHost(
    repository: YummyAnimeRepository, profileId: Long?, animeId: Long?, session: CatalogCommunitySession?,
    onDismiss: () -> Unit,
) = key(repository, profileId, animeId) {
    val context = LocalContext.current
    val error = uiText(R.string.ui_could_not_open_the_site)
    val state = remember(session) {
        fun create() = BloggerState(
            animeId = animeId,
            bloggers = { repository.getBloggers(profileId, it) },
            authorVideos = { id, offset -> repository.getBloggerVideos(id, offset, profileId) },
            animeVideos = { id, offset -> repository.getAnimeBloggerVideos(id, offset, profileId) },
            subscribe = if (profileId == null) null else { id, subscribed ->
                repository.setBloggerSubscription(profileId, id, subscribed)
            },
        )
        session?.bloggers(::create) ?: create()
    }
    BloggerScreen(state, onDismiss, open = { openExternalUrl(context, it.toString(), error) }) { video, confirmed ->
        repository.readingVoting(profileId, video.voteTarget, video.votes, confirmed) { value ->
            repository.voteBloggerVideo(checkNotNull(profileId), video.id, value)
        }
    }
}
