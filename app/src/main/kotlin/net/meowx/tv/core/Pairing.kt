package net.meowx.tv.core

import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import kotlin.concurrent.thread

/**
 * 「用手机发送」：监听与加解密在内核里（`meowPair`），这里收下内容、登录、导入，再把结果回给手机。
 * 只在二维码画在屏幕上时监听：界面每秒来问一次 [poll]，十几秒没人问就关掉。
 */
internal class Pairing(private val connectivity: ConnectivityManager, private val kernel: Kernel, private val account: Account,
                       private val profiles: Profiles, private val changed: () -> Unit) {
    private var host = ""
    private var qr: JSONObject? = null
    private var asked = 0L
    private var worker: Thread? = null
    @Volatile private var message = ""
    @Volatile private var ok = true
    @Volatile private var busy = false
    /** 收下几份了：界面看它变了就知道刚导入完 */
    @Volatile private var received = 0

    @Synchronized fun poll(): JSONObject {
        asked = SystemClock.elapsedRealtime()
        val address = connectivity.lanAddress()
        if (address.isEmpty()) {
            stop()
            return json("error" to "电视没有连上局域网，连上后二维码会自动出现")
        }
        if (address != host || worker == null) start(address)
        return json("qr" to qr, "message" to message, "ok" to ok, "busy" to busy, "received" to received)
    }

    private fun start(address: String) {
        kernel.init()
        val name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(40)
        show(kernel.objectOf("meowPair", json("op" to "start", "host" to address, "name" to name)))
        host = address
        if (worker == null) worker = thread(name = "pairing", isDaemon = true) { loop() }
    }

    private fun show(reply: JSONObject) { qr = kernel.objectOf("meowQr", json("text" to reply.getString("url"))) }

    @Synchronized fun stop() {
        if (host.isEmpty()) return
        host = ""
        qr = null
        message = ""
        runCatching { kernel.action("meowPair", json("op" to "stop")) }
    }

    @Synchronized private fun idle(): Boolean {
        if (host.isNotEmpty() && SystemClock.elapsedRealtime() - asked > 15_000) stop()
        if (host.isEmpty()) worker = null
        return host.isEmpty()
    }

    private fun loop() {
        while (!idle()) {
            val payload = try {
                kernel.objectOf("meowPair", json("op" to "wait", "timeout_ms" to 3000)).optJSONObject("payload") ?: continue
            } catch (e: Exception) {
                Log.w(TAG, "pairing: ${e.message}")
                Thread.sleep(500)
                continue
            }
            busy = true
            message = "正在处理手机发来的内容…"
            val (done, text) = runCatching { accept(payload) }.getOrElse { false to (it.message ?: "处理失败") }
            ok = done
            message = text
            synchronized(this) {
                runCatching { kernel.objectOf("meowPair", json("op" to "reply", "ok" to done, "message" to text)) }
                    .onSuccess { if (host.isNotEmpty()) show(it) }
            }
            if (done) received++
            busy = false
        }
    }

    private fun accept(payload: JSONObject): Pair<Boolean, String> {
        val login = payload.text("login")
        val urls = payload.optJSONArray("subscriptions").strings().map(String::trim).filter(String::isNotEmpty).distinct().take(20)
        if (login.isEmpty() && urls.isEmpty()) throw IOException("手机没有发来登录或订阅")
        val good = mutableListOf<String>()
        val bad = mutableListOf<String>()
        if (login.isNotEmpty()) try {
            kernel.syncClock()
            account.loginLink(login)
            good += "已登录 ${account.json().text("name")}"
            if (urls.isEmpty() && account.importOnly()) good += "已导入订阅"
        } catch (e: Exception) {
            bad += "登录失败：${e.message}"
        }
        val (imported, failed) = profiles.importAll(urls)
        bad += failed
        if (imported > 0) good += "已导入 $imported 份订阅"
        if (good.isNotEmpty()) changed()
        return good.isNotEmpty() to (good + bad).joinToString("；")
    }
}
