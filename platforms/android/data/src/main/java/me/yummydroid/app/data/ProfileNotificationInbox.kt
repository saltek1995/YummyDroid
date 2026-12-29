package me.yummydroid.app.data

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

suspend fun YummyAnimeRepository.getProfileNotificationPage(
    profileId: Long,
    offset: Int,
    limit: Int,
): ProfileNotificationPage = withNotificationSession(profileId) { token ->
    api.viewerNotificationPage(profileId, token, offset, limit)
}

suspend fun YummyAnimeRepository.markProfileNotificationReadForViewer(profileId: Long, notificationId: Long) {
    withNotificationSession(profileId) { token -> check(api.markProfileNotificationRead(notificationId, token)) }
}

suspend fun YummyAnimeRepository.markAllProfileNotificationsReadForViewer(profileId: Long) {
    withNotificationSession(profileId) { token -> check(api.markProfileNotificationsRead(token)) }
}

private suspend fun <T> YummyAnimeRepository.withNotificationSession(
    profileId: Long,
    action: suspend (String) -> T,
): T = withContext(Dispatchers.IO) {
    val session = authStorage?.readSession()?.takeIf { it.profile.id == profileId }
        ?: throw IOException("Account session changed. Please retry.")
    val result = action(session.token)
    currentCoroutineContext().ensureActive()
    if (!authStorage.withSession(session) {}) throw IOException("Account session changed. Please retry.")
    result
}

class ProfileNotificationCache internal constructor(
    private val directory: File,
    private val auth: AuthStorage,
    private val cipher: AuthTokenCipher,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, auth: AuthStorage = AuthStorage(context)) : this(
        File(context.applicationContext.cacheDir, "profile-notifications"), auth, AuthTokenCipher(),
    )

    suspend fun save(
        profileId: Long,
        notifications: List<SiteNotification>,
        update: ProfileNotificationUpdate = ProfileNotificationUpdate.Complete,
    ) = withContext(Dispatchers.IO) {
        val session = auth.readSession()?.takeIf { it.profile.id == profileId } ?: return@withContext
        val rows = update.offlineNotifications(notifications) { read(profileId)?.notifications }
        val encoded = cipher.encrypt(CachedProfileNotifications(profileId, now(), rows).encodeAppJson())
        directory.mkdirs()
        val temporary = File.createTempFile("inbox-", ".tmp", directory)
        try {
            temporary.writeText(encoded)
            val context = currentCoroutineContext()
            context.ensureActive()
            auth.withSession(session) {
                context.ensureActive()
                file(profileId).replaceAtomicallyWith(temporary)
            }
        } finally {
            temporary.delete()
        }
        Unit
    }

    suspend fun read(profileId: Long): CachedProfileNotifications? = withContext(Dispatchers.IO) {
        try {
            val session = auth.readSession()?.takeIf { it.profile.id == profileId } ?: return@withContext null
            val source = file(profileId)
            if (source.length() !in 1..MAX_BYTES) return@withContext null
            val snapshot = cipher.decrypt(source.readText()).decodeAppJsonOrNull<CachedProfileNotifications>()
                ?: return@withContext null
            currentCoroutineContext().ensureActive()
            snapshot.takeIf {
                it.profileId == profileId && it.savedAtMs > 0 && it.notifications.size <= MAX_CACHED_NOTIFICATIONS &&
                    auth.withSession(session) {}
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Missing credentials, an evicted file or an invalid snapshot must not expose another account.
        }
    }

    private fun file(profileId: Long) = File(directory, "$profileId.inbox")

    private companion object {
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}
