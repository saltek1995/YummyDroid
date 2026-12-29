package me.yummydroid.app.ui

import java.util.concurrent.ConcurrentHashMap
import java.util.prefs.PreferenceChangeListener
import java.util.prefs.Preferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import me.yummydroid.app.ResumeVisibility

internal class DesktopResumeVisibility(private val store: Preferences?) : ResumeVisibility() {
    private val memory = ConcurrentHashMap<String, MutableStateFlow<String?>>()

    private fun state(key: String) = memory.computeIfAbsent(key) { MutableStateFlow(null) }

    override fun readString(key: String): String? =
        if (store == null) state(key).value else store.readClientValue("resume.$key")

    override fun writeString(key: String, value: String?) {
        if (store == null) state(key).value = value else store.writeClientValue("resume.$key", value)
    }

    override fun changes(key: String): Flow<Unit> {
        if (store == null) return state(key).map<String?, Unit> { }
        return callbackFlow {
            val listener = PreferenceChangeListener { if (it.key == "resume.$key") trySend(Unit) }
            store.addPreferenceChangeListener(listener)
            trySend(Unit)
            awaitClose { store.removePreferenceChangeListener(listener) }
        }
    }
}
