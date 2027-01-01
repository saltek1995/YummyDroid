package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii

internal val UserProfile.toolbarUnreadCount: Int
    get() = unreadNotifications.coerceIn(0, 100) + unreadMessages.coerceIn(0, 100)

@Composable
internal fun ProfileIdentity(
    id: Long,
    nickname: String,
    avatarUrl: String,
    description: String = "",
    lastOnline: String? = null,
    openLabel: String? = null,
    actionCaption: String? = null,
    compact: Boolean = false,
    onOpen: (() -> Unit)? = null,
) {
    val link = if (onOpen == null) Modifier else Modifier
        .dpadClickable(YummyRadii.actionShape, true, onClick = onOpen)
        .semantics(mergeDescendants = true) { role = Role.Button }
    Row(
        modifier = Modifier.fillMaxWidth().then(link).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
    ) {
        ProfileAvatar(avatarUrl, compact)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp),
        ) {
            val name = nickname.ifBlank { profileUserLabel() }
            val identifier = @Composable {
                Text("ID: $id", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (compact) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    identifier()
                }
            } else {
                Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                identifier()
            }
            ProfileDetails(lastOnline, description, compact, actionCaption.takeIf { onOpen != null })
        }
        if (onOpen != null) Icon(Icons.Default.ChevronRight, openLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProfileAvatar(avatarUrl: String, compact: Boolean) {
    Box(
        modifier = Modifier
            .size(if (compact) 48.dp else 72.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (avatarUrl.isBlank()) {
            Icon(
                Icons.Default.AccountCircle,
                contentDescription = null,
                modifier = Modifier.size(if (compact) 30.dp else 44.dp),
            )
        } else {
            PosterImage(
                url = avatarUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ProfileDetails(lastOnline: String?, description: String, compact: Boolean, actionCaption: String?) {
    if (lastOnline != null) Text(
        lastOnline, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (description.isNotBlank()) Text(
        description, maxLines = 2, overflow = TextOverflow.Ellipsis,
        style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        color = if (compact) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
    if (actionCaption != null) {
        Text(actionCaption, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}
