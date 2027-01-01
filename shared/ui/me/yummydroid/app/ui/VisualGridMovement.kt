package me.yummydroid.app.ui

import androidx.compose.ui.input.key.Key

internal enum class VisualGridDirection {
    Left,
    Right,
    Up,
    Down;

    fun logical(rtl: Boolean): VisualGridDirection = when {
        !rtl -> this
        this == Left -> Right
        this == Right -> Left
        else -> this
    }
}

internal fun Key.toVisualGridDirectionOrNull(): VisualGridDirection? {
    return when (this) {
        Key.DirectionLeft -> VisualGridDirection.Left
        Key.DirectionRight -> VisualGridDirection.Right
        Key.DirectionUp -> VisualGridDirection.Up
        Key.DirectionDown -> VisualGridDirection.Down
        else -> null
    }
}

internal fun visualGridMoveTarget(
    index: Int,
    total: Int,
    columns: Int,
    direction: VisualGridDirection,
): Int? {
    if (total <= 0 || columns <= 0 || index !in 0 until total) return null
    val column = index % columns
    return when (direction) {
        VisualGridDirection.Left -> (index - 1).takeIf { column > 0 && it >= 0 }
        VisualGridDirection.Right -> (index + 1).takeIf {
            column < columns - 1 && it < total
        }
        VisualGridDirection.Up -> (index - columns).takeIf { it >= 0 }
        VisualGridDirection.Down -> (index + columns).coerceAtMost(total - 1)
            .takeIf { index / columns < (total - 1) / columns }
    }
}

internal fun handleManagedDpadNavigationKey(
    key: Key,
    ownsDirection: (VisualGridDirection) -> Boolean = { true },
    onDirection: (VisualGridDirection) -> Unit,
): Boolean {
    val direction = key.toVisualGridDirectionOrNull() ?: return false
    if (!ownsDirection(direction)) return false
    onDirection(direction)
    return true
}

// VisualGridPaging
internal class VisualGridPage(val itemCount: Int, val columns: Int) {
    fun horizontalTarget(
        sourceIndex: Int,
        targetCount: Int,
        direction: VisualGridDirection,
        targetColumns: Int = columns,
    ): Int? {
        if (sourceIndex !in 0 until itemCount || targetCount <= 0 || columns <= 0 || targetColumns <= 0) return null
        if (visualGridMoveTarget(sourceIndex, itemCount, columns, direction) != null) return null
        val targetColumn = when (direction) {
            VisualGridDirection.Left -> targetColumns - 1
            VisualGridDirection.Right -> 0
            else -> return null
        }
        return ((sourceIndex / columns) * targetColumns + targetColumn).coerceAtMost(targetCount - 1)
    }
}


internal fun visualGridActivePageLocalIndex(
    activePage: Boolean,
    localIndex: Int,
    activeTotal: Int,
): Boolean {
    return activePage && localIndex in 0 until activeTotal
}

internal fun handleVisualGridNavigationKey(
    key: Key,
    itemCount: Int,
    columns: Int,
    sourceIndex: Int,
    moveFocusTo: (Int) -> Unit,
    onEdgeExit: (VisualGridDirection) -> Unit,
): Boolean {
    if (columns <= 0 || itemCount <= 0 || sourceIndex !in 0 until itemCount) return false
    return handleManagedDpadNavigationKey(key) { direction ->
        val target = visualGridMoveTarget(sourceIndex, itemCount, columns, direction)
        if (target != null) {
            moveFocusTo(target)
        } else {
            onEdgeExit(direction)
        }
    }
}
