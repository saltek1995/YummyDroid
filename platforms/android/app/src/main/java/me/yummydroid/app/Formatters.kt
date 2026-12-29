package me.yummydroid.app

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.util.Log
import androidx.annotation.StringRes
import java.util.Locale
import me.yummydroid.app.data.ContentLanguage

// AppLog
object AppLog {
    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(tag, message)
        }
    }

    fun w(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.w(tag, message)
        }
    }

    fun w(tag: String, message: String, throwable: Throwable) {
        if (BuildConfig.DEBUG) {
            Log.w(tag, message, throwable)
        }
    }
}

// LocalizedResources
internal fun Context.localizedString(@StringRes resId: Int, language: ContentLanguage): String {
    return localizedConfigurationContext(language).getString(resId)
}

internal fun Context.localizedString(
    @StringRes resId: Int,
    language: ContentLanguage,
    vararg formatArgs: Any,
): String {
    return localizedConfigurationContext(language).getString(resId, *formatArgs)
}

internal fun Context.localizedConfigurationContext(language: ContentLanguage): Context {
    val configuration = Configuration(resources.configuration)
    configuration.setLocales(LocaleList(language.locale))
    return createConfigurationContext(configuration)
}
