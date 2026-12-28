package net.meowx.tv.core

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** 登录过期：主控不认这个 token 了 */
internal class SessionExpired : IOException("登录已过期，请重新登录")

/** 妙妙屋X 主控账户，存 `account.json`。请求都走内核的加密通道（`meowPanelRpc`）。 */
internal class Account(home: File, private val kernel: Kernel, private val profiles: Profiles) {
    private val file = File(home, "account.json")
    @Volatile private var data = file.readJson()

    val base: String get() = data.text("base")
    val token: String get() = data.text("token")

    /** 给界面的，不带 token */
    fun json(): JSONObject = json("base" to base, "host" to Profiles.host(base), "loggedIn" to token.isNotEmpty(),
        "name" to data.text("nickname").ifEmpty { data.text("username") })

    private fun save(next: JSONObject) {
        file.replaceWith(next.toString())
        data = next
    }

    private fun rpc(base: String, path: String, payload: JSONObject = JSONObject(), method: String = "POST", token: String = ""): JSONObject {
        val reply = kernel.objectOf("meowPanelRpc", json("base" to base, "path" to path, "method" to method,
            "payload" to payload, "token" to token, "agent" to Profiles.USER_AGENT.substringAfter(' ')))
        val body = reply.opt("body") as? JSONObject ?: json("data" to reply.opt("body"))
        if (token.isNotEmpty() && token == this.token && body.text("error").equals("unauthorized", true)) {
            // 只清 token：正在用的订阅不能因为登录过期突然没了
            save(JSONObject(data.toString()).put("token", ""))
            throw SessionExpired()
        }
        return body
    }

    private fun failure(body: JSONObject, fallback: String) =
        IOException(body.text("error").ifEmpty { body.text("message") }.ifEmpty { fallback })

    /** 登录成功返回空串；要两步验证返回它的一次性令牌 */
    private fun finish(base: String, body: JSONObject): String {
        if (body.optBoolean("requires_2fa")) return body.text("two_factor_token")
        val token = body.text("token")
        if (token.isEmpty()) throw failure(body, "登录失败")
        save(json("base" to base, "token" to token, "username" to body.text("username"),
            "nickname" to body.text("nickname"), "avatar" to body.text("avatar_url")))
        return ""
    }

    fun login(host: String, username: String, password: String): String {
        val base = normalize(host)
        return finish(base, rpc(base, "/login", json("username" to username, "password" to password,
            "remember_me" to true, "turnstile_token" to "")))
    }

    fun second(host: String, ticket: String, code: String, recovery: Boolean): String {
        val base = normalize(host)
        return finish(base, if (recovery) rpc(base, "/login/recovery", json("two_factor_token" to ticket, "recovery_code" to code))
            else rpc(base, "/login/2fa", json("two_factor_token" to ticket, "code" to code)))
    }

    /** 手机发来的 `miaomiaowu://login?host=…&code=…` */
    fun loginLink(link: String) {
        val uri = Uri.parse(link)
        val code = uri.getQueryParameter("code").orEmpty()
        if (uri.scheme != "miaomiaowu" || uri.host != "login" || code.isEmpty()) throw IOException("登录码不对，请重新扫码")
        val base = normalize(uri.getQueryParameter("host").orEmpty())
        if (finish(base, rpc(base, "/login/qr", json("code" to code))).isNotEmpty()) throw IOException("登录失败")
    }

    /** 账户下的订阅 */
    fun subscriptions(): List<JSONObject> {
        if (token.isEmpty()) return emptyList()
        val body = rpc(base, "/subscriptions", method = "GET", token = token)
        val list = listOf("subscriptions", "items", "data").firstNotNullOfOrNull { body.optJSONArray(it) }
        if (list == null && body.text("error").isNotEmpty()) throw failure(body, "拿不到订阅列表")
        return list.objects()
    }

    fun url(subscription: JSONObject): String {
        val path = subscription.text("subscription_path")
        if (path.isEmpty()) {
            return Uri.parse("$base/api/clash/subscribe").buildUpon().appendQueryParameter("token", subscriptionToken())
                .appendQueryParameter("filename", subscription.text("filename")).appendQueryParameter("t", "clash").build().toString()
        }
        val uri = Uri.parse(if (path.startsWith("/")) base + path else "$base/$path")
        // 短链自带凭证，原样用；其余要补订阅令牌，不然主控回「订阅已过期」的占位配置
        val target = java.net.URI(uri.toString())
        if (SubscriptionDevice.isManualLink(target) ||
            uri.path.orEmpty().removePrefix(java.net.URI(base).path.trimEnd('/')).startsWith("/x/") ||
            uri.getQueryParameter("token") != null) return uri.toString()
        return uri.buildUpon().appendQueryParameter("token", subscriptionToken()).build().toString()
    }

    private fun subscriptionToken(): String {
        val body = rpc(base, "/user/token", method = "GET", token = token)
        return body.text("token").ifEmpty { throw failure(body, "拿不到订阅令牌") }
    }

    fun import(subscription: JSONObject): JSONObject =
        profiles.import(url(subscription), subscription.text("name").ifEmpty { subscription.text("filename") })

    /** 登录后：账户里正好一份订阅、本机又没有配置时直接导入。返回导入了没有 */
    fun importOnly(): Boolean {
        if (profiles.all().isNotEmpty()) return false
        import(subscriptions().singleOrNull() ?: return false)
        return true
    }

    /** 主动退出：从这个主控导入的配置一起删掉，用户的配置不该留在电视上 */
    fun logout() {
        val host = Profiles.host(base)
        if (host.isNotEmpty()) {
            profiles.remove(profiles.all().filter { Profiles.host(it.text("url")) == host }.map { it.text("id") }.toSet())
            runCatching { kernel.objectOf("meowRealtime", json("op" to "clear", "source" to (Realtime.normalize(base) ?: base))) }
        }
        save(json("base" to base))
    }

    companion object {
        private val PAGES = setOf("login", "app-login", "change-password", "settings", "nodes", "packages", "subscription",
            "subscribe-files", "user-exits", "user", "dashboard", "subscriptions", "x", "t", "api")

        /** 用户填的主控地址：补 https、去掉页面路径，保留反代的路径前缀 */
        fun normalize(raw: String): String {
            val input = raw.trim()
            val uri = Uri.parse(if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*").matches(input)) input else "https://$input")
            if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrEmpty() || uri.userInfo != null || ' ' in uri.host!!) {
                throw IOException("请输入有效的主控地址")
            }
            val prefix = uri.pathSegments.takeWhile { it !in PAGES }.filter(String::isNotEmpty)
            return "${uri.scheme!!.lowercase()}://${uri.encodedAuthority}" + prefix.joinToString("") { "/$it" }
        }
    }
}
