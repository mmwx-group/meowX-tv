package net.meowx.tv.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.FileObserver
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.meowx.rustcore.RustTunnel
import net.meowx.tv.ICore
import net.meowx.tv.MainActivity
import net.meowx.tv.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal const val TAG = "MeowXTV"

private class NoConsent : IOException("系统没有授权 VPN")

/** 后台重连的间隔（秒） */
private val RETRY = longArrayOf(3, 3, 5, 5, 10, 20, 30, 60)

/** 内核进程的全部入口：前台 VPN 服务 + 给界面进程的 AIDL。连接、断开都在 [worker] 一条线程上排队。 */
class TvVpnService : VpnService() {
    companion object {
        const val ACTION_BIND = "net.meowx.tv.BIND"
        const val ACTION_CONNECT = "net.meowx.tv.CONNECT"
        const val ACTION_DISCONNECT = "net.meowx.tv.DISCONNECT"
        const val ACTION_RESTORE = "net.meowx.tv.RESTORE"
        const val ACTION_BOOT = "net.meowx.tv.BOOT"
        private const val NOTIFICATION = 1
        private const val CHANNEL = "vpn"
    }

    private val kernel by lazy { Kernel(this) }
    private val mkcloud by lazy { Mkcloud(this, kernel) }
    private val prefs by lazy { Prefs(filesDir) }
    private val profiles: Profiles by lazy {
        Profiles(filesDir, kernel, SubscriptionDevice(
            panel = { account.subscriptionBase },
            identity = { origin -> SubscriptionIdentity.readOrCreate(this, origin) },
            get = { uri, headers -> subscriptionGet(uri, headers, subscriptionRoute()) }
        ), ::subscriptionRoute)
    }
    private val account by lazy {
        Account(filesDir, kernel, profiles) {
            android.os.Handler(mainLooper).post {
                android.widget.Toast.makeText(this, "设备登记失败，请刷新订阅重试", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    private val realtime by lazy { Realtime(kernel, profiles, account) }
    private val systemProxy by lazy { SystemProxy(this, prefs) }
    private val updates by lazy { Updates(filesDir, kernel) }
    private val pairing by lazy {
        Pairing(getSystemService(ConnectivityManager::class.java), kernel, account, profiles, { worker.isShutdown }) {
            worker.execute(::profileChanged)
        }
    }
    private val web by lazy {
        WebImport(getSystemService(ConnectivityManager::class.java), kernel, profiles) { worker.execute(::profileChanged) }
    }
    private val soak by lazy { SoakLog(this) }
    private val underlying by lazy { UnderlyingNetwork(this, ::networkChanged) }
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val wanted by lazy { KeepAlive.wanted(filesDir) }

    @Volatile private var state = "idle"        // idle / connecting / connected
    @Volatile private var error = ""
    @Volatile private var since = 0L
    @Volatile private var ipv6 = false
    /** 这次连接用的是本机代理（没有隧道） */
    @Volatile private var proxying = false

    // 没连接时看节点也会装载配置，不能拿 kernel.loaded 判断能不能走代理。
    private fun subscriptionRoute() = subscriptionProxy(state == "connected", proxying, kernel.mode())

    // 以下只在 worker 上读写
    private var tun: ParcelFileDescriptor? = null
    private var tunnel: RustTunnel? = null
    private var observer: FileObserver? = null
    private var network: Network? = null
    private var address = 0
    private var mtu = 0
    private var lastRecovery = 0L
    private var retry: ScheduledFuture<*>? = null
    private var attempts = 0

    override fun onCreate() {
        super.onCreate()
        mkcloud.start()
        // 上次是被杀的：系统代理还指着已经没了的端口。要恢复连接的话马上会重新设上
        worker.execute { if (state != "connected") runCatching { systemProxy.clear() } }
        worker.scheduleWithFixedDelay(::upkeep, 1, 1, TimeUnit.MINUTES)
        worker.scheduleWithFixedDelay({
            if (state == "connected") runCatching {
                val total = kernel.objectOf("getTotalTraffic")
                soak.beat(total.optLong("up"), total.optLong("down"))
            }.onFailure { Log.w(TAG, "heartbeat: ${it.message}") }
        }, 1, 1, TimeUnit.MINUTES)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            wanted.delete()   // 正在等网络、等校时的连接看见它没了就停
            worker.execute { disconnect("手动断开") }
            return START_NOT_STICKY
        }
        // 前台服务要马上挂通知，不能等连上。系统按「始终开启」拉起时 action 是 android.net.VpnService，被杀后重启时 intent 为空
        foreground()
        val reason = when (intent?.action) {
            ACTION_CONNECT -> "手动连接"
            ACTION_RESTORE, null -> "被杀后自动恢复"
            ACTION_BOOT -> "开机或更新后自动连接"
            else -> "系统始终开启"
        }
        worker.execute {
            if (intent == null && !wanted.exists()) return@execute disconnect("")
            wanted.createNewFile()
            attempts = 0
            connect(reason, patient = intent?.action != ACTION_CONNECT)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_BIND) binder else super.onBind(intent)

    override fun onRevoke() {
        worker.execute { wanted.delete(); disconnect("别的 VPN 接管") }
    }

    override fun onDestroy() {
        // 能走到这里就不是被杀
        worker.execute { teardown(); if (state == "connected") soak.end("服务被系统停止"); state = "idle" }
        mkcloud.stop()
        worker.shutdown()
        super.onDestroy()
    }

    // MARK: 连接

    /** [patient]：不是用户当面点的（开机、被杀后恢复）。那时网络常常还没好，失败了隔一会再试，不能就此放弃 */
    private fun connect(reason: String, patient: Boolean) {
        retry?.cancel(false)
        retry = null
        if (state == "connected") return
        state = "connecting"
        error = ""
        try {
            waitForClock(patient)
            load()
            if (prefs.proxyOnly) openProxy() else establish()
            state = "connected"
            since = SystemClock.elapsedRealtime()
            soak.begin(reason)
            mkcloud.changed()
            startService(Intent(this, KeepAlive::class.java))
            foreground()
            runCatching { realtime.configure() }
        } catch (e: Throwable) {   // 库加载不了是 Error，不是 Exception
            Log.e(TAG, "connect", e)
            val again = patient && wanted.exists() && e !is NoConsent && e !is Error
            if (again) {
                teardown()
                error = "${e.message ?: e}，稍后自动重试"
                retry = worker.schedule({ connect(reason, true) }, RETRY[minOf(attempts++, RETRY.size - 1)], TimeUnit.SECONDS)
            } else {
                disconnect("")
                error = e.message ?: e.toString()
            }
        }
    }

    /** 老盒子断电后时间归零：刚开机时先等系统自己校好（最多 15 秒），还不对就让内核从网络取时间 */
    private fun waitForClock(patient: Boolean) {
        var left = if (patient) 30 else 0
        while (kernel.clockWrong() && wanted.exists() && left-- > 0) Thread.sleep(500)
        kernel.syncClock()
    }

    private fun load() {
        val id = profiles.currentId()
        if (id.isEmpty()) throw IOException("还没有配置文件")
        kernel.load(profiles.file(id), profiles.selected(), prefs.mode, if (prefs.proxyOnly) SystemProxy.PORT else 0)
        loadedId = id
    }

    /** 本机代理：内核只开 HTTP / SOCKS5 端口，再把系统代理指过去 */
    private fun openProxy() {
        kernel.action("startListener", json("standalone" to true))
        proxying = true
        systemProxy.set()
    }

    private fun establish() {
        val options = kernel.vpnOptions()
        val physical = underlying.now() ?: throw IOException("电视没有联网")
        // 授权过也要调：每次开机后系统靠它记下现在归谁用，不调的话 establish 直接返回 null
        if (prepare(this) != null) throw NoConsent()
        val local = options.getString("ipv4Address").toCIDR()
        address = ByteBuffer.wrap(local.address.address).int
        mtu = options.optInt("mtu", 4064).coerceIn(1280, 65535)
        val descriptor = try {
            open(options, local, withIPv6 = true)
        } catch (e: IllegalArgumentException) {
            // 有些电视的系统没编 IPv6，加 v6 地址会在 establish 时抛错：只用 v4 再来一次
            Log.w(TAG, "TUN with IPv6 refused: ${e.message}")
            open(options, local, withIPv6 = false)
        } ?: throw NoConsent()
        tun = descriptor
        network = physical
        runCatching { setUnderlyingNetworks(arrayOf(physical)) }
        startTunnel()
        underlying.start(physical)
        @Suppress("DEPRECATION")
        observer = object : FileObserver(filesDir.path, MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == kernel.reloadMarker) worker.execute(::reload)
            }
        }.also { it.startWatching() }
    }

    private fun open(options: JSONObject, local: CIDR, withIPv6: Boolean): ParcelFileDescriptor? {
        fun list(key: String): List<String> = options.optJSONArray(key)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        val include = list("routeAddress")
        val exclude = list("routeExcludeAddress") + LAN
        val builder = Builder().setSession("MeowX").setMtu(mtu).setBlocking(false)
            .addAddress(local.address, local.prefixLength)
            .addDnsServer("192.0.0.53").addRoute("192.0.0.53", 32)   // 内核在这个地址上应答 DNS
        for (route in routes(include, exclude, ipv6 = false)) builder.addRoute(route.address, route.prefixLength)
        val six = options.optString("ipv6Address")
        ipv6 = withIPv6 && six.isNotEmpty()
        if (ipv6) {
            val cidr = six.toCIDR()
            builder.addAddress(cidr.address, cidr.prefixLength)
            for (route in routes(include, exclude, ipv6 = true)) builder.addRoute(route.address, route.prefixLength)
        }
        chooseApps(builder)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        builder.setConfigureIntent(openApp())
        return builder.establish()
    }

    /** 分应用代理。自己总是走隧道：下载测速要测的是代理的速度（内核的连接绑在物理网络上，不受影响） */
    private fun chooseApps(builder: Builder) {
        val mode = prefs.appMode
        val apps = prefs.apps - packageName
        appliedApps = mode to apps
        fun each(names: List<String>, apply: (String) -> Unit) {
            for (name in names) try { apply(name) } catch (e: PackageManager.NameNotFoundException) { Log.i(TAG, "$name 已经卸载") }
        }
        when {
            apps.isEmpty() -> {}   // 选了「只代理选中的」却一个没选：当成全部走代理
            mode == "only" -> each(apps + packageName) { builder.addAllowedApplication(it) }
            mode == "skip" -> each(apps) { builder.addDisallowedApplication(it) }
        }
    }
    private var appliedApps = "" to emptyList<String>()

    /** 名单只能在建隧道时给系统：改了就重建一次，已有连接会断 */
    private fun appsChanged() {
        if (state != "connected" || proxying || appliedApps == prefs.appMode to prefs.apps - packageName) return
        soak.end("分应用代理改了")
        teardown()
        state = "connecting"
        connect("分应用代理改了", patient = true)
    }

    private fun startTunnel(handover: Boolean = false) {
        tunnel = RustTunnel(this, network, tun, kernel.tunnelConfig(profiles.selected()), address, mtu, handover) { which, reason ->
            worker.execute { exited(which, reason) }
        }
    }

    /** 换节点、规则集更新：原地换配置，已有连接不断；内核答不了才重建。本机代理直接用控制面的配置，不用做什么 */
    private fun reload() {
        if (state != "connected" || proxying) return
        try {
            if (tunnel?.reload(kernel.tunnelConfig(profiles.selected())) == true) return
            tunnel?.close()
            startTunnel()
        } catch (e: Throwable) {
            Log.e(TAG, "reload", e)
            disconnect("装载配置失败")
            error = e.message ?: e.toString()
        }
    }

    /** 当前配置文件换了、更新了或没了 */
    private fun profileChanged() {
        runCatching { realtime.configure() }
        if (profiles.currentId() != loadedId) kernel.forgetDelays()
        loadedId = ""
        if (state != "connected") return
        if (profiles.currentId().isEmpty()) return disconnect("配置文件删掉了")
        try {
            load()
            reload()
        } catch (e: Throwable) {
            Log.e(TAG, "profile", e)
            disconnect("装载配置失败")
            error = e.message ?: e.toString()
        }
    }

    /** 每分钟一次：处理主控推来的订阅变更，到点的订阅重新拉 */
    private fun upkeep() {
        if (state != "connected") return
        runCatching {
            var changed = realtime.drain()
            val now = System.currentTimeMillis()
            for (profile in profiles.all()) {
                val due = profile.optLong("updated") + profile.optLong("interval", 24) * 3_600_000
                val id = profile.text("id")
                if (profile.text("url").isEmpty() || now < due || SystemClock.elapsedRealtime() < (refreshAfter[id] ?: 0)) continue
                refreshAfter[id] = SystemClock.elapsedRealtime() + 1_800_000   // 拉不到就半小时后再说
                runCatching { profiles.refresh(profile) }.onFailure { Log.w(TAG, "refresh: ${it.message}") }
                    .onSuccess { if (id == profiles.currentId() && profiles.changedBody) changed = true }
            }
            if (changed) profileChanged()
        }.onFailure { Log.w(TAG, "upkeep: ${it.message}") }
    }
    private val refreshAfter = HashMap<String, Long>()

    private fun networkChanged(next: Network) = worker.execute {
        if (state != "connected" || next == network) return@execute
        network = next
        mkcloud.changed()
        runCatching { kernel.action("closeConnections", JSONObject().put("networkChange", true)) }
        if (tunnel?.changeNetwork(next) == true) return@execute
        try {
            tunnel?.close()
            startTunnel(handover = true)
        } catch (e: Throwable) {
            disconnect("换网失败")
            error = e.message ?: e.toString()
        }
    }

    /** 内核的收包循环自己退了：30 秒内只救一次，再退就断开并留下原因 */
    private fun exited(which: RustTunnel, reason: String) {
        if (which !== tunnel || state != "connected") return
        Log.e(TAG, "tunnel exited: $reason")
        val now = SystemClock.elapsedRealtime()
        if (lastRecovery != 0L && now - lastRecovery < 30_000) {
            disconnect("内核退出：$reason")
            error = reason
            return
        }
        lastRecovery = now
        tunnel?.close()
        runCatching { startTunnel() }.onFailure { disconnect("内核起不来"); error = it.message ?: it.toString() }
    }

    private fun teardown() {
        if (proxying) {
            proxying = false
            runCatching { systemProxy.clear() }
            runCatching { kernel.action("stopListener", json("standalone" to true)) }
        }
        observer?.stopWatching()
        observer = null
        underlying.stop()
        tunnel?.close()
        tunnel = null
        tun?.close()
        tun = null
        network = null
    }

    private fun disconnect(why: String) {
        retry?.cancel(false)
        retry = null
        teardown()
        stopService(Intent(this, KeepAlive::class.java))
        if (state == "connected") soak.end(why)
        state = "idle"
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()   // 界面还绑着时进程留着，不影响继续查询
    }

    // MARK: 给界面的接口

    private val binder = object : ICore.Stub() {
        override fun call(method: String, args: String): String = try {
            json("data" to handle(method, JSONObject(args))).toString()
        } catch (e: Throwable) {
            Log.w(TAG, "$method: $e")
            json("error" to (e.message ?: e.toString()), "expired" to (e is SessionExpired)).toString()
        }
    }

    private fun handle(method: String, a: JSONObject): Any? = when (method) {
        "state" -> state()
        "mkcloud" -> mkcloud.action(a)
        "stats" -> json("pssKb" to android.os.Debug.getPss(), "cpuMs" to Process.getElapsedCpuTime(), "ipv6" to ipv6)

        "groups" -> { loaded(); kernel.groups() }
        "members" -> { loaded(); kernel.members(a.getString("group")) }
        "test" -> { loaded(); kernel.test(a.getString("group")); true }
        "select" -> {
            loaded()
            kernel.select(a.getString("group"), a.getString("node"))
            profiles.select(a.getString("group"), a.getString("node"))
            worker.execute(::reload)
            true
        }
        "mode" -> {
            prefs.mode = a.getString("mode")
            if (kernel.loaded) { kernel.setMode(prefs.mode); worker.execute(::reload) }
            true
        }

        "profiles" -> json("current" to profiles.currentId(), "list" to JSONArray(profiles.all().map { p ->
            json("id" to p.text("id"), "name" to p.text("name"), "used" to p.optLong("used"), "total" to p.optLong("total"),
                "expire" to p.optLong("expire"), "updated" to p.optLong("updated"), "refreshable" to p.text("url").isNotEmpty())
        }))
        "import" -> {
            if (a.text("text").isNotEmpty()) profiles.importText(a.getString("text"), a.text("name").ifEmpty { "导入的配置" })
            else profiles.import(a.getString("url"), a.text("name"))
            worker.execute(::profileChanged)
            true
        }
        "use" -> { profiles.use(a.getString("id")); worker.execute(::profileChanged); true }
        "refresh" -> {
            val id = a.getString("id")
            profiles.refresh(profiles.all().first { it.text("id") == id })
            if (id == profiles.currentId() && profiles.changedBody) worker.execute(::profileChanged)
            true
        }
        "remove" -> { profiles.remove(setOf(a.getString("id"))); worker.execute(::profileChanged); true }

        "login" -> json("ticket" to account.login(a.getString("host"), a.getString("username"), a.getString("password")).also(::loggedIn))
        "second" -> json("ticket" to account.second(a.getString("host"), a.getString("ticket"), a.getString("code"),
            a.optBoolean("recovery")).also(::loggedIn))
        "logout" -> { account.logout(); worker.execute(::profileChanged); true }
        "remote" -> {
            // 账户里有、本机还没有的订阅
            val local = profiles.all().map { it.text("name") }.toSet()
            JSONArray(account.subscriptions().filter { it.text("name").ifEmpty { it.text("filename") } !in local })
        }
        "importRemote" -> { account.import(a.getJSONObject("subscription")); worker.execute(::profileChanged); true }

        "pair" -> pairing.poll()
        "pairStop" -> { pairing.stop(); true }
        "web" -> web.poll()
        "webStop" -> { web.stop(); true }

        "autoStart" -> { prefs.autoStart = a.getBoolean("on"); true }
        "apps" -> { prefs.appMode = a.getString("mode"); prefs.apps = a.getJSONArray("list").strings(); true }
        "appsApply" -> { worker.execute(::appsChanged); true }
        "proxyOnly" -> {
            if (prefs.proxyOnly != a.getBoolean("on")) worker.execute {
                prefs.proxyOnly = a.getBoolean("on")
                loadedId = ""
                if (state == "connected") { disconnect("换连接方式"); wanted.delete() }
            }
            true
        }

        "updateCheck" -> updates.check()
        "updateStart" -> { updates.start(a); true }
        "updateStatus" -> updates.status()
        "updateCancel" -> { updates.cancel(); true }

        "fetch" -> { kernel.init(); kernel.objectOf("meowDirectFetch", a).apply { remove("body") } }
        "bench" -> kernel.objectOf("meowCryptoBench", a)
        "soak" -> soak.entries()
        "events" -> { kernel.init(); kernel.objectOf("getCoreStatus", json("events" to true)).optJSONArray("events") ?: JSONArray() }
        else -> throw IOException("没有这个接口：$method")
    }

    /** 密码登录成功后同扫码：账户里只有一份订阅就直接导入 */
    private fun loggedIn(ticket: String) {
        if (ticket.isNotEmpty()) return
        runCatching { account.importOnly() }.onFailure { Log.w(TAG, "import after login failed") }
        worker.execute(::profileChanged)
    }

    private val loading = Any()
    /** 内核里装的是哪一份；空 = 要重新装 */
    @Volatile private var loadedId = ""
    /** 没连接时也能看节点、测延迟 */
    private fun loaded() = synchronized(loading) { if (loadedId.isEmpty() || !kernel.loaded) load() }

    private fun state(): JSONObject {
        val out = json("state" to state, "error" to error, "settings" to prefs.json(), "account" to account.json(),
            "mode" to prefs.mode.ifEmpty { kernel.mode() }, "clockWrong" to kernel.clockWrong(), "lowMemory" to kernel.lowMemory,
            "proxyAllowed" to systemProxy.allowed(), "proxySet" to systemProxy.active)
        profiles.current()?.let { p ->
            out.put("profile", json("name" to p.text("name"), "used" to p.optLong("used"), "total" to p.optLong("total"), "expire" to p.optLong("expire")))
        }
        if (kernel.loaded && loadedId.isNotEmpty()) runCatching { out.put("exit", kernel.exit()) }
        if (state == "connected") {
            out.put("seconds", (SystemClock.elapsedRealtime() - since) / 1000).put("proxying", proxying)
                .put("rate", kernel.objectOf("getTraffic")).put("total", kernel.objectOf("getTotalTraffic"))
        }
        return out
    }

    // MARK: 通知

    private fun openApp(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun foreground() {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "连接状态", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val notification = builder.setSmallIcon(R.drawable.ic_notify).setContentTitle("MeowX")
            .setContentText(if (state == "connected") "已连接" else "正在连接").setContentIntent(openApp()).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION, notification)
    }
}
