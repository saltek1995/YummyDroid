package me.yummydroid.app.ui

import java.util.prefs.Preferences
import me.yummydroid.app.data.ClientSearchPreferences

internal class DesktopSearchPreferences(private val store: Preferences? = null) : ClientSearchPreferences() {
    private val memory = mutableMapOf<String, String>()

    override fun readString(key: String) =
        if (store == null) memory[key] else store.readClientValue("search.$key")

    override fun writeString(key: String, value: String?) {
        if (store != null) store.writeClientValue("search.$key", value)
        else if (value == null) memory.remove(key)
        else memory[key] = value
    }
}

// Settings and searches can contain the same large JSON filter dictionary.
internal fun Preferences.readClientValue(name: String): String? {
    val raw = get(name, null) ?: return null
    if (!raw.startsWith("#")) return raw
    val count = raw.drop(1).toIntOrNull()?.takeIf { it > 0 } ?: return null
    return buildString {
        repeat(count) { index -> append(get("$name.$index", null) ?: return null) }
    }
}

internal fun Preferences.writeClientValue(name: String, value: String?) {
    val oldParts = if (get(name, "").startsWith("#")) {
        keys().filterTo(mutableSetOf()) { it.startsWith("$name.") }
    } else mutableSetOf()
    when {
        value == null -> remove(name)
        value.length <= Preferences.MAX_VALUE_LENGTH -> put(name, value)
        else -> {
            // Only large JSON values need a part count and extra keys.
            val parts = value.chunked(Preferences.MAX_VALUE_LENGTH)
            parts.forEachIndexed { index, part ->
                put("$name.$index", part)
                oldParts.remove("$name.$index")
            }
            put(name, "#${parts.size}")
        }
    }
    oldParts.forEach(::remove)
}
