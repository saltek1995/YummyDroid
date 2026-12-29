package me.yummydroid.app

import kotlinx.serialization.Serializable
import me.yummydroid.app.data.Anime

@Serializable
data class LibraryGridPosition(
    val first: Int = 0,
    val offset: Int = 0,
    val through: Int = first,
    val focused: Int = -1,
    val focusedId: Long? = null,
) {
    // Neither damaged preferences nor footer indices may drive the page loader.
    val valid: Boolean
        get() = first in 0..100_000 && offset >= 0 && through in first..(first + 256) &&
            (focused == -1 || focused in first..through) &&
            (focusedId == null || focused >= 0 && focusedId > 0L)

    // Keep the last complete viewport even if an empty/loading row clamped the live grid.
    fun restoreThrough(currentFirst: Int, currentFocus: Int): Int =
        maxOf(through, currentFirst, currentFocus)

    fun canRestore(count: Int, partial: Boolean): Boolean = count > 0 && (!partial || count > through)

    fun focusIndex(items: List<Anime>): Int = if (focusedId != null) {
        items.indexOfFirst { it.id == focusedId }
    } else focused.takeIf { it in items.indices } ?: -1

    fun capture(
        items: List<Anime>, first: Int, offset: Int, lastVisible: Int, focus: Int,
    ): LibraryGridPosition? {
        val last = minOf(lastVisible, items.lastIndex)
        if (first !in 0..last) return null
        val index = focus.takeIf { it in first..last } ?: -1
        val next = LibraryGridPosition(first, offset, last, index, items.getOrNull(index)?.id)
        return next.takeIf { it.valid && it != this }
    }
}
