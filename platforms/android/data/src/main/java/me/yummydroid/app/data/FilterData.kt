package me.yummydroid.app.data

import android.content.Context
import androidx.core.content.edit

class SearchHistoryStorage(context: Context) : ClientSearchPreferences() {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun readString(key: String): String? = prefs.getString(key, null)

    override fun writeString(key: String, value: String?) {
        prefs.edit { putString(key, value) }
    }

    private companion object {
        const val PREFS_NAME = "yummydroid_search_history"
    }
}
