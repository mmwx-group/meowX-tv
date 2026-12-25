package net.meowx.tv.core

import android.net.ConnectivityManager
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/**
 * 手机没装 MeowX 时：扫码打开电视上的一个小网页，粘贴订阅地址。
 * 局域网里没有证书可用，只能是明文 HTTP，所以只收订阅地址，不收账号密码。
 * 路径里的随机串只画在电视屏幕上，看不到屏幕的人打不开这个网页；页面不显示时不监听（同 [Pairing]，十几秒没人问就关）。
 */
internal class WebImport(private val connectivity: ConnectivityManager, private val kernel: Kernel, private val profiles: Profiles,
                         private val changed: () -> Unit) {
    private companion object {
        const val HEAD = 8 * 1024
        const val BODY = 64 * 1024
        const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"   // 去掉容易看错的 l、o、0、1：地址也可以照着手打
        const val DONE = "<!--done-->"   // 导入成功的那一页才带
    }

    private var server: ServerSocket? = null
    private var host = ""
    private var path = ""
    private var qr: JSONObject? = null
    private var asked = 0L
    private val importing = ReentrantLock()
    @Volatile private var message = ""
    @Volatile private var ok = true
    @Volatile private var received = 0

    @Synchronized fun poll(): JSONObject {
        asked = SystemClock.elapsedRealtime()
        val address = connectivity.lanAddress()
        if (address.isEmpty()) {
            stop()
            return json("error" to "电视没有连上局域网，连上后二维码会自动出现")
        }
        if (address != host || server == null) start(address)
        return json("qr" to qr, "url" to url(), "message" to message, "ok" to ok, "busy" to importing.isLocked, "received" to received)
    }

    private fun url() = "http://$host:${server?.localPort}/$path"

    private fun start(address: String) {
        stop()
        kernel.init()
        val random = SecureRandom()
        path = String(CharArray(8) { ALPHABET[random.nextInt(ALPHABET.length)] })
        host = address
        val socket = ServerSocket(0).apply { soTimeout = 3000 }
        server = socket
        qr = kernel.objectOf("meowQr", json("text" to url()))
        thread(name = "web-import", isDaemon = true) { listen(socket) }
    }

    @Synchronized fun stop() {
        runCatching { server?.close() }
        server = null
        host = ""
        qr = null
        message = ""
    }

    @Synchronized private fun forgotten() = SystemClock.elapsedRealtime() - asked > 15_000

    private fun listen(socket: ServerSocket) {
        // 浏览器会预先多开几条不发请求的连接，不能让它们挡住真正的请求
        val workers = Executors.newFixedThreadPool(6)
        while (!socket.isClosed) try {
            val phone = socket.accept()
            workers.execute { runCatching { phone.use(::answer) }.onFailure { Log.w(TAG, "web import: $it") } }
        } catch (e: SocketTimeoutException) {
            if (forgotten()) synchronized(this) { if (server === socket) stop() else socket.close() }
        } catch (e: IOException) {
            break
        }
        workers.shutdown()   // 正在导入的那份让它做完
    }

    private fun answer(phone: Socket) {
        phone.soTimeout = 10_000
        val input = phone.getInputStream().buffered()
        val head = head(input) ?: return
        val request = head.lineSequence().first().split(' ')
        val (status, page) = when {
            request.size < 2 || request[1].substringBefore('?') != "/$path" -> 404 to page("打不开", "<p>请重新扫描电视上的二维码。</p>")
            request[0] == "GET" -> 200 to form()
            request[0] == "POST" -> submit(input, head)
            else -> 405 to page("打不开", "")
        }
        val body = page.toByteArray()
        phone.getOutputStream().write(("HTTP/1.1 $status MeowX\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'\r\n" +
            "Connection: close\r\n\r\n").toByteArray() + body)
        phone.shutdownOutput()
        // 结果先送到手机，电视再关掉这一页
        if (page.contains(DONE)) received++
    }

    private fun head(input: InputStream): String? {
        val out = StringBuilder()
        while (!out.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0 || out.length >= HEAD) return null
            out.append(next.toChar())
        }
        return out.toString()
    }

    private fun submit(input: InputStream, head: String): Pair<Int, String> {
        val length = head.lineSequence().firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: return 411 to form("没有收到内容，请重试")
        if (length !in 0..BODY) return 413 to form("内容太长了")
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return 400 to form("没有收全，请重试")
            read += n
        }
        val text = String(body).split('&').firstOrNull { it.startsWith("urls=") }?.let { URLDecoder.decode(it.substring(5), "UTF-8") }.orEmpty()
        val urls = text.split(Regex("\\s+")).filter(String::isNotEmpty).map { if ("://" in it) it else "https://$it" }.distinct().take(20)
        if (urls.isEmpty()) return 200 to form("请先粘贴订阅地址")
        if (urls.any { !it.startsWith("http://", true) && !it.startsWith("https://", true) }) {
            return 200 to form("只支持 http 或 https 开头的订阅地址，不支持单个节点的分享链接", text)
        }
        if (!importing.tryLock()) return 200 to form("电视正在导入上一份，请等一会再试", text)
        try {
            message = "正在导入…"
            val (count, failed) = profiles.importAll(urls)
            ok = count > 0
            message = (listOfNotNull(if (count > 0) "已导入 $count 份订阅" else null) + failed).joinToString("；")
            if (count > 0) changed()
            val list = failed.joinToString("") { "<p class=bad>${escape(it)}</p>" }
            return 200 to if (count > 0) page("已导入 $count 份订阅", "$DONE<p>可以回到电视上继续了。</p>$list") else form(message, text)
        } finally {
            importing.unlock()
        }
    }

    private fun escape(text: String) = TextUtils.htmlEncode(text)

    private fun form(error: String = "", filled: String = "") = page("导入订阅到电视", """
        <p>粘贴 Clash / mihomo 格式的订阅地址，一行一个。</p>
        ${if (error.isEmpty()) "" else "<p class=bad>${escape(error)}</p>"}
        <form method=post onsubmit="b.disabled=true;b.textContent='正在导入，请稍等…'">
        <textarea name=urls rows=5 required autocapitalize=off autocorrect=off spellcheck=false placeholder="https://…">${escape(filled)}</textarea>
        <button id=b>发送到电视</button></form>
        <p class=note>这个网页没有加密，请只在自己家的网络里使用。</p>""")

    private fun page(title: String, body: String) = """<!doctype html><html lang=zh-CN><meta charset=utf-8>
        <meta name=viewport content="width=device-width,initial-scale=1"><title>MeowX TV</title><style>
        body{margin:0;padding:28px 20px;background:#0b0a10;color:#f4eef3;font:17px/1.55 system-ui,sans-serif}
        main{max-width:520px;margin:auto}h1{font-size:26px;margin:0 0 12px}p{margin:12px 0}
        textarea{box-sizing:border-box;width:100%;padding:14px;border:1px solid #4a4354;border-radius:14px;background:#1c1824;color:inherit;font:16px/1.5 ui-monospace,monospace}
        button{width:100%;margin-top:14px;padding:15px;border:0;border-radius:26px;background:#ffb3cd;color:#1c1721;font:600 17px system-ui,sans-serif}
        button:disabled{opacity:.6}.bad{color:#ff7a8a}.note{color:#a59eac;font-size:14px}</style><main><h1>${escape(title)}</h1>$body</main></html>"""
}
