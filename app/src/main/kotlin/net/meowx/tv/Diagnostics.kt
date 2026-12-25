package net.meowx.tv

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Process
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** 老电视能不能用，一页看完：用户拍张照就能反馈。会联网，在后台线程上跑。 */
object Diagnostics {
    enum class Level { OK, WARN, BAD, INFO }
    data class Item(val name: String, val level: Level, val text: String)

    fun run(context: Context, core: CoreClient): List<Item> = listOf(
        Item("系统", Level.INFO, "安卓 ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）· ${Build.MANUFACTURER} ${Build.MODEL}"),
        Item("Linux 内核", Level.INFO, System.getProperty("os.version") ?: "未知"),
        abi(), cpu(), memory(context), dialog(context), consent(context), tun(), clock(core), roots(), https(core),
        ipv6(), network(context), adb(),
    )

    private fun guard(name: String, work: () -> Item): Item =
        runCatching(work).getOrElse { Item(name, Level.WARN, "查不了：${it.message ?: it}") }

    private fun abi() = guard("架构") {
        Item("架构", Level.INFO, "本应用以 ${if (Process.is64Bit()) "64" else "32"} 位运行 · 系统支持 ${Build.SUPPORTED_ABIS.joinToString()}")
    }

    private fun cpu() = guard("处理器") {
        val info = File("/proc/cpuinfo").readText()
        val features = info.lineSequence().firstOrNull { it.startsWith("Features") }.orEmpty().split(' ', '\t')
        val hardware = info.lineSequence().firstOrNull { it.startsWith("Hardware") }?.substringAfter(':')?.trim() ?: Build.HARDWARE
        val aes = "aes" in features
        Item("处理器", if (aes) Level.OK else Level.WARN,
            "$hardware · ${Runtime.getRuntime().availableProcessors()} 核 · ${if (aes) "有" else "没有"} AES 指令")
    }

    private fun memory(context: Context) = guard("内存") {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        val total = memory.totalMem shr 20
        Item("内存", if (total < 1100) Level.WARN else Level.OK,
            "共 $total MB，可用 ${memory.availMem shr 20} MB${if (manager.isLowRamDevice) " · 系统标为低内存设备" else ""}")
    }

    /** 有些固件删了授权弹窗；已经授权过时 prepare 不返回 Intent，直接按包名查 */
    private fun dialog(context: Context) = guard("VPN 授权弹窗") {
        val intent = android.content.Intent().setClassName("com.android.vpndialogs", "com.android.vpndialogs.ConfirmDialog")
        val present = intent.resolveActivity(context.packageManager) != null ||
            runCatching { VpnService.prepare(context)?.resolveActivity(context.packageManager) != null }.getOrDefault(false)
        Item("VPN 授权弹窗", if (present) Level.OK else Level.BAD, if (present) "有" else "系统里没有，要用 ADB 授权")
    }

    private fun consent(context: Context) = guard("VPN 授权") {
        val granted = VpnService.prepare(context) == null
        Item("VPN 授权", if (granted) Level.OK else Level.WARN, if (granted) "已授权" else "还没授权，第一次连接时会问")
    }

    /** 只是线索：有的系统不让应用看 /dev，以能不能连上为准 */
    private fun tun() = guard("TUN 设备") {
        val found = listOf("/dev/tun", "/dev/net/tun").firstOrNull { File(it).exists() }
        Item("TUN 设备", if (found != null) Level.OK else Level.WARN, found ?: "看不到，以实际能否连接为准")
    }

    private fun clock(core: CoreClient) = guard("时钟") {
        val now = System.currentTimeMillis()
        val text = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(now))
        if (now < BuildConfig.BUILD_TIME) return@guard Item("时钟", Level.BAD, "$text，比安装包还早。内核会自己从网络取时间，但最好到系统设置里打开自动校时")
        val offset = runCatching {
            // 明文 HTTP：时间不对时 HTTPS 本来就连不上
            val headers = core.objectOf("fetch", JSONObject().put("url", "http://www.gstatic.com/generate_204").put("timeout_ms", 5000))
                .getJSONObject("headers")
            val date = headers.getJSONArray("date").getString(0)
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(date)!!.time - System.currentTimeMillis()
        }.getOrNull() ?: return@guard Item("时钟", Level.INFO, "$text（没法联网核对）")
        Item("时钟", if (abs(offset) < 30_000) Level.OK else Level.BAD, "$text，与网络时间差 ${offset / 1000} 秒")
    }

    private fun roots() = guard("系统证书") {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val present = store.aliases().asSequence().any {
            (store.getCertificate(it) as? X509Certificate)?.subjectDN?.name?.contains("ISRG Root X1") == true
        }
        Item("系统证书", if (present) Level.OK else Level.WARN,
            if (present) "认 Let's Encrypt" else "不认 Let's Encrypt，联网全部走内核")
    }

    private fun https(core: CoreClient) = guard("内核 HTTPS") {
        val reply = core.objectOf("fetch", JSONObject().put("url", "https://letsencrypt.org/").put("timeout_ms", 10_000))
        val error = reply.optString("error")
        Item("内核 HTTPS", if (error.isEmpty()) Level.OK else Level.BAD, if (error.isEmpty()) "正常（HTTP ${reply.optInt("status")}）" else error)
    }

    private fun ipv6() = guard("IPv6") {
        val built = File("/proc/net/if_inet6").exists()
        Item("IPv6", Level.INFO, if (built) "系统支持" else "系统不支持，只用 IPv4")
    }

    private fun network(context: Context) = guard("网络") {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val physical = manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        } ?: return@guard Item("网络", Level.BAD, "没有联网")
        val kind = manager.getNetworkCapabilities(physical)?.let {
            when {
                it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "网线"
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                else -> "其他"
            }
        } ?: "未知"
        val address = manager.getLinkProperties(physical)?.linkAddresses?.firstOrNull { it.address.address.size == 4 }?.address?.hostAddress
        Item("网络", Level.OK, "$kind · ${address ?: "没有 IPv4 地址"}")
    }

    /** 「一键授权」靠它；关着只是少一条路 */
    private fun adb() = guard("网络 ADB") {
        Item("网络 ADB", Level.INFO, if (LocalAdb.available()) "开着（5555 端口）" else "没开")
    }
}
