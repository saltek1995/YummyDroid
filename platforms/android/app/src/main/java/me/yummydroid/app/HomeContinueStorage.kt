package me.yummydroid.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

internal class HomeContinueStorage(private val prefs: SharedPreferences) : ResumeVisibility() {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("home_continue_hidden", Context.MODE_PRIVATE),
    )

    override fun readString(key: String): String? = prefs.getString(key, null)

    override fun writeString(key: String, value: String?) {
        prefs.edit { if (value == null) remove(key) else putString(key, value) }
    }

    override fun changes(key: String): Flow<Unit> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || changed == key) trySend(Unit)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}
