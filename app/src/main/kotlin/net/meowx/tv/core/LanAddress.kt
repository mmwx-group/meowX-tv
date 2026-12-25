package net.meowx.tv.core

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

/** 手机、电脑要能直接连到电视：取物理网络的 IPv4，不是 VPN 的。没连局域网时是空串 */
internal fun ConnectivityManager.lanAddress(): String {
    @Suppress("DEPRECATION") val networks = allNetworks
    return networks.filter { getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true }
        .flatMap { getLinkProperties(it)?.linkAddresses.orEmpty() }.map { it.address }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress.orEmpty()
}
