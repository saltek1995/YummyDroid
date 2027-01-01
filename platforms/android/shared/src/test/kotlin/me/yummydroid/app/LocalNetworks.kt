package me.yummydroid.app

import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Parcel
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@Implements(ConnectivityManager::class)
internal class LocalNetworks {
    private val capabilities = linkedMapOf<Network, NetworkCapabilities>()
    private val links = mutableMapOf<Network, LinkProperties>()
    val checked = mutableListOf<Network>()
    val inspectedLinks = mutableListOf<Network>()
    var active: Network? = null

    fun add(vararg transports: Int, addresses: List<LinkAddress>? = null): Network {
        val network = ShadowNetwork.newInstance(100 + capabilities.size)
        val caps = ShadowNetworkCapabilities.newInstance()
        for (transport in transports) shadowOf(caps).addTransportType(transport)
        capabilities[network] = caps
        if (addresses != null) links[network] = LinkProperties().apply { setLinkAddresses(addresses) }
        return network
    }

    @Implementation fun getActiveNetwork(): Network? = active
    @Implementation fun getAllNetworks(): Array<Network> = capabilities.keys.toTypedArray()

    @Implementation fun getNetworkCapabilities(network: Network): NetworkCapabilities? {
        checked += network
        return capabilities[network]
    }

    @Implementation fun getLinkProperties(network: Network): LinkProperties? {
        inspectedLinks += network
        return links[network]
    }
}

internal fun ipv4(a: Int, b: Int, c: Int, d: Int, prefix: Int = 24) =
    linkAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()), prefix)

// API 35 exposes LinkAddress via its Parcelable creator.
internal fun linkAddress(address: ByteArray, prefix: Int): LinkAddress {
    val parcel = Parcel.obtain()
    try {
        parcel.writeByteArray(address)
        parcel.writeInt(prefix)
        parcel.writeInt(0) // flags
        parcel.writeInt(0) // scope
        parcel.writeLong(-1L) // deprecation time
        parcel.writeLong(-1L) // expiration time
        parcel.setDataPosition(0)
        return LinkAddress.CREATOR.createFromParcel(parcel)
    } finally {
        parcel.recycle()
    }
}
