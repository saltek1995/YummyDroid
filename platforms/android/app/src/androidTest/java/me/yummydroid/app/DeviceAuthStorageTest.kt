package me.yummydroid.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

internal fun isolatedAuthContext(name: String): Context {
    val prefix = "android_test_${name}_"
    return object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences(prefix + name, mode)

        override fun deleteSharedPreferences(name: String): Boolean =
            super.deleteSharedPreferences(prefix + name)
    }
}

@RunWith(AndroidJUnit4::class)
class DeviceAuthStorageTest {
    @Test
    fun keystoreMigratesLegacyCredentialsAndReopensSavedSessionsUntilLogout() {
        val context = isolatedAuthContext("device_auth")
        val prefs = context.getSharedPreferences("yummydroid_auth", Context.MODE_PRIVATE)
        val profile = UserProfile(42, "fixture", "")
        val storage = AuthStorage(context)
        fun reopen() = AuthStorage(isolatedAuthContext("device_auth"))

        try {
            assertTrue(prefs.edit().clear().commit())
            assertNull(storage.readToken())
            assertNull(storage.readProfile())
            assertTrue(
                prefs.edit().putString("access_token", "legacy-fixture")
                    .putLong("profile_id", profile.id)
                    .putString("profile_nickname", profile.nickname)
                    .commit(),
            )
            assertEquals("legacy-fixture", storage.readToken())
            assertFalse(prefs.contains("access_token"))
            assertTrue(prefs.contains("access_token_aes_gcm_v1"))
            assertFalse(prefs.all.containsValue("legacy-fixture"))
            assertEquals("legacy-fixture", reopen().readToken())
            assertEquals(profile, reopen().readProfile())

            storage.saveSession("new-fixture", profile)
            assertFalse(prefs.contains("access_token"))
            assertFalse(prefs.all.containsValue("new-fixture"))
            assertEquals("new-fixture", reopen().readToken())
            assertEquals(profile, reopen().readProfile())

            reopen().clear()
            assertTrue(prefs.all.isEmpty())
            assertNull(storage.readToken())
            assertNull(reopen().readToken())
            assertNull(reopen().readProfile())
        } finally {
            context.deleteSharedPreferences("yummydroid_auth")
        }
    }
}
