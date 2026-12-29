package me.yummydroid.app.data

import android.content.Context
import java.io.File

class OfflineAccountActions internal constructor(
    directory: File,
    repository: YummyAnimeRepository,
) : OfflineAccountActionQueue by ClientOfflineAccountActions(
    directory = directory,
    activeSession = { repository.authStorage?.readSession() },
    api = repository.api,
    connected = repository.isNetworkAvailable,
    mutate = { session, action, write ->
        val owner = session.profile.id
        if (action is OfflineAccountAction.Rating) {
            repository.mutateAccountContent(expectedOwner = owner, action = write)
        } else {
            repository.mutateAnimeMarks(expectedOwner = owner, action = write)
        }
    },
) {
    constructor(context: Context, repository: YummyAnimeRepository) :
        this(File(context.applicationContext.noBackupFilesDir, "account-actions"), repository)
}
