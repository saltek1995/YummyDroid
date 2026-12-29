package me.yummydroid.app

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.GitHubUpdateChecker
import okhttp3.Dns
import okhttp3.OkHttpClient

private const val WORK_NAME = "yummydroid_update_prefetch"
private const val KEY_ENABLED = "enabled"

internal class UpdatePrefetchPreference(
    private val preferences: SharedPreferences,
    private val preview: Boolean,
    private val schedule: (Boolean) -> Unit,
) {
    var enabled: Boolean
        get() = !preview && preferences.getBoolean(KEY_ENABLED, false)
        set(value) {
            val optIn = value && !preview
            preferences.edit { putBoolean(KEY_ENABLED, optIn) }
            schedule(optIn)
        }
}

internal fun Context.updatePrefetchPreference() = UpdatePrefetchPreference(
    applicationContext.getSharedPreferences(WORK_NAME, Context.MODE_PRIVATE),
    BuildConfig.UI_PREVIEW,
) { enabled ->
    val manager = WorkManager.getInstance(applicationContext)
    if (enabled) {
        val work = PeriodicWorkRequestBuilder<UpdatePrefetchWorker>(12, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .build()
        manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, work)
    } else {
        manager.cancelUniqueWork(WORK_NAME)
    }
}

// An unmetered mobile connection can satisfy the WorkManager constraint.
internal fun allowsPrefetchTransport(wifi: Boolean, ethernet: Boolean, cellular: Boolean, unmetered: Boolean): Boolean =
    unmetered && !cellular && (wifi || ethernet)

private fun ConnectivityManager.prefetchNetwork(): Network? {
    val network = activeNetwork ?: return null
    val capabilities = getNetworkCapabilities(network) ?: return null
    if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
        !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    ) return null
    return network.takeIf {
        allowsPrefetchTransport(
            wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            ethernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            cellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            unmetered = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }
}

// Pin DNS and sockets to the checked network, including redirects and connection retries.
private fun OkHttpClient.Builder.onNetwork(network: Network) = socketFactory(network.socketFactory)
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
    })
    .build()

class UpdatePrefetchWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val preference = context.updatePrefetchPreference()
        if (!preference.enabled) return@withContext Result.success()
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@withContext Result.success()
        val network = manager.prefetchNetwork() ?: return@withContext Result.success()
        fun checkPolicy() {
            if (!preference.enabled || manager.prefetchNetwork() != network) {
                throw IOException("Update prefetch no longer allowed")
            }
        }

        try {
            UpdateDownloadService.prefetchIfIdle {
                checkPolicy()
                val metadataClient = OkHttpClient.Builder()
                    .callTimeout(20, TimeUnit.SECONDS)
                    .followRedirects(false)
                    .onNetwork(network)
                val info = GitHubUpdateChecker(client = metadataClient).latestRelease()
                if (!allowsUpdate(info.version, info.prerelease)) return@prefetchIfIdle
                context.prepareUpdateApk(
                    UpdateApk(info),
                    client = updateApkClient.newBuilder().onNetwork(network),
                    checkPolicy = ::checkPolicy,
                )
            }
            Result.success()
        } catch (_: UpdateVerificationException) {
            // Repeating the same transfer cannot fix a mismatched release or signing certificate.
            Result.success()
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            // A periodic task will run again even after the bounded retries are exhausted.
            if (preference.enabled && runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}
