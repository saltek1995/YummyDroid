package me.yummydroid.app.data

import android.content.SharedPreferences

/** Unlike AndroidX edit(commit = true), this reports whether the changes reached disk. */
fun SharedPreferences.commitChanges(action: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(action).let(SharedPreferences.Editor::commit)
