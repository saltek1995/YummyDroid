package me.yummydroid.app.data

fun YummyAnimeRepository.libraryTransferClient() = LibraryTransferClient(
    api = api,
    tokenForProfile = { authStorage?.tokenForProfile(it) },
    mutate = { owner, action -> mutateAnimeMarks(expectedOwner = owner, action = action) },
)
