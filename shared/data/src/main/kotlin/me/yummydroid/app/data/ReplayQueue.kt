package me.yummydroid.app.data

import java.io.File

/**
 * One replay pass, sharing the publication lock with foreground edits. Re-read the
 * file at each handoff, but decode only when its contents have actually changed.
 * Size and timestamps cannot distinguish rapid replacements of the same field.
 */
internal class ReplayQueue<T : Any>(
    private val file: File,
    private val lock: Any,
    private val decode: (String) -> List<T>,
    private val encode: (List<T>) -> String,
) {
    private var contents: String? = null
    private var entries = emptyList<T>()

    fun snapshot(): List<T> = synchronized(lock) { read() }

    private fun read(): List<T> {
        val text = if (file.exists()) file.readText() else null
        if (text != contents) {
            entries = text?.let(decode).orEmpty()
            contents = text
        }
        return entries
    }

    /** Publish only after the new queue has been written. Never hold this lock over a request. */
    fun acknowledge(
        item: T,
        requireHead: Boolean,
        onSaved: (List<T>) -> Unit = {},
    ): Boolean = synchronized(lock) {
        val current = read()
        val index = current.indexOf(item)
        if (index < 0 || (requireHead && index != 0)) return@synchronized false
        val remaining = current.toMutableList().apply { removeAt(index) }
        val text = encode(remaining)
        file.writeTextAtomically(text)
        contents = text
        entries = remaining
        onSaved(remaining)
        true
    }
}
