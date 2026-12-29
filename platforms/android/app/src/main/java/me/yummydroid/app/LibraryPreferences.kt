package me.yummydroid.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.getJsonOrNull
import me.yummydroid.app.data.putJson

internal class LibraryPreferenceStorage(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("library_preferences", Context.MODE_PRIVATE),
    )

    private fun key(viewer: Long?) = viewer?.let { "profile_$it" } ?: "guest"

    fun load(viewer: Long?): LibraryPreferences {
        val key = key(viewer)
        val tabs = prefs.getString("${key}_tabs", null).orEmpty().split(',').mapNotNull { name ->
            LibrarySection.lists.find { it.name == name }
        }
        val sort = prefs.getString("${key}_sort", null)
        return LibraryPreferences(
            order = tabs,
            sort = librarySorts.find { it.name == sort } ?: AnimeSort.Top,
            reverse = prefs.getBoolean("${key}_reverse", false),
            reopenLastSection = prefs.getBoolean("${key}_reopen", false),
        ).normalized()
    }

    fun initialSection(viewer: Long?, settings: LibraryPreferences): LibrarySection {
        val last = viewer?.let { prefs.getString("${key(it)}_section", null) }
        return settings.initialSection(last)
    }

    fun saveSection(viewer: Long?, section: LibrarySection) {
        if (viewer != null && section in LibrarySection.lists) {
            prefs.edit { putString("${key(viewer)}_section", section.name) }
        }
    }

    fun position(viewer: Long?, gridKey: String): LibraryGridPosition {
        if (viewer == null || viewer <= 0L) return LibraryGridPosition()
        return prefs.getJsonOrNull<LibraryGridPosition>("${key(viewer)}_position_$gridKey")
            ?.takeIf { it.valid } ?: LibraryGridPosition()
    }

    fun savePosition(viewer: Long?, gridKey: String, position: LibraryGridPosition) {
        if (viewer != null && viewer > 0L && position.valid) prefs.putJson("${key(viewer)}_position_$gridKey", position)
    }

    fun save(viewer: Long?, settings: LibraryPreferences) {
        val key = key(viewer)
        prefs.edit {
            putString("${key}_tabs", settings.order.joinToString(",") { it.name })
            putString("${key}_sort", settings.sort.name)
            putBoolean("${key}_reverse", settings.reverse)
            putBoolean("${key}_reopen", settings.reopenLastSection)
        }
    }
}

internal val AccountEditState.blocksLibraryImport: Boolean
    get() = loading || syncing || failed || pending.isNotEmpty()
