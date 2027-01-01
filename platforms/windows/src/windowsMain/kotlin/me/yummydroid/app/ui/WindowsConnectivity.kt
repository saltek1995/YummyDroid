package me.yummydroid.app.ui

import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Enumeration

internal object WindowsConnectivity {
    private val hint by lazy {
        try {
            NativeLibrary.getInstance("iphlpapi").getFunction("GetNetworkConnectivityHint")
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    fun available(): Boolean {
        // NL_NETWORK_CONNECTIVITY_HINT contains two 32-bit enums followed by three BOOLEANs.
        val level = hint?.let { read ->
            Memory(12L).use { buffer ->
                if (read.invokeInt(arrayOf(buffer)) == 0) buffer.getInt(0) else null
            }
        }
        return hasInternet(level) { interfaceAvailable() }
    }

    internal fun interfaceAvailable(
        interfaces: () -> Enumeration<NetworkInterface>? = NetworkInterface::getNetworkInterfaces,
    ): Boolean = try {
        interfaces()?.asSequence()?.any {
            it.isUp && !it.isLoopback && it.inetAddresses.hasMoreElements()
        } == true
    } catch (_: SocketException) {
        false
    }

    internal fun hasInternet(level: Int?, interfaceAvailable: () -> Boolean): Boolean = when (level) {
        1 -> false // NetworkConnectivityLevelHintNone
        3 -> true // NetworkConnectivityLevelHintInternetAccess
        // A disabled Windows connectivity probe or a VPN can also report local access only.
        // Leave the final reachability check to the shared site resolver.
        else -> interfaceAvailable()
    }
}
