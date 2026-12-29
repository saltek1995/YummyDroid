package me.yummydroid.app

import com.google.android.gms.common.ConnectionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.SessionTransferException
import me.yummydroid.app.data.SessionTransferException.Reason

class DeviceSessionTransferTest {
    @Test
    fun deviceLockDoesNotDependOnCloudBackupAndIsCheckedEachTime() = runBlocking {
        var locked = true
        val store = DeviceSessionStore({ locked }) { error("Screen lock must not query cloud availability") }
        assertTrue(store.isProtected())
        locked = false
        assertFalse(store.isProtected())
    }

    @Test
    fun servicesErrorsTellTheUserWhichPrerequisiteCanBeFixed() {
        requireTransferServices(ConnectionResult.SUCCESS)
        for ((status, reason) in listOf(
            ConnectionResult.SERVICE_MISSING to Reason.ServicesMissing,
            ConnectionResult.SERVICE_DISABLED to Reason.ServicesDisabled,
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED to Reason.ServicesOutdated,
            ConnectionResult.SERVICE_INVALID to Reason.Unavailable,
        )) {
            val failure = assertFailsWith<SessionTransferException> { requireTransferServices(status) }
            assertEquals(reason, failure.reason)
        }
    }
}
