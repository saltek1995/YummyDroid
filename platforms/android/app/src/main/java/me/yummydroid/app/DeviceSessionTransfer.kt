package me.yummydroid.app

import android.app.KeyguardManager
import android.content.Context
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import com.google.android.gms.auth.blockstore.StoreBytesData
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.SessionTransfer
import me.yummydroid.app.data.SessionTransferStore

internal fun deviceSessionTransfer(context: Context): SessionTransfer {
    val app = context.applicationContext
    return SessionTransfer(
        DeviceSessionStore(app),
        app.getSharedPreferences("yummydroid_session_transfer", Context.MODE_PRIVATE),
    )
}

private class DeviceSessionStore(private val app: Context) : SessionTransferStore {
    private val client by lazy {
        check(GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) == ConnectionResult.SUCCESS)
        Blockstore.getClient(app)
    }

    override suspend fun isProtected(): Boolean = withTimeout(TIMEOUT_MS) {
        app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true &&
            client.isEndToEndEncryptionAvailable().await()
    }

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
