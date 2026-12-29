package me.yummydroid.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.runtime.Composable

// Browser account settings only. There is deliberately no account, token or return URL in this link.
internal const val YUMMY_ID_ACCOUNT_URL = "https://auth.yummyid.me/account"

@Composable
internal fun YummyIdAccountRow(
    subtitle: String,
    enabled: Boolean = true,
    preferred: Boolean = false,
    onOpen: (String) -> Unit,
) {
    DialogMenuRow(
        icon = Icons.AutoMirrored.Filled.OpenInNew,
        label = "YummyID",
        subtitle = subtitle,
        enabled = enabled,
        preferred = preferred,
        onClick = { onOpen(YUMMY_ID_ACCOUNT_URL) },
    )
}
