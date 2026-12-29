package me.yummydroid.app.data

import android.content.Context
import java.io.File

fun CommentSnapshotStorage(context: Context, profileId: Long?): CommentSnapshotStorage =
    CommentSnapshotStorage(
        File(context.applicationContext.cacheDir, "comment_threads"),
        File(context.applicationContext.noBackupFilesDir, "comment_preferences"),
        profileId,
    )
