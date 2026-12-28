package net.meowx.tv.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/** 仅限已登录主控的原订阅。账号和设备的归属由主控判定。 */
internal class SubscriptionDevice(
    private val panel: () -> String,
    private val identity: (String) -> String,
    private val get: (URI, Map<String, String>) -> Response = ::secureGet
) {
    class Response(val status: Int, val location: String? = null, val reply: Reply? = null)

    /** 同一次取订阅的原始 UA 和兼容 UA 共用一个安装凭据。 */
    fun forSubscription(url: String, push: Boolean): ((String) -> Reply)? {
        val base = panel()
        val origin = trustedOrigin(url, base) ?: return null
        val key = try {
            identity(origin).also { check(KEY.matches(it)) }
        } catch (_: Exception) {
            throw IOException("无法读取本机订阅设备凭据，已保留原配置")
        }
        return { userAgent ->
            val headers = mutableMapOf(
                "User-Agent" to userAgent,
                "X-MeowX-Device-Platform" to "android-tv",
                "X-MeowX-Device-Key" to key
            )
            if (push) headers["mmwx-refresh"] = "push"
            fetch(URI(url), base, headers)
        }
    }

    private fun fetch(initial: URI, base: String, headers: Map<String, String>): Reply {
        var target = initial
        repeat(6) {
            val response = try {
                get(target, headers)
            } catch (_: Exception) {
                throw IOException("主控设备订阅连接失败，已保留原配置")
            }
            when (response.status) {
                200 -> return response.reply ?: throw IOException("订阅响应无效")
                301, 302, 303, 307, 308 -> {
                    val next = runCatching { target.resolve(response.location ?: error("missing")) }.getOrNull()
                    if (next == null || trustedOrigin(next.toString(), base) == null) {
                        throw IOException("主控订阅跳转地址不受信任，已保留原配置")
                    }
                    target = next
                }
                else -> {
                    val reason = when (response.status) {
                        400 -> "设备参数有误"
                        403 -> "设备已撤销或无订阅权限"
                        409 -> "设备名额已满或发生冲突"
                        503 -> "设备地址池或服务暂不可用"
                        else -> "服务器拒绝订阅请求"
                    }
                    throw IOException("$reason（HTTP ${response.status}），已保留原配置")
                }
            }
        }
        throw IOException("主控订阅重定向过多，已保留原配置")
    }

    companion object {
        private val PATH = Regex("^/(?:x/[^/]+|api/(?:clash/subscribe|user/package-subscribe|subscribe))/?$")
        private val KEY = Regex("^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$")
        private fun origin(u: URI): String? {
            if (!"https".equals(u.scheme, true) || u.rawUserInfo != null) return null
            val host = u.host?.lowercase(Locale.ROOT) ?: return null
            if (u.port != -1 && u.port !in 1..65535) return null
            return "https://$host" + if (u.port == -1 || u.port == 443) "" else ":${u.port}"
        }

        internal fun trustedOrigin(url: String, panel: String): String? = runCatching {
            val target = URI(url)
            val base = URI(panel)
            val source = origin(base) ?: return null
            if (origin(target) != source || target.normalize() != target) return null
            // 反代前缀属于已登录主控，不能向同域其他应用转发凭据。
            val prefix = base.rawPath.orEmpty().trimEnd('/')
            if (!target.rawPath.startsWith(prefix) || !PATH.matches(target.rawPath.substring(prefix.length))) return null
            if (Regex("%(?:2f|5c)", RegexOption.IGNORE_CASE).containsMatchIn(target.rawPath)) return null
            if (target.path.split('/').any { it == "." || it == ".." }) return null
            if (target.rawQuery.orEmpty().split('&').any {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8").equals("device_token", true)
                }) return null
            source
        }.getOrNull()

        // 旧内核的通用直连会自动转发自定义头。设备订阅单独使用平台 TLS 并逐跳验证，禁用响应缓存。
        private fun secureGet(uri: URI, headers: Map<String, String>): Response {
            val conn = uri.toURL().openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
                val status = conn.responseCode
                if (status != 200) return Response(status, conn.getHeaderField("Location"))
                val body = ByteArrayOutputStream()
                conn.inputStream.use { stream ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        if (body.size() + n > 64 * 1024 * 1024) throw IOException("订阅内容过大")
                        body.write(buf, 0, n)
                    }
                }
                val meta = JSONObject()
                conn.headerFields.forEach { (name, values) ->
                    if (name != null) meta.put(name.lowercase(Locale.ROOT), JSONArray(values))
                }
                return Response(status, reply = Reply(body.toString("UTF-8"), meta))
            } finally {
                conn.disconnect()
            }
        }
    }
}
