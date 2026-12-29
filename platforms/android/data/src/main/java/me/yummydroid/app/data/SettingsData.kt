package me.yummydroid.app.data

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import androidx.core.content.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal class SharedPreferencesAppSettingsPreferences(
    private val preferences: SharedPreferences,
) : AppSettingsPreferences {
    override val all: Map<String, *>
        get() = preferences.all

    override fun edit(block: AppSettingsPreferences.Editor.() -> Unit) {
        preferences.edit {
            SharedPreferencesEditor(this).block()
        }
    }
}

private class SharedPreferencesEditor(
    private val editor: SharedPreferences.Editor,
) : AppSettingsPreferences.Editor {
    override fun putString(key: String, value: String?) {
        editor.putString(key, value)
    }

    override fun putBoolean(key: String, value: Boolean) {
        editor.putBoolean(key, value)
    }

    override fun putInt(key: String, value: Int) {
        editor.putInt(key, value)
    }

    override fun remove(key: String) {
        editor.remove(key)
    }
}

// AppSettingsStorage
class AppSettingsStorage internal constructor(
    private val prefs: AppSettingsPreferences,
) {
    constructor(context: Context) : this(
        SharedPreferencesAppSettingsPreferences(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    fun read(): AppSettings = prefs.readAppSettings()

    fun observe(): Flow<AppSettings> = revision.map { read() }.distinctUntilChanged()

    fun save(settings: AppSettings) {
        prefs.saveAppSettings(settings)
        revision.update { it + 1L }
    }

    private companion object {
        const val PREFS_NAME = "yummydroid_settings"
        val revision = MutableStateFlow(0L)
    }
}

val AppSettings.uiLanguage: ContentLanguage
    get() = uiLanguagePreference.resolve(contentLanguage)

fun UiLanguagePreference.resolve(contentLanguage: ContentLanguage): ContentLanguage =
    resolve(contentLanguage, ::deviceLanguageCodes)

fun deviceLanguageCodes(): List<String> {
    // The activity's resources already carry the user's previous app-language override.
    val locales = Resources.getSystem().configuration.locales
    return (0 until locales.size()).mapNotNull { locales[it]?.language }
}

inline fun <reified T> SharedPreferences.getJsonOrNull(key: String): T? {
    return getString(key, null)?.decodeAppJsonOrNull()
}

inline fun <reified T> SharedPreferences.putJson(key: String, value: T) {
    edit {
        putString(key, value.encodeAppJson())
    }
}
