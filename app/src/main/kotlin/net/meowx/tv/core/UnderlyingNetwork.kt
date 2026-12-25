package net.meowx.tv.core

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * 跟踪 VPN 底下的物理网络（待机唤醒、网线换 Wi-Fi），变了就让内核重绑。
 *
 * 思路同 meowX-android 的 UnderlyingNetworkTracker，但那边最低安卓 9。registerDefaultNetworkCallback 是 API 24 起才有，
 * 而且 VPN 建好后默认网络就是 VPN 自己，所以这里统一按「能上网、不是 VPN」登记，在符合的网络里自己挑，见 [score]。
 */
internal class UnderlyingNetwork(private val service: VpnService, private val changed: (Network) -> Unit) {
    private val cm = service.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val alive = linkedSetOf<Network>()   // 只在主线程上读写
    private var current: Network? = null
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { handler.post { alive += network; pick() } }
        // 老系统上 onAvailable 那一刻可能还查不到类型，等这个回调再挑一次
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { handler.post { alive += network; pick() } }
        override fun onLost(network: Network) { handler.post { alive -= network; pick() } }
    }

    private fun pick() {
        if (!registered) return
        val best = best(alive) ?: run {
            current = null   // 断网：等下一个网络。回来的即使是同一个 Wi-Fi 也是新的 Network
            return
        }
        if (best == current) return
        current = best
        runCatching { service.setUnderlyingNetworks(arrayOf(best)) }
        changed(best)
    }

    private fun best(networks: Collection<Network>): Network? {
        val usable = networks.filter(::usable)
        val top = usable.maxOfOrNull(::score) ?: return null
        // 分数一样就留在现在这个：换一次网，正在放的片子就要断一次
        return usable.firstOrNull { it == current && score(it) == top } ?: usable.first { score(it) == top }
    }

    /**
     * 先看系统有没有验证过它能上网，再看类型（网线 > Wi-Fi > 其他）。只看类型会从通的 Wi-Fi 切到插着却没网的网线。
     * 国内系统的验证地址常被墙，那时大家都没验证过，照样按类型挑。
     */
    private fun score(network: Network): Int {
        val caps = cm.getNetworkCapabilities(network) ?: return -1
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 2
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
            else -> 0
        }
        return kind + if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 10 else 0
    }

    private fun usable(network: Network): Boolean {
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** 建隧道前调：那时 activeNetwork 还是物理网络。 */
    fun now(): Network? = cm.activeNetwork?.takeIf(::usable) ?: best(cm.allNetworks.toList())

    fun start(initial: Network) {
        handler.post {
            if (registered) return@post
            current = initial
            alive += initial
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            registered = runCatching { cm.registerNetworkCallback(request, callback) }
                .onFailure { Log.e(TAG, "register network callback: ${it.message}") }.isSuccess
        }
    }

    fun stop() {
        handler.post {
            if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
            registered = false
            alive.clear()
            current = null
        }
    }
}
