package me.yummydroid.app.ui

import androidx.compose.runtime.staticCompositionLocalOf
import java.io.File
import me.yummydroid.app.data.CommentSnapshotStorage

internal val LocalSocialCopies = staticCompositionLocalOf<DesktopSocialCopies?> { null }

// One discussion cache per login. Read the title lazily, so navigating between
// anime does not recreate readers or invalidate unrelated screens.
internal class DesktopSocialCopies(
    root: File,
    val profileId: Long?,
    private val currentTitle: () -> Pair<Long, String>?,
) {
    val threads = CommentSnapshotStorage(root, profileId)
    val animeId get() = currentTitle()?.first
    val animeTitle get() = currentTitle()?.second
}
