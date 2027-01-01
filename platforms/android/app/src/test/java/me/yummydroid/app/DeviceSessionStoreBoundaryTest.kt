package me.yummydroid.app

import android.app.Application
import com.google.android.gms.auth.blockstore.BlockstoreClient
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesResponse
import com.google.android.gms.auth.blockstore.StoreBytesData
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceSessionStoreBoundaryTest {
    private val key = "me.yummydroid.app.device_session_v1"
    private val client = FakeBlockstoreClient()
    private val store = DeviceSessionStore({ true }) { client }

    @Test
    fun writeDisablesCloudBackupAndReturnsTheReportedByteCount() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3)
        assertEquals(2, store.write(bytes))
        assertEquals(key, client.written.key)
        assertContentEquals(bytes, client.written.bytes)
        assertFalse(client.written.shouldBackupToCloud())
    }

    @Test
    fun readRequestsOnlyTheSessionAndPropagatesServiceFailure() = runBlocking {
        assertFailsWith<IOException> { store.read() }
        assertEquals(listOf(key), client.retrieved.keys)
        assertFalse(client.retrieved.retrieveAll)
    }

    @Test
    fun deleteTargetsOnlyTheSessionAndReturnsTheServiceResult() = runBlocking {
        assertFalse(store.delete())
        assertEquals(listOf(key), client.deleted.keys)
        assertFalse(client.deleted.deleteAll)
    }

    private class FakeBlockstoreClient : BlockstoreClient {
        lateinit var written: StoreBytesData
        lateinit var retrieved: RetrieveBytesRequest
        lateinit var deleted: DeleteBytesRequest

        override fun storeBytes(data: StoreBytesData) = Tasks.forResult(2).also { written = data }

        override fun retrieveBytes(request: RetrieveBytesRequest) =
            Tasks.forException<RetrieveBytesResponse>(IOException("Service unavailable")).also { retrieved = request }

        override fun deleteBytes(request: DeleteBytesRequest) = Tasks.forResult(false).also { deleted = request }

        @Deprecated("Use a keyed request")
        override fun retrieveBytes(): Nothing = error("Unexpected unkeyed read")
        override fun isEndToEndEncryptionAvailable(): Nothing = error("Unexpected cloud backup query")
        override fun getApiKey(): Nothing = error("Unexpected API key query")
    }
}
