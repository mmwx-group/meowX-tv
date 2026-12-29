package net.meowx.tv.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.Locale

/** null 表示只用内核直连。VPN 已接管本应用的流量，不再叠加系统 HTTP 代理。 */
internal fun subscriptionProxy(connected: Boolean, proxyOnly: Boolean, mode: String): Proxy? = when {
    !connected || mode == "direct" -> null
    proxyOnly -> Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", SystemProxy.PORT))
    else -> Proxy.NO_PROXY
}

/** 普通订阅优先走当前连接。节点失效时仍能从物理网络拉回新配置。设备凭据绝不进这条路径。 */
internal fun fetchSubscription(
    url: String, userAgent: String, push: Boolean, via: Proxy?,
    direct: (String, String, Boolean) -> Reply
): Reply {
    if (via == null) return direct(url, userAgent, push)
    val headers = mutableMapOf("User-Agent" to userAgent)
    if (push) headers["mmwx-refresh"] = "push"
    var target = runCatching { URI(url) }.getOrNull() ?: throw IOException("订阅地址格式无效")
    repeat(6) {
        if (target.rawAuthority.isNullOrEmpty() || target.scheme?.lowercase() !in listOf("http", "https")) {
            throw IOException("订阅地址必须是有效的 HTTP 或 HTTPS 地址")
        }
        val response = try {
            // 给失效的节点留有限的等待时间，以便及时走直连。
            subscriptionGet(target, headers, via, timeoutMs = 12_000)
        } catch (_: ConnectionFailure) {
            // 老电视的系统证书库也可能过旧，内核自带根证书，照常验证 HTTPS。
            return try {
                direct(url, userAgent, push)
            } catch (e: IOException) {
                throw IOException("当前线路不可用，直连重试失败（${e.message}）")
            }
        } catch (e: IOException) {
            if (e is OversizedSubscription) throw e
            // 系统异常可能带有完整订阅地址，不转发给界面和日志。
            throw IOException("读取订阅失败，请稍后重试")
        }
        when (response.status) {
            200 -> return response.reply ?: throw IOException("订阅响应无效")
            301, 302, 303, 307, 308 -> {
                val next = response.location?.let { runCatching { target.resolve(it) }.getOrNull() }
                    ?: throw IOException("订阅跳转地址无效")
                if (target.scheme.equals("https", true) && !next.scheme.equals("https", true)) {
                    throw IOException("订阅跳转地址必须使用 HTTPS")
                }
                target = next
            }
            else -> throw IOException("服务器回了 HTTP ${response.status}")
        }
    }
    throw IOException("订阅跳转次数过多")
}

private class ConnectionFailure : IOException()
private class OversizedSubscription : IOException("订阅内容过大")

/** 只发一次请求。设备订阅由 SubscriptionDevice 逐跳核对主控来源，不能让网络库自动跟随跳转。 */
internal fun subscriptionGet(
    uri: URI, headers: Map<String, String>, via: Proxy?, timeoutMs: Int = 30_000
): SubscriptionDevice.Response {
    val url = uri.toURL()
    val conn = (if (via == null) url.openConnection() else url.openConnection(via)) as HttpURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = minOf(timeoutMs, 15_000)
        conn.readTimeout = timeoutMs
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        val status = try { conn.responseCode } catch (_: IOException) { throw ConnectionFailure() }
        if (status < 0) throw ConnectionFailure()
        if (status != 200) return SubscriptionDevice.Response(status, conn.getHeaderField("Location"))
        val body = ByteArrayOutputStream()
        conn.inputStream.use { stream ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                if (body.size() + n >= 64 * 1024 * 1024) throw OversizedSubscription()
                body.write(buf, 0, n)
            }
        }
        val meta = JSONObject()
        conn.headerFields.forEach { (name, values) ->
            if (name != null) meta.put(name.lowercase(Locale.ROOT), JSONArray(values))
        }
        return SubscriptionDevice.Response(status, reply = Reply(body.toString("UTF-8"), meta))
    } finally {
        conn.disconnect()
    }
}
