package net.meowx.tv.core

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface

/** 手机、电脑要能直接连到电视：取物理网络的 IPv4，不是 VPN 的。没连局域网时是空串 */
internal fun ConnectivityManager.lanAddress(): String {
    @Suppress("DEPRECATION") val networks = allNetworks
    if (networks.isEmpty() && Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1) return legacyEthernetAddress()
    return networks.filter { getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true }
        .flatMap { getLinkProperties(it)?.linkAddresses.orEmpty() }.map { it.address }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress.orEmpty()
}

// 有些安卓 6、7 系统没有 EthernetService，网线能用，ConnectivityManager 却没有任何网络。
// 只认启用的物理以太网口，不能把隧道、热点或回环地址画进二维码。
private val ethernet = Regex("eth[0-9]+")
private fun legacyEthernetAddress(): String = runCatching {
    NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
        .filter { ethernet.matches(it.name) && it.isUp && !it.isVirtual && !it.isLoopback && !it.isPointToPoint }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
}.getOrNull().orEmpty()
