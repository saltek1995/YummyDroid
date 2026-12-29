package me.yummydroid.app

import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL

public const val ANIME_PAGE_PATH = "/catalog/item/"

// Always share a public title URL. Neither player links nor viewer sessions belong here.
public fun animePageLink(animeId: Long): String {
    require(animeId > 0)
    return DEFAULT_SITE_BASE_URL.trimEnd('/') + ANIME_PAGE_PATH + animeId
}
