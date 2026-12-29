package me.yummydroid.app.data

import android.content.Context
import java.io.File

fun SocialDraftStorage(context: Context): SocialDraftStorage =
    SocialDraftStorage(File(context.applicationContext.noBackupFilesDir, "social-drafts-v1"), AuthTokenCipher())

internal fun SocialDraftStorage(directory: File, cipher: AuthTokenCipher): SocialDraftStorage =
    SocialDraftStorage(directory, cipher::encrypt, cipher::decrypt)
