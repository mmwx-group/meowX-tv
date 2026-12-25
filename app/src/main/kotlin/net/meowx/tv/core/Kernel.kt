package net.meowx.tv.core

import android.app.ActivityManager
import android.content.Context
import android.util.Base64
import android.util.Log
import com.meowx.rustcore.RustCore
import net.meowx.tv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** 一次直连请求的应答；头名小写 */
internal class Reply(val text: String, private val headers: JSONObject) {
    fun header(name: String): String = headers.optJSONArray(name)?.optString(0).orEmpty().trim()
}

/**
 * Rust 内核的控制面：改运行配置、选节点、测延迟、代发网络请求。只在内核进程里用。
 * 换内核（mihomo fork 的动作名基本相同）只需要换掉这一层与 TvVpnService 里起隧道的部分。
 */
/** 联网失败时内核给的是英文的系统原文：常见的几种换成看得懂的话，原文进日志；其余原样 */
private fun plain(error: String): String {
    fun has(vararg parts: String) = parts.any { error.contains(it, ignoreCase = true) }
    val text = when {
        has("lookup address", "No address associated") -> "找不到这个地址，请检查有没有打错，以及电视能不能上网"
        has("直连服务失败", "Connection refused", "unreachable") -> "连不上服务器，请检查地址、端口和电视的网络"
        has("timed out", "deadline has elapsed") -> "连接超时，请检查地址和电视的网络"
        has("certificate verify failed", "CERTIFICATE_VERIFY_FAILED") -> "服务器的证书没有通过验证，请核对地址与电视时间"
        has("TLS") -> "和服务器建立加密连接失败。服务器没有用 HTTPS 的话，地址要写全 http://"
        else -> return error
    }
    Log.w(TAG, error)
    return text
}

internal class Kernel(private val context: Context) {
    private val home: File = context.filesDir
    private val running = File(home, "config.yaml")
    /** FileObserver 用：内核后台更新完规则集 / 节点集会放下这个标记，隧道要重新装载 */
    val reloadMarker = "rust-provider-reload"
    /** 1 GB 级的盒子：内核用小缓冲、少线程 */
    val lowMemory: Boolean = context.getSystemService(ActivityManager::class.java).let { manager ->
        manager.isLowRamDevice || ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem < 1200L shl 20
    }

    @Volatile private var ready = false
    private var raw: JSONObject? = null

    /** 内核的回答里 data 有时是对象，有时是一段 JSON 文本 */
    fun action(method: String, data: Any? = null): Any? {
        val request = json("id" to "", "method" to method, "data" to (data ?: JSONObject()))
        val reply = JSONObject(String(RustCore.action(request.toString().toByteArray()), Charsets.UTF_8))
        val value = reply.opt("data")
        if (reply.optInt("code") != 0) (value?.toString() ?: "内核没有给出原因").let {
            throw IOException(if (method.startsWith("meow")) plain(it) else it)   // meow 开头的是联网动作；别的（校验配置）原样给
        }
        return value
    }

    fun objectOf(method: String, data: Any? = null): JSONObject = when (val value = action(method, data)) {
        is JSONObject -> value
        is String -> JSONObject(value)
        else -> throw IOException("内核对 $method 的应答不是对象")
    }

    @Synchronized fun init() {
        if (ready) return
        for (name in context.assets.list("geo").orEmpty()) {
            val target = File(home, name)
            if (target.length() > 0) continue
            val temp = File(home, "$name.tmp")
            context.assets.open("geo/$name").use { input -> temp.outputStream().use(input::copyTo) }
            temp.renameTo(target)
        }
        action("initClash", json("home-dir" to home.path, "low-memory" to lowMemory))
        ready = true
    }

    // MARK: 时钟

    fun clockWrong() = System.currentTimeMillis() < BuildConfig.BUILD_TIME

    /** 系统时间早于安装包就一定不对：让内核从网络取一个时间顶着用，不改系统时间 */
    fun syncClock() {
        init()
        if (clockWrong()) runCatching { objectOf("meowClock", json("floor" to BuildConfig.BUILD_TIME / 1000, "urls" to JSONArray(CLOCKS))) }
    }

    // MARK: 联网：安卓 7.0 及更早的系统不认 Let's Encrypt 的证书，所有请求都由内核发

    fun fetch(url: String, userAgent: String, push: Boolean = false): Reply {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) throw IOException("地址要以 http:// 或 https:// 开头")
        syncClock()
        val headers = json("User-Agent" to userAgent)
        if (push) headers.put("mmwx-refresh", "push")
        val reply = objectOf("meowDirectFetch", json("url" to url, "headers" to headers, "timeout_ms" to 30_000))
        reply.text("error").takeIf { it.isNotEmpty() }?.let { throw IOException(plain(it)) }
        val status = reply.optInt("status")
        if (status != 200) throw IOException("服务器回了 HTTP $status")
        return Reply(String(Base64.decode(reply.getString("body"), Base64.DEFAULT), Charsets.UTF_8),
            reply.optJSONObject("headers") ?: JSONObject())
    }

    /** 坏的配置在这里就抛错，不会落盘 */
    fun validate(text: String) {
        init()
        action("validateConfig", json("data" to text, "with-warnings" to true))
    }

    // MARK: 运行配置

    val loaded: Boolean get() = raw != null

    /** 把订阅改成电视上的运行配置并装进内核。JSON 是 YAML 的子集，直接写 JSON，不用再带一个 YAML 库。 */
    @Synchronized fun load(profile: File, selected: JSONObject, mode: String, port: Int) {
        init()
        val config = action("getConfig", json("path" to profile.path)) as? JSONObject ?: throw IOException("配置文件读不出来")
        for (key in listOf("port", "socks-port", "redir-port", "tproxy-port", "external-controller",
            "external-controller-tls", "external-controller-unix", "external-ui", "external-ui-url", "external-ui-name",
            "secret", "listeners", "interface-name", "routing-mark", "authentication")) config.remove(key)
        config.put("mixed-port", port).put("allow-lan", false).put("log-level", "info")
        if (mode.isNotEmpty()) config.put("mode", mode)
        config.put("tun", (config.optJSONObject("tun") ?: JSONObject()).put("enable", false))
        if (config.optJSONObject("dns")?.optBoolean("enable") != true) config.put("dns", defaultDns())
        config.getJSONObject("dns").remove("listen")
        running.replaceWith(config.toString())
        action("setupConfig", json("selected-map" to selected))
        raw = config
        snapshot = null
    }

    /** 隧道那一份。键与控制面一致时内核直接共用同一份编译结果，不占双份内存（control::shared_config） */
    @Synchronized fun tunnelConfig(selected: JSONObject): String {
        val config = raw ?: throw IOException("配置还没装载")
        val out = json("android-dns-port" to 10053, "tun" to json("disable-icmp-forwarding" to
            (config.optJSONObject("tun")?.optBoolean("disable-icmp-forwarding") ?: false)))
        config.optJSONObject("tls")?.let { tls ->
            val certs = JSONObject()
            for (key in listOf("custom-certifactes", "custom-certificates")) tls.opt(key)?.let { certs.put(key, it) }
            out.put("tls", certs)
        }
        for (key in SHARED_KEYS) {
            val value = config.opt(key) ?: continue
            if (value == JSONObject.NULL || value is JSONObject && value.length() == 0 || value is JSONArray && value.length() == 0) continue
            out.put(key, value)
        }
        return out.put("selected-map", selected).toString()
    }

    fun vpnOptions(): JSONObject = objectOf("getAndroidVpnOptions")

    @Synchronized fun setMode(mode: String) {
        action("updateConfig", json("mode" to mode))
        raw?.put("mode", mode)
        snapshot = null
    }

    fun mode(): String = raw?.text("mode")?.lowercase()?.ifEmpty { null } ?: "rule"

    // MARK: 节点

    private class Snapshot(val nodes: JSONObject, val at: Long)
    @Volatile private var snapshot: Snapshot? = null
    private val delays = ConcurrentHashMap<String, Int>()
    fun forgetDelays() = delays.clear()

    /** 几百个节点的清单解析一次不便宜，界面又每秒来问：几秒内用同一份 */
    private fun nodes(): JSONObject {
        val now = android.os.SystemClock.elapsedRealtime()
        snapshot?.takeIf { now - it.at < 4000 }?.let { return it.nodes }
        return objectOf("getProxies").also { snapshot = Snapshot(it, now) }
    }

    /** 顺着代理组的当前选择走到真正的节点，返回经过的每一层 */
    private fun path(nodes: JSONObject, from: String): List<String> {
        val out = mutableListOf(from)
        while (true) {
            val next = nodes.optJSONObject(out.last())?.text("now").orEmpty()
            if (next.isEmpty() || next in out) return out
            out += next
        }
    }

    /** 首页「当前出口」：规则模式看主代理组（第一个能展开的组），全局模式看 GLOBAL */
    fun exit(): JSONObject? {
        val config = raw ?: return null
        if (mode() == "direct") return json("name" to "直连", "path" to "", "delay" to -1)
        val nodes = nodes()
        val start = if (mode() == "global") "GLOBAL" else
            config.optJSONArray("proxy-groups").objects().firstOrNull { !it.optBoolean("hidden") }?.text("name") ?: return null
        val path = path(nodes, start)
        return json("name" to path.last(), "path" to path.dropLast(1).joinToString(" › "), "delay" to (delays[path.last()] ?: 0))
    }

    /** 代理组：只带界面要用的，整份回给界面会撞上 Binder 单次 1 MB 的上限 */
    fun groups(): JSONArray {
        val nodes = nodes()
        val names = raw?.optJSONArray("proxy-groups").objects().filter { !it.optBoolean("hidden") }.map { it.text("name") }
        val out = JSONArray()
        for (name in if (mode() == "global") listOf("GLOBAL") + (names - "GLOBAL") else names - "GLOBAL") {
            val node = nodes.optJSONObject(name) ?: continue
            out.put(json("name" to name, "type" to node.text("type"), "now" to node.text("now"),
                "selectable" to (node.text("type") == "Selector")))
        }
        return out
    }

    fun members(group: String): JSONObject {
        val nodes = nodes()
        val out = JSONArray()
        for (name in nodes.optJSONObject(group)?.optJSONArray("all").strings()) {
            val node = nodes.optJSONObject(name)
            val now = node?.text("now").orEmpty()
            val leaf = if (now.isEmpty()) name else path(nodes, name).last()
            out.put(json("name" to name, "type" to node?.text("type").orEmpty(), "now" to now, "delay" to (delays[name] ?: delays[leaf] ?: 0)))
        }
        return json("now" to nodes.optJSONObject(group)?.text("now").orEmpty(), "members" to out, "testing" to (testing.get() > 0))
    }

    @Synchronized fun select(group: String, node: String) {
        action("changeProxy", json("group-name" to group, "proxy-name" to node))
        snapshot = null
    }

    fun delay(node: String): Int {
        val value = objectOf("asyncTestDelay", json("proxy-name" to node, "test-url" to TEST_URL, "timeout" to 5000)).optInt("value", -1)
        delays[node] = if (value > 0) value else -1   // -1 = 超时；没测过的不在表里
        return value
    }

    private val testing = AtomicInteger()
    private val testers by lazy { Executors.newFixedThreadPool(if (lowMemory) 6 else 12) }

    /** 整组测延迟，立刻返回；结果陆续出现在 [members] 里 */
    fun test(group: String) {
        if (testing.get() > 0) return
        val names = nodes().optJSONObject(group)?.optJSONArray("all").strings().filter { it !in listOf("REJECT", "REJECT-DROP", "PASS") }
        testing.addAndGet(names.size)
        for (name in names) testers.execute {
            try { delay(name) } catch (_: Exception) { delays[name] = -1 } finally { testing.decrementAndGet() }
        }
    }

    private companion object {
        const val TEST_URL = "http://www.gstatic.com/generate_204"
        /** 只看应答的 Date 头。国内各家系统自己用的连通性检查地址，明文 HTTP */
        val CLOCKS = listOf("http://connect.rom.miui.com/generate_204", "http://connectivitycheck.platform.hicloud.com/generate_204",
            "http://wifi.vivo.com.cn/generate_204", "http://www.gstatic.com/generate_204")

        /** 与内核 control.rs 的 COMPILED_KEYS 相同 */
        val SHARED_KEYS = listOf("mode", "proxies", "proxy-groups", "rules", "priority-rules", "sub-rules", "rule-providers",
            "proxy-providers", "dns", "hosts", "ipv6", "unified-delay", "tcp-concurrent", "global-ua",
            "sniffer", "global-client-fingerprint")

        /** 订阅没写 DNS 时用 */
        fun defaultDns() = json("enable" to true, "ipv6" to false, "enhanced-mode" to "fake-ip", "fake-ip-range" to "198.18.0.1/16",
            "fake-ip-filter" to JSONArray(listOf("*.lan", "*.local", "+.msftconnecttest.com", "time.*.com", "ntp.*.com")),
            "nameserver" to JSONArray(listOf("https://223.5.5.5/dns-query", "119.29.29.29")))
    }
}
