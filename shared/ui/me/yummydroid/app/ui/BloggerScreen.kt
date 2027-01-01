package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.Blogger
import me.yummydroid.app.data.BloggerPage
import me.yummydroid.app.data.BloggerVideo
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.data.VoteKind
import me.yummydroid.app.data.VoteTarget
import me.yummydroid.app.data.publicWatchUrl
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

private fun <T> bloggerFeed(id: (T) -> Long, load: suspend (Int) -> BloggerPage<T>) =
    CommunityFeed(id) { offset -> load(offset).let { CommunityBatch(it.entries, it.nextOffset) } }

internal val BloggerVideo.voteTarget get() = VoteTarget(VoteKind.BloggerVideo, id)

internal enum class BloggerFailure { Subscription, Browser }

// Android resolves a profile on every request. Desktop supplies the token for this visit.
internal fun <Viewer : Any> bloggerStateForViewer(
    animeId: Long?,
    viewer: Viewer?,
    bloggers: suspend (Viewer?, Int) -> BloggerPage<Blogger>,
    authorVideos: suspend (Long, Int, Viewer?) -> BloggerPage<BloggerVideo>,
    animeVideos: suspend (Long, Int, Viewer?) -> BloggerPage<BloggerVideo>,
    subscribe: suspend (Viewer, Long, Boolean) -> Long,
) = BloggerState(
    animeId = animeId,
    bloggers = { offset -> bloggers(viewer, offset) },
    authorVideos = { id, offset -> authorVideos(id, offset, viewer) },
    animeVideos = { id, offset -> animeVideos(id, offset, viewer) },
    subscribe = if (viewer == null) null else { id, subscribed -> subscribe(viewer, id, subscribed) },
)

// Each entry point owns its feeds for the lifetime of the viewer's session.
internal class BloggerState(
    animeId: Long?,
    bloggers: suspend (Int) -> BloggerPage<Blogger>,
    private val authorVideos: suspend (Long, Int) -> BloggerPage<BloggerVideo>,
    animeVideos: suspend (Long, Int) -> BloggerPage<BloggerVideo>,
    private val subscribe: (suspend (Long, Boolean) -> Long)?,
) {
    val signedIn get() = subscribe != null
    val catalog = bloggerFeed(Blogger::id, bloggers)
    var videos by mutableStateOf(animeId?.let { id -> bloggerFeed(BloggerVideo::id) { animeVideos(id, it) } })
        private set
    private var authorId by mutableStateOf<Long?>(null)
    private var videoId by mutableStateOf<Long?>(null)
    val author get() = catalog.rows.find { it.id == authorId }
    val video get() = videos?.rows?.find { it.id == videoId }
    var lastAuthor: Long? = null
        private set
    var lastVideo: Long? = null
        private set
    private val pending = mutableStateListOf<Long>()
    private var opening by mutableStateOf(false)
    val busy get() = opening || authorId?.let { it in pending } == true
    private val blocked get() = opening || busy
    var failure by mutableStateOf<BloggerFailure?>(null)
        private set

    fun selectAuthor(id: Long) {
        if (blocked || videos != null || catalog.rows.none { it.id == id }) return
        lastAuthor = id
        lastVideo = null
        authorId = id
        videos = bloggerFeed(BloggerVideo::id) { authorVideos(id, it) }
    }

    fun selectVideo(id: Long) {
        if (blocked || videos?.rows?.any { it.id == id } != true) return
        lastVideo = id
        videoId = id
        failure = null
    }

    fun back(onDismiss: () -> Unit) {
        if (blocked) return
        failure = null
        when {
            videoId != null -> videoId = null
            authorId != null -> {
                authorId = null
                videos = null
            }
            else -> onDismiss()
        }
    }

    suspend fun toggleSubscription() {
        val save = subscribe ?: return
        val current = author ?: return
        if (busy) return
        pending += current.id
        failure = null
        try {
            val subscribed = !current.subscribed
            val count = save(current.id, subscribed)
            catalog.upsert(current.copy(subscribed = subscribed, subscribers = count))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (authorId == current.id) failure = BloggerFailure.Subscription
        } finally {
            pending -= current.id
        }
    }

    fun confirmVote(id: Long, votes: ReadingVotes) {
        val feed = videos ?: return
        val current = feed.rows.find { it.id == id } ?: return
        feed.upsert(current.copy(votes = votes))
    }

    suspend fun watch(open: suspend (URI) -> Unit) {
        val url = video?.publicWatchUrl() ?: return
        if (opening) return
        opening = true
        failure = null
        try {
            open(URI(url))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = BloggerFailure.Browser
        } finally {
            opening = false
        }
    }
}

@Composable
internal fun BloggerScreen(
    state: BloggerState,
    onDismiss: () -> Unit,
    open: suspend (URI) -> Unit,
    voting: @Composable (BloggerVideo, (ReadingVotes) -> Unit) -> ReadingVoting?,
) = key(state) {
    val scope = rememberCoroutineScope()
    val back = { state.back(onDismiss) }
    val author = state.author
    val videos = state.videos
    val video = state.video
    if (videos == null) {
        BloggerList(
            state.catalog, state.lastAuthor, uiText(R.string.community_bloggers), uiText(R.string.bloggers_empty), back,
        ) { entry, modifier ->
            val metadata = entry.stats() + if (entry.subscribed) "  ·  " + uiText(R.string.ui_subscribed) else ""
            CommunitySummary(entry.avatarUrl, entry.name, metadata, modifier, preview = entry.about, avatar = true) {
                state.selectAuthor(entry.id)
            }
        }
    }
    if (videos != null && video == null) {
        BloggerList(
            videos, state.lastVideo, author?.name ?: uiText(R.string.title_blogger_videos),
            uiText(if (author == null) R.string.ui_no_videos_for_this_anime_yet else R.string.blogger_videos_empty),
            back, header = if (author == null) null else ({
                BloggerHeader(author, state, videos.rows.isEmpty() && videos.nextOffset == null) {
                    scope.launch { state.toggleSubscription() }
                }
            }),
        ) { entry, modifier ->
            DialogContentRow(modifier, { state.selectVideo(entry.id) }) {
                if (entry.imageUrl.isNotBlank()) {
                    PosterImage(entry.imageUrl, null, Modifier.size(96.dp, 54.dp), cornerRadius = YummyRadii.small)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                    Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    CommunityCaption(entry.metadata())
                }
            }
        }
    }
    if (video != null) key(video.id) {
        val request = rememberReadingOperation<Int>()
        val canLeave = request.pending == null
        val available = video.publicWatchUrl() != null
        val scroll = rememberLazyListState()
        ReadingSectionPage(uiText(R.string.site_menu_videos), scroll, { if (canLeave) back() }) {
            ClientList(
                scroll,
                Modifier.weight(1f).navigationEntryFocus(!available).focusRing(YummyRadii.mediumShape).focusable(),
                contentPadding = PaddingValues(6.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                        Text(video.title, style = MaterialTheme.typography.titleLarge)
                        CommunityCaption(video.metadata())
                        val confirmed: (ReadingVotes) -> Unit = { state.confirmVote(video.id, it) }
                        ReadingVoteBar(video.voteTarget, video.votes, confirmed, voting(video, confirmed), request = request)
                    }
                }
                if (video.imageUrl.isNotBlank()) item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PosterImage(
                            video.imageUrl, null, Modifier.widthIn(max = 640.dp).fillMaxWidth().aspectRatio(16f / 9f),
                            cornerRadius = YummyRadii.medium,
                        )
                    }
                }
                if (!available) item { Text(uiText(R.string.blogger_video_unavailable)) }
                if (video.description.isNotBlank()) item { Text(video.description) }
            }
            if (state.failure == BloggerFailure.Browser) ReadingError(uiText(R.string.ui_could_not_open_the_site))
            if (available) {
                DialogActionButton(
                    uiText(R.string.blogger_watch, video.service), { scope.launch { state.watch(open) } },
                    Modifier.align(Alignment.End).navigationEntryFocus(true), primary = true, enabled = canLeave && !state.busy,
                )
            }
        }
    }
}

@Composable
private fun BloggerHeader(author: Blogger, state: BloggerState, focusAction: Boolean, toggle: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            if (author.avatarUrl.isNotBlank()) {
                PosterImage(author.avatarUrl, null, Modifier.size(40.dp), cornerRadius = 20.dp)
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val style = MaterialTheme.typography.bodyMedium
                val stats = author.stats()
                val inline = rememberTextMeasurer().measure(stats, style, softWrap = false).size.width <= constraints.maxWidth
                Text(
                    if (inline) stats else author.stats(separator = "\n"),
                    style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.signedIn) {
                DialogActionButton(
                    uiText(if (author.subscribed) R.string.blogger_unsubscribe else R.string.blogger_subscribe),
                    toggle, Modifier.navigationEntryFocus(focusAction),
                    primary = !author.subscribed, loading = state.busy,
                )
            }
        }
        if (author.about.isNotBlank()) {
            Text(author.about, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        if (state.failure == BloggerFailure.Subscription) ReadingError(uiText(R.string.blogger_subscription_error))
    }
}

@Composable
internal fun Blogger.stats(separator: String = " · "): String {
    val language = LocalUiLanguage.current
    val videoWord = pluralWordKey(
        videoCount, language, R.string.blogger_video_one, R.string.blogger_video_many, R.string.blogger_video_many,
    )
    val followerWord = pluralWordKey(
        subscribers, language, R.string.blogger_follower_one, R.string.blogger_follower_few, R.string.blogger_follower_many,
    )
    return uiText(R.string.blogger_count, videoCount, uiText(videoWord)) + separator +
        uiText(R.string.blogger_count, subscribers, uiText(followerWord))
}

@Composable
private fun BloggerVideo.metadata(): String = listOf(
    if (hasSpoiler) uiText(R.string.blogger_spoilers) else "", creator, category,
    uiText(R.string.blogger_views, views), formatNotificationTimestamp(publishedAt),
).filter(String::isNotBlank).joinToString("  ·  ")

@Composable
private fun <T> BloggerList(
    feed: CommunityFeed<T>, lastEntry: Long?, title: String, empty: String, onDismiss: () -> Unit,
    header: (@Composable () -> Unit)? = null, row: @Composable (T, Modifier) -> Unit,
) = key(feed) {
    val restore = remember { lastEntry }
    // Resizing while a child page is open can put the saved row outside the viewport.
    if (restore != null) LaunchedEffect(feed, restore) {
        withFrameNanos { }
        if (feed.scroll.layoutInfo.visibleItemsInfo.none { it.key == restore }) {
            val index = feed.rows.indexOfFirst { feed.id(it) == restore }
            if (index >= 0) feed.scroll.scrollToItem(index + if (header == null) 0 else 1)
        }
    }
    if (feed.loading) LaunchedEffect(feed, feed.nextOffset) { feed.load() }
    ReadingSectionPage(title, feed.scroll, onDismiss) {
        ReadingScroll(feed.scroll, Modifier.fillMaxSize(), article = false) {
            if (header != null) item { header() }
            val focus = restore ?: feed.rows.firstOrNull()?.let(feed.id)
            items(feed.rows, key = feed.id) { row(it, Modifier.navigationEntryFocus(feed.id(it) == focus)) }
            item(key = "page-${feed.nextOffset}") {
                val status = Modifier.fillMaxWidth().heightIn(min = if (feed.rows.isEmpty()) 124.dp else 60.dp)
                when {
                    feed.loading -> Box(status, contentAlignment = Alignment.Center) { LoadingIndicator() }
                    feed.failed -> Column(status, verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                        ReadingError(uiText(R.string.bloggers_load_error))
                        DialogActionButton(
                            uiText(R.string.ui_retry), { feed.loading = true },
                            Modifier.navigationEntryFocus(feed.rows.isEmpty()),
                        )
                    }
                    feed.nextOffset != null && feed.manualLoad -> CenteredListAction(
                        uiText(R.string.social_more), { feed.loading = true },
                    )
                    feed.nextOffset != null -> LaunchedEffect(feed, feed.nextOffset) { feed.loading = true }
                    feed.rows.isEmpty() -> Box(status, contentAlignment = Alignment.Center) { Text(empty) }
                }
            }
        }
    }
}
