package me.yummydroid.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

internal class PersonalFeedStorage(private val prefs: SharedPreferences) : PersonalFeedStore() {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("personal_feed", Context.MODE_PRIVATE),
    )

    override fun read(name: String) = Record(
        prefs.getString("${name}_order", null).orEmpty(),
        prefs.getStringSet("${name}_hidden", null).orEmpty(),
        prefs.getBoolean("${name}_launch", false),
    )

    override fun write(name: String, record: Record) {
        prefs.edit {
            putString("${name}_order", record.order)
            putStringSet("${name}_hidden", record.hidden)
            putBoolean("${name}_launch", record.onLaunch)
        }
    }
}
