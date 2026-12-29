package me.yummydroid.app.data

import java.util.Locale

internal fun deviceLanguageCodes(): List<String> = listOf(Locale.getDefault().language)
