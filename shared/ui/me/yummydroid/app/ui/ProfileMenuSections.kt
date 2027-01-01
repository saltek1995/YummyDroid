package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import me.yummydroid.app.R
import me.yummydroid.app.data.UserProfile

internal enum class ProfileMenuEntry(val area: ProfileArea? = null) {
    Me(ProfileArea.Me),
    Library(ProfileArea.Library),
    Subscriptions,
    Notifications,
    Messages(ProfileArea.Messages),
    Friends(ProfileArea.Friends),
    Edit(ProfileArea.Edit),
    Password(ProfileArea.Password),
    Pairing(ProfileArea.Pairing),
    SignIn,
    Accounts(ProfileArea.Accounts),
    SignOut,
}

internal val ProfileArea.menuEntry: ProfileMenuEntry?
    get() = ProfileMenuEntry.entries.singleOrNull { it.area == this }

internal enum class ProfilePairing { ScanCode, ShowCode }

internal data class ProfileMenuModel(
    val profile: UserProfile?,
    val pairing: ProfilePairing? = null,
    val offline: Boolean = false,
) {
    val showPairing = !offline && when (pairing) {
        ProfilePairing.ScanCode -> profile != null
        ProfilePairing.ShowCode -> profile == null
        null -> false
    }

    val shortcuts = buildList {
        if (profile == null) return@buildList
        add(ProfileMenuEntry.Library)
        if (!offline) add(ProfileMenuEntry.Subscriptions)
        add(ProfileMenuEntry.Notifications)
        if (!offline) {
            add(ProfileMenuEntry.Messages)
            add(ProfileMenuEntry.Friends)
        }
    }

    val account = if (profile != null && !offline) listOf(ProfileMenuEntry.Edit, ProfileMenuEntry.Password) else emptyList()

    val session = buildList {
        if (showPairing) add(ProfileMenuEntry.Pairing)
        if (!offline && profile == null) add(ProfileMenuEntry.SignIn)
        if (!offline) add(ProfileMenuEntry.Accounts)
        if (profile != null) add(ProfileMenuEntry.SignOut)
    }

    fun available(entry: ProfileMenuEntry): Boolean =
        entry in shortcuts || entry in account || entry in session ||
            (entry == ProfileMenuEntry.Me && !offline && profile != null)

    fun preferred(entry: ProfileMenuEntry?): ProfileMenuEntry? = when {
        entry == null && !offline -> null
        entry != null && available(entry) -> entry
        entry == ProfileMenuEntry.Pairing && !offline -> session.first()
        else -> shortcuts.firstOrNull() ?: session.firstOrNull()
    }
}

@Composable
internal fun profileUserLabel(): String = uiText(R.string.ui_user)

@Composable
internal fun profileMenuTitle(profile: UserProfile?): String =
    uiText(if (profile == null) R.string.ui_account else R.string.ui_profile_eb0b9b)

@Composable
private fun ProfileMenuItem(
    item: ProfileMenuEntry,
    menu: ProfileMenuModel,
    focused: ProfileMenuEntry?,
    enabled: Boolean,
    onOpen: (ProfileMenuEntry) -> Unit,
) {
    val profile = menu.profile
    @Composable
    fun Row(icon: ImageVector, label: String, badge: String? = null) {
        DialogMenuRow(icon, label, badge = badge, preferred = focused == item, enabled = enabled) { onOpen(item) }
    }

    when (item) {
        ProfileMenuEntry.Library -> Row(Icons.Default.Bookmarks, uiText(R.string.ui_library))
        ProfileMenuEntry.Subscriptions -> Row(Icons.Default.Subscriptions, uiText(R.string.ui_subscriptions))
        ProfileMenuEntry.Notifications -> Row(Icons.Default.Notifications, uiText(R.string.ui_notifications),
            if (menu.offline) null else profile?.unreadNotifications?.notificationBadgeText())
        ProfileMenuEntry.Messages -> Row(Icons.Default.Forum, uiText(R.string.community_messages),
            profile?.unreadMessages?.notificationBadgeText())
        ProfileMenuEntry.Friends -> Row(Icons.Default.Groups, uiText(R.string.people_friends))
        ProfileMenuEntry.Edit -> Row(Icons.Default.Edit, uiText(R.string.edit_my_profile))
        ProfileMenuEntry.Password -> Row(Icons.Default.Lock, uiText(R.string.change_password_title))
        ProfileMenuEntry.Pairing -> {
            val label = if (profile == null) R.string.tv_pairing_receive else R.string.tv_pairing_send
            Row(Icons.Default.QrCode, uiText(label))
        }
        ProfileMenuEntry.SignIn -> Row(Icons.Default.Lock, uiText(R.string.profile_password_login))
        ProfileMenuEntry.Accounts -> {
            val short = profile != null && !menu.showPairing
            Row(Icons.Default.SwitchAccount,
                uiText(if (short) R.string.saved_accounts_short_title else R.string.saved_accounts_title))
        }
        ProfileMenuEntry.SignOut -> Row(Icons.AutoMirrored.Filled.Logout, uiText(R.string.ui_sign_out))
        ProfileMenuEntry.Me -> {
            val viewer = checkNotNull(profile)
            Box(Modifier.navigationEntryFocus(focused == item && enabled)) {
                ProfileIdentity(
                    viewer.id, viewer.nickname, viewer.avatarUrl, description = viewer.about, compact = true,
                    actionCaption = uiText(R.string.activity_open_profile), openLabel = uiText(R.string.social_my_page),
                    onOpen = if (enabled) ({ onOpen(item) }) else null,
                )
            }
        }
    }
}

@Composable
internal fun ProfileMenuSections(
    menu: ProfileMenuModel,
    preferred: ProfileMenuEntry?,
    onOpen: (ProfileMenuEntry) -> Unit,
    enabled: Boolean = true,
    signInNotice: String? = null,
    error: String? = null,
    onOpenSite: (() -> Unit)? = null,
    onYummyId: ((String) -> Unit)? = null,
    preferYummyId: Boolean = false,
    accountNotice: @Composable () -> Unit = {},
    showError: @Composable (String) -> Unit = { ProfileError(it) },
) {
    val profile = menu.profile
    val focused = menu.preferred(preferred)

    val entry: @Composable (ProfileMenuEntry) -> Unit = { ProfileMenuItem(it, menu, focused, enabled, onOpen) }

    if (menu.offline) {
        OfflineProfileMenu(menu, accountNotice, entry)
        return
    }

    if (profile == null) {
        Text(signInNotice ?: uiText(R.string.ui_you_are_not_signed_in))
        error?.let { showError(it) }
        for (item in menu.session) entry(item)
        return
    }

    entry(ProfileMenuEntry.Me)
    accountNotice()
    if (profile.banned) showError(uiText(R.string.ui_the_account_is_blocked_on_the_site))
    ProfileMenuDivider()
    ProfileMenuGrid(ProfileMenuLayout.Shortcuts) {
        for (item in menu.shortcuts) entry(item)
        if (onOpenSite != null) {
            DialogMenuRow(Icons.AutoMirrored.Filled.OpenInNew, uiText(R.string.social_site_profile),
                enabled = enabled, onClick = onOpenSite)
        }
    }
    ProfileAccountMenu(menu, enabled, onYummyId, preferYummyId, entry) { error?.let { showError(it) } }
}

@Composable
private fun OfflineProfileMenu(
    menu: ProfileMenuModel,
    accountNotice: @Composable () -> Unit,
    entry: @Composable (ProfileMenuEntry) -> Unit,
) {
    val profile = menu.profile
    if (profile == null) {
        Text(uiText(R.string.ui_you_are_not_signed_in))
        return
    }
    Text(profile.nickname, style = MaterialTheme.typography.titleMedium)
    accountNotice()
    DialogMenuDivider()
    for (item in menu.shortcuts) entry(item)
    if (menu.session.isNotEmpty()) DialogMenuDivider()
    for (item in menu.session) entry(item)
}

@Composable
private fun ProfileAccountMenu(
    menu: ProfileMenuModel,
    enabled: Boolean,
    onYummyId: ((String) -> Unit)?,
    preferYummyId: Boolean,
    entry: @Composable (ProfileMenuEntry) -> Unit,
    error: @Composable () -> Unit,
) {
    ProfileMenuDivider()
    Text(
        uiText(R.string.ui_account), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
    )
    ProfileMenuGrid { for (item in menu.account) entry(item) }
    if (onYummyId != null) {
        YummyIdAccountRow(uiText(R.string.yummy_id_sessions), enabled, preferYummyId, onYummyId)
    }
    error()
    ProfileMenuDivider()
    ProfileMenuGrid { for (item in menu.session.take(2)) entry(item) }
    for (item in menu.session.drop(2)) entry(item)
}
