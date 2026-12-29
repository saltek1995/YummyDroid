package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalWindowInfo
import java.io.File
import kotlin.io.encoding.Base64
import me.yummydroid.app.data.SocialDraftStorage

internal fun desktopSocialDrafts(
    root: File,
    protection: DesktopAccountProtection = desktopPlatform.accountProtection,
): SocialDrafts = SocialDrafts(
    SocialDraftStorage(
        File(root, "social-drafts-v1"),
        encrypt = { text ->
            val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
            try {
                Base64.encode(protection.protect(bytes))
            } finally {
                bytes.fill(0)
            }
        },
        decrypt = { encoded ->
            val bytes = protection.unprotect(Base64.decode(encoded))
            try {
                bytes.decodeToString(throwOnInvalidSequence = true)
            } finally {
                bytes.fill(0)
            }
        },
    ),
)

@Composable
internal fun SocialDraftLifecycle(editor: SocialDraftEditor) {
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(editor, focused) {
        if (!focused) editor.flush()
    }
}
