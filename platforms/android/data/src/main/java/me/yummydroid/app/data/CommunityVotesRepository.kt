package me.yummydroid.app.data

import java.io.File

internal fun CommunityVotes(repository: YummyAnimeRepository, directory: File?) = CommunityVotes(
    repository.api, directory, { repository.authStorage?.tokenForProfile(it) }, repository.isNetworkAvailable,
)
