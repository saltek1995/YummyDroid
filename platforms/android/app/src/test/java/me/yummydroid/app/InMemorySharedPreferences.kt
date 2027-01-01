package me.yummydroid.app

import android.content.SharedPreferences

internal class InMemorySharedPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any>()

    private inline fun <reified T> read(key: String, fallback: T): T = values[key] as? T ?: fallback

    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defValue: String?) = read(key, defValue)
    override fun getStringSet(key: String, defValues: Set<String>?) =
        read<Set<String>?>(key, null)?.toSet() ?: defValues
    override fun getInt(key: String, defValue: Int) = read(key, defValue)
    override fun getLong(key: String, defValue: Long) = read(key, defValue)
    override fun getFloat(key: String, defValue: Float) = read(key, defValue)
    override fun getBoolean(key: String, defValue: Boolean) = read(key, defValue)
    override fun contains(key: String) = key in values
    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()
        private var clearRequested = false

        private fun stage(key: String, value: Any?) = apply { changes[key] = value }

        override fun putString(key: String, value: String?) = stage(key, value)
        override fun putStringSet(key: String, values: Set<String>?) = stage(key, values?.toSet())
        override fun putInt(key: String, value: Int) = stage(key, value)
        override fun putLong(key: String, value: Long) = stage(key, value)
        override fun putFloat(key: String, value: Float) = stage(key, value)
        override fun putBoolean(key: String, value: Boolean) = stage(key, value)
        override fun clear() = apply { clearRequested = true }

        // Apply removals before any staged puts for the same key.
        override fun remove(key: String) = apply { changes.putIfAbsent(key, null) }

        override fun apply() {
            if (clearRequested) values.clear()
            for ((key, value) in changes) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }

        override fun commit(): Boolean {
            apply()
            return true
        }
    }
}
