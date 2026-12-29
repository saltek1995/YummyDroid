package me.yummydroid.app.data

import android.content.Context
import android.content.SharedPreferences

fun OpenSubtitlesClient(context: Context, version: String): OpenSubtitlesClient {
    val preferences = context.applicationContext.getSharedPreferences("yummydroid_opensubtitles", Context.MODE_PRIVATE)
    return OpenSubtitlesClient(AndroidOpenSubtitleKeyStore(preferences, AuthTokenCipher()), version)
}

internal class AndroidOpenSubtitleKeyStore(
    private val preferences: SharedPreferences,
    private val cipher: AuthTokenCipher,
) : OpenSubtitleKeyStore {
    override fun contains(): Boolean = preferences.contains(KEY)

    override fun read(): String? = preferences.getString(KEY, null)?.let(cipher::decrypt)

    override fun write(value: String) {
        check(preferences.commitChanges { putString(KEY, cipher.encrypt(value)) })
    }

    override fun clear() {
        check(preferences.commitChanges { remove(KEY) })
    }

    private companion object {
        const val KEY = "consumer_key_v1"
    }
}
