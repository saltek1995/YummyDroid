package me.yummydroid.app.data

import kotlinx.coroutines.CancellationException

fun Throwable.throwIfCancellation() {
    if (this is CancellationException) throw this
}
