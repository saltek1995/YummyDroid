package me.yummydroid.app

sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val data: T) : LoadState<T>
    data class Error(val message: String) : LoadState<Nothing>
}

fun <T> LoadState<T>.readyDataOrNull(): T? = (this as? LoadState.Ready)?.data

fun <T> LoadState<List<T>>.readyListOrEmpty(): List<T> = readyDataOrNull().orEmpty()
