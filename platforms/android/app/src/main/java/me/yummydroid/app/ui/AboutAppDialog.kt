package me.yummydroid.app.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import me.yummydroid.app.BuildConfig
import me.yummydroid.app.R

internal val androidBuildInfo = ClientBuildInfo(
    version = BuildConfig.VERSION_NAME,
    system = "Android API ${Build.VERSION.SDK_INT}",
    buildNumber = BuildConfig.VERSION_CODE,
)

@Composable
internal fun AboutAppDialog(
    autoCheckUpdates: Boolean,
    onAutoCheckChange: (Boolean) -> Unit,
    onCheckForUpdates: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    ClientAboutDialog(
        build = androidBuildInfo,
        onDismiss = onDismiss,
        wordmark = painterResource(R.drawable.app_wordmark),
        updates = if (BuildConfig.UI_PREVIEW) null else ClientAboutUpdates(
            check = onCheckForUpdates,
            automatic = SettingsToggle(autoCheckUpdates, onAutoCheckChange),
            prefetch = rememberUpdatePrefetch(),
        ),
    )
}
