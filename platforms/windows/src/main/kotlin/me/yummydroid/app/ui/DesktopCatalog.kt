package me.yummydroid.app.ui

import me.yummydroid.app.data.loadCatalogPage
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.LoadedAnimeDetails
import me.yummydroid.app.R
import me.yummydroid.app.BrowseCriteria
import me.yummydroid.app.catalogRequest
import java.io.IOException
import java.net.SocketException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.collectWatchHistoryPages
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.ClientAuthSession
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.viewerCatalogPage
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.accountProfile
import me.yummydroid.app.data.getHomeRecommendations
import me.yummydroid.app.data.isOfflineTransportFailure
import me.yummydroid.app.data.signInWithPassword
import me.yummydroid.app.data.titleWithVideos

internal val LoadedAnimeDetails.info: AnimeDetails get() = details

internal class DesktopCatalog(
    val api: YummyAnimeApi = YummyAnimeApi(),
    val connected: () -> Boolean = desktopPlatform::isNetworkAvailable,
) {
    var uiLanguage: ContentLanguage = ContentLanguage.Russian

    suspend fun search(
        query: String,
        filters: BrowseFilters,
        offset: Int,
        token: String?,
        owner: Long? = null,
    ): RepositoryContent<List<Anime>> = loadPage(BrowseCriteria(query, filters).catalogRequest(offset), token, owner)

    suspend fun loadPage(
        page: CatalogPageRequest, token: String?, owner: Long?,
        saved: suspend () -> List<OfflineAnimeEntry> = { emptyList() },
    ): RepositoryContent<List<Anime>> = page.loadCatalogPage(saved, connected) {
        request(R.string.session_catalog_load_failed) {
            api.viewerCatalogPage(page, token, owner)
        }
    }

    suspend fun recommendations(
        token: String?, similarTo: Long? = null, onPreview: ((List<Anime>) -> Unit)? = null,
    ): List<Anime> = request(R.string.home_recommendations_failed) {
        api.getHomeRecommendations(token, similarTo, onPreview)
    }

    suspend fun siteTitles(action: SiteMenuAction, token: String?, offset: Int, limit: Int): List<Anime> =
        request(R.string.session_site_section_load_failed, desktopText(uiLanguage, action.labelResource())) {
            api.siteMenuTitles(action, token, offset, limit)
        }

    suspend fun siteTitles(query: SiteMenuQuery, token: String?): List<Anime> =
        request(R.string.session_catalog_load_failed) {
            api.featuredAnime(query.limit, query.offset, query.filters, token)
        }

    suspend fun schedule(): List<ScheduleAnime> = request(R.string.viewer_schedule_load_failed) {
        api.getSchedule()
    }

    suspend fun details(id: Long, token: String?): LoadedAnimeDetails = request(R.string.session_title_open_failed) {
        val (info, videos) = api.titleWithVideos(id, token)
        LoadedAnimeDetails(info, videos)
    }

    suspend fun libraryPage(
        session: ClientAuthSession, filters: BrowseFilters, offset: Int, limit: Int,
    ): RepositoryContent<List<Anime>> = request(R.string.session_library_load_failed) {
        api.viewerCatalogPage(
            CatalogPageRequest(null, filters, offset, limit), session.token, session.profile.id, restrictToMarks = true,
        )
    }

    suspend fun siteHistory(
        token: String,
        firstPage: (List<PlaybackProgress>) -> Unit,
    ): List<PlaybackProgress> {
        // Keep episode IDs until the shelf merge. A title reset also covers older
        // videos which are no longer listed on the title page.
        return collectWatchHistoryPages(preserveVideoIds = true) { limit, offset ->
            val page = request(R.string.session_site_history_load_failed) {
                api.getWatchHistory(token, limit = limit, offset = offset)
            }
            if (offset == 0 && page.isNotEmpty()) firstPage(page)
            page
        }
    }

    suspend fun login(login: String, password: String): ClientAuthSession = request(R.string.session_login_failed) {
        api.signInWithPassword(login, password)
    }

    suspend fun profile(token: String): UserProfile = request(R.string.session_profile_load_failed) {
        api.accountProfile(token)
    }

    // Error bodies and decoding failures may contain credentials. Only expose local text to the UI.
    private suspend fun <T> request(message: Int, vararg formatArgs: Any, block: suspend () -> T): T = try {
        withContext(Dispatchers.IO) {
            if (!connected()) throw SocketException()
            block()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (challenge: CaptchaRequiredException) {
        throw challenge.withSafeMessage(desktopText(uiLanguage, R.string.session_captcha_required))
    } catch (failure: ApiHttpException) {
        throw ApiHttpException(failure.statusCode, desktopText(uiLanguage, message, *formatArgs))
    } catch (failure: Exception) {
        val safeMessage = desktopText(uiLanguage, message, *formatArgs)
        // Keep the connection-loss signal for offline recovery without exposing the original cause.
        if (failure.isOfflineTransportFailure()) throw SocketException(safeMessage)
        throw IOException(safeMessage)
    }
}
