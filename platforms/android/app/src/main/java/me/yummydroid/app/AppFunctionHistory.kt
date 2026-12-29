package me.yummydroid.app

import android.app.KeyguardManager
import android.content.Context
import androidx.core.content.edit
import me.yummydroid.app.data.AnimeContentCacheStorage
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage

/** The system enablement flag is package-wide. Local consent belongs to just one viewer. */
internal class AppFunctionHistory(private val context: Context) {
    private val prefs = context.getSharedPreferences("app_function_consent", Context.MODE_PRIVATE)
    private val auth = AuthStorage(context)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    fun viewer(): Long = auth.readProfile()?.id ?: GUEST

    fun enabledFor(viewer: Long): Boolean =
        viewer >= GUEST && prefs.getLong(OWNER, -1) == viewer

    fun setEnabled(viewer: Long, enabled: Boolean): Boolean {
        if (viewer != this.viewer()) return false
        prefs.edit {
            if (enabled) putLong(OWNER, viewer) else remove(OWNER)
        }
        return true
    }

    fun allowedViewer(): Long? {
        if (keyguard == null || keyguard.isDeviceLocked || keyguard.isKeyguardLocked) return null
        return viewer().takeIf(::enabledFor)
    }

    fun latest(viewer: Long): PlaybackProgress? {
        val profile = viewer.takeUnless { it == GUEST }
        val hidden = HomeContinueStorage(context).read(profile)
        val summaries = HistoryAnimeCacheStorage(context)
        val marks = profile?.let { AnimeContentCacheStorage(context).readUserAnimeMarks(it) }.orEmpty()
        val latest = PlaybackProgressStorage(context).readForProfile(profile)
            .latestUnfinishedAnime(
                marks, policy = AppSettingsStorage(context).read().watchedPolicy, hidden = hidden, readSummary = summaries::read,
            ) ?: return null
        if (latest.animeTitle.isNotBlank()) return latest
        return latest.copy(animeTitle = summaries.read(latest.animeId)?.title.orEmpty())
    }

    private companion object {
        const val GUEST = 0L
        const val OWNER = "continue_owner"
    }
}
