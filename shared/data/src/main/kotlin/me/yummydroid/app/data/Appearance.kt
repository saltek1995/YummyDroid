package me.yummydroid.app.data

enum class AppAppearance {
    Classic,
    Oled,
    Midnight,
    Light,
    System;

    companion object {
        fun fromName(name: String): AppAppearance? = entries.firstOrNull { it.name == name }
    }
}
