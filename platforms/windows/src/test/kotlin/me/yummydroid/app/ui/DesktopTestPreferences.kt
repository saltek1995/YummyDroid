package me.yummydroid.app.ui

import java.util.prefs.AbstractPreferences

/** A single preferences node, isolated from the OS and from every other test. */
internal class DesktopTestPreferences : AbstractPreferences(null, "") {
    private val entries = linkedMapOf<String, String>()

    override fun keysSpi() = entries.keys.toTypedArray()
    override fun getSpi(key: String) = entries[key]
    override fun putSpi(key: String, value: String) { entries[key] = value }
    override fun removeSpi(key: String) { entries.remove(key) }
    override fun removeNodeSpi() = entries.clear()

    override fun childrenNamesSpi() = emptyArray<String>()
    override fun childSpi(name: String): AbstractPreferences = error("Unexpected child $name")
    override fun syncSpi() = Unit
    override fun flushSpi() = Unit
}
