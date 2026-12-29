package net.meowx.tv.core

import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 「用手机发送」：监听与加解密在内核里（`meowPair`），这里收下内容、登录、导入，再把结果回给手机。
 * 只在二维码画在屏幕上时监听：界面每秒来问一次 [poll]，十几秒没人问就关掉。
 */
internal class Pairing(private val connectivity: ConnectivityManager, private val kernel: Kernel, private val account: Account,
                       private val profiles: Profiles, private val stopped: () -> Boolean,
                       private val changed: () -> Unit) {
    private companion object {
        // meowPair 在整个进程里只有一份。服务重建时，旧线程退出前仍可能在 wait 或 reply。
        val listening = AtomicBoolean()
    }

    private var host = ""
    private var qr: JSONObject? = null
    private var asked = 0L
    @Volatile private var message = ""
    @Volatile private var ok = true
    @Volatile private var busy = false
    /** 收下几份了：界面看它变了就知道刚导入完 */
    @Volatile private var received = 0

    @Synchronized fun poll(): JSONObject {
        if (stopped()) return json()
        asked = SystemClock.elapsedRealtime()
        val address = connectivity.lanAddress()
        if (address.isEmpty()) {
            stop()
            return json("error" to "电视没有连上局域网，连上后二维码会自动出现")
        }
        // 等旧线程退出后再开新监听，避免把旧请求的 reply 发到新会话。
        if (host.isNotEmpty() && address != host) stop()
        if (host.isEmpty() && listening.compareAndSet(false, true)) {
            try {
                start(address)
            } catch (e: Throwable) {
                stopListening()
                listening.set(false)
                throw e
            }
        }
        return json("qr" to qr, "message" to message, "ok" to ok, "busy" to busy, "received" to received)
    }

    private fun start(address: String) {
        kernel.init()
        val name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(40)
        show(kernel.objectOf("meowPair", json("op" to "start", "host" to address, "name" to name)))
        thread(name = "pairing", isDaemon = true) {
            try {
                loop()
            } finally {
                synchronized(this@Pairing) {
                    busy = false
                    stop()
                    listening.set(false)
                }
            }
        }
        host = address
    }

    private fun show(reply: JSONObject) { qr = kernel.objectOf("meowQr", json("text" to reply.getString("url"))) }

    @Synchronized fun stop() {
        if (host.isEmpty()) return
        host = ""
        qr = null
        message = ""
        // 导入第一份配置后欢迎页就可能关闭。保留正在处理的连接，待手机收到结果再关。
        if (!busy) stopListening()
    }

    private fun stopListening() {
        runCatching { kernel.action("meowPair", json("op" to "stop")) }
    }

    @Synchronized private fun idle(): Boolean {
        if (stopped() || SystemClock.elapsedRealtime() - asked > 15_000) stop()
        return host.isEmpty()
    }

    private fun loop() {
        while (!idle()) {
            val payload = try {
                kernel.objectOf("meowPair", json("op" to "wait", "timeout_ms" to 3000)).optJSONObject("payload") ?: continue
            } catch (e: Exception) {
                Log.w(TAG, "pairing: ${e.message}")
                // 监听已失效，清掉旧码，让下次轮询重新开启。
                return
            }
            synchronized(this) {
                if (host.isEmpty() || stopped()) return
                busy = true
                message = "正在处理手机发来的内容…"
            }
            val (done, text) = runCatching { accept(payload) }.getOrElse { false to (it.message ?: "处理失败") }
            synchronized(this) {
                val result = runCatching {
                    val reply = kernel.objectOf("meowPair", json("op" to "reply", "ok" to done, "message" to text))
                    if (host.isNotEmpty()) show(reply)
                }
                busy = false
                if (done) received++
                if (host.isEmpty()) stopListening()
                else if (result.isFailure) stop()
                else {
                    ok = done
                    message = text
                }
            }
        }
    }

    private fun accept(payload: JSONObject): Pair<Boolean, String> {
        val login = payload.text("login")
        val urls = payload.optJSONArray("subscriptions").strings().map(String::trim).filter(String::isNotEmpty).distinct()
        if (urls.size > 20) throw IOException("一次最多发送 20 份订阅，请少选几份再试")
        if (login.isEmpty() && urls.isEmpty()) throw IOException("手机没有发来登录或订阅")
        val good = mutableListOf<String>()
        val bad = mutableListOf<String>()
        if (login.isNotEmpty()) try {
            kernel.syncClock()
            account.loginLink(login)
            good += "已登录 ${account.json().text("name")}"
            if (urls.isNotEmpty() && urls.none { SubscriptionDevice.trustedOrigin(it, account.base) != null }) {
                account.registerAfterLogin()
            }
            if (urls.isEmpty()) try {
                if (account.importOnly()) good += "已导入订阅"
            } catch (e: Exception) {
                bad += "自动导入订阅失败：${e.message}"
            }
        } catch (e: Exception) {
            bad += "登录失败：${e.message}"
        }
        val (imported, failed) = profiles.importAll(urls)
        bad += failed
        if (imported > 0) good += "已导入 $imported 份订阅"
        if (good.isNotEmpty() && !stopped()) changed()
        return good.isNotEmpty() to (good + bad).joinToString("；")
    }
}
