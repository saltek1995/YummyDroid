package me.yummydroid.app

import android.app.KeyguardManager
import android.content.Context
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.android.gms.auth.blockstore.BlockstoreClient
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import com.google.android.gms.auth.blockstore.StoreBytesData
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.SessionTransfer
import me.yummydroid.app.data.SessionTransferException
import me.yummydroid.app.data.SessionTransferException.Reason
import me.yummydroid.app.data.SessionTransferStore

internal fun deviceSessionTransfer(context: Context): SessionTransfer {
    val app = context.applicationContext
    return SessionTransfer(
        DeviceSessionStore(
            screenLock = { app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true },
            createClient = {
                requireTransferServices(GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app))
                Blockstore.getClient(app)
            },
        ),
        app.getSharedPreferences("yummydroid_session_transfer", Context.MODE_PRIVATE),
    )
}

internal fun requireTransferServices(status: Int) {
    val failure = when (status) {
        ConnectionResult.SUCCESS -> return
        ConnectionResult.SERVICE_MISSING -> Reason.ServicesMissing
        ConnectionResult.SERVICE_DISABLED -> Reason.ServicesDisabled
        ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> Reason.ServicesOutdated
        else -> Reason.Unavailable
    }
    throw SessionTransferException(failure)
}

internal class DeviceSessionStore(
    private val screenLock: () -> Boolean,
    createClient: () -> BlockstoreClient,
) : SessionTransferStore {
    private val client by lazy(createClient)

    // Block Store's E2EE availability flag describes cloud backup only. This entry is device-only.
    override suspend fun isProtected(): Boolean = screenLock()

    override suspend fun write(bytes: ByteArray): Int {
        val request = StoreBytesData.Builder()
            .setKey(KEY)
            .setBytes(bytes)
            .setShouldBackupToCloud(false)
            .build()
        return client.storeBytes(request).await()
    }

    override suspend fun read(): ByteArray? = withTimeout(TIMEOUT_MS) {
        val request = RetrieveBytesRequest.Builder().setKeys(listOf(KEY)).build()
        client.retrieveBytes(request).await().blockstoreDataMap[KEY]?.bytes
    }

    override suspend fun delete(): Boolean = withTimeout(TIMEOUT_MS) {
        client.deleteBytes(DeleteBytesRequest.Builder().setKeys(listOf(KEY)).build()).await()
    }

    private companion object {
        const val KEY = "me.yummydroid.app.device_session_v1"
        const val TIMEOUT_MS = 5_000L
    }
}
