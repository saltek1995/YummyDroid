package me.yummydroid.app

import android.content.Intent
import java.net.URI
import java.util.Locale
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.DEFAULT_YUMMY_SITE_DOMAINS

private const val ANIME_PAGE_PATH = "/catalog/item/"
private val animeSiteHosts = DEFAULT_YUMMY_SITE_DOMAINS.map { URI(it).host }.toSet()
private val animePagePath = Regex("$ANIME_PAGE_PATH([\\p{L}\\p{M}\\p{N}._~-]+)/?")

internal fun String.yummyAnimeOpenTarget(): AnimeOpenTarget? {
    val url = runCatching { URI(this) }.getOrNull() ?: return null
    val scheme = url.scheme?.lowercase(Locale.ROOT)
    if (scheme != "https" && scheme != "http") return null
    if (url.host?.lowercase(Locale.ROOT) !in animeSiteHosts || url.userInfo != null) return null
    val path = url.path ?: return null
    val alias = animePagePath.matchEntire(path)?.groupValues?.get(1) ?: return null
    if (alias == "." || alias == "..") return null
    if (alias.all { it in '0'..'9' }) {
        return alias.toLongOrNull()?.takeIf { it > 0L }?.let { AnimeOpenTarget(animeId = it) }
    }
    return AnimeOpenTarget(animeId = 0L, animeAlias = alias)
}

internal fun animeShareIntent(animeId: Long): Intent {
    val link = DEFAULT_SITE_BASE_URL.trimEnd('/') + ANIME_PAGE_PATH + animeId
    val sendIntent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, link)
    return Intent.createChooser(sendIntent, null)
}
