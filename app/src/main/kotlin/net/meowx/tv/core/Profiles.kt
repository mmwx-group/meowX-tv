package net.meowx.tv.core

import android.util.Base64
import net.meowx.tv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.util.UUID

/**
 * 本机的配置文件（订阅）。清单在 `profiles.json`，正文在 `profiles/<id>.yaml`，每份各记各的选中节点。只由内核进程读写。
 *
 * 一条清单：id、name、named（用户端指定过名字，更新时不被 profile-title 盖掉）、url、updated、used、total、expire、interval，
 * 以及主控给的 key / rev / realtimeUrl / realtime（实时推送用，规格 miaomiaowuC Design/entry-realtime.md §2.3）。
 */
internal class Profiles(
    home: File,
    private val kernel: Kernel,
    private val devices: SubscriptionDevice? = null,
    private val route: () -> Proxy? = { null }
) {
    private val index = File(home, "profiles.json")
    private val folder = File(home, "profiles")
    private var data = index.readJson()

    fun file(id: String) = File(folder, "$id.yaml")
    private fun selection(id: String) = File(folder, "$id.selected.json")

    @Synchronized fun all(): List<JSONObject> = data.optJSONArray("list").objects().map { JSONObject(it.toString()) }
    @Synchronized fun currentId(): String = data.text("current")
    fun current(): JSONObject? = all().let { list -> list.firstOrNull { it.text("id") == currentId() } }

    private fun save(list: List<JSONObject>, current: String) {
        data = json("current" to current, "list" to JSONArray(list))
        index.replaceWith(data.toString())
    }

    @Synchronized fun use(id: String) {
        val list = all()
        if (list.none { it.text("id") == id }) throw IOException("没有这份配置文件")
        save(list, id)
    }

    /** 删掉后当前档落到剩下的第一份 */
    @Synchronized fun remove(ids: Set<String>) {
        val left = all().filter { it.text("id") !in ids }
        save(left, currentId().takeIf { it !in ids } ?: left.firstOrNull()?.text("id").orEmpty())
        for (id in ids) { file(id).delete(); selection(id).delete() }
    }

    fun selected(id: String = currentId()): JSONObject = selection(id).readJson()
    @Synchronized fun select(group: String, node: String) =
        selection(currentId()).replaceWith(selected().put(group, node).toString())

    /** 导入一个地址并切过去；同一地址已经有了就更新它 */
    fun import(url: String, name: String = ""): JSONObject {
        val existing = all().firstOrNull { it.text("url") == url }
        val entry = existing ?: json("id" to UUID.randomUUID().toString(), "url" to url, "name" to name, "named" to name.isNotEmpty())
        return refresh(entry).also { use(it.text("id")) }
    }

    /** 返回成功几份、失败的原因。倒着导入，最后在用的就是列表里的第一份 */
    fun importAll(urls: List<String>): Pair<Int, List<String>> {
        val failed = mutableListOf<String>()
        for (url in urls.reversed()) runCatching { import(url) }.onFailure { failed += "${host(url)} 导入失败：${it.message}" }
        return urls.size - failed.size to failed
    }

    /** 登录登记只读响应头，绝不保存或切换配置，不回退到通用下载。 */
    fun registerDevice(url: String, base: String, current: () -> Boolean): Boolean {
        if (!current() || SubscriptionDevice.trustedOrigin(url, base) == null) return false
        val get = devices?.forSubscription(url, false) ?: return false
        if (!current()) return false
        return (get(USER_AGENT).header("x-meowx-device-id").toLongOrNull() ?: 0) > 0
    }

    /** 直接给正文的（ADB 导入、测试用），没有地址，也就不能更新 */
    fun importText(text: String, name: String): JSONObject {
        kernel.validate(text)
        val entry = json("id" to UUID.randomUUID().toString(), "url" to "", "name" to name, "named" to true,
            "updated" to System.currentTimeMillis())
        store(entry, text)
        use(entry.text("id"))
        return entry
    }

    /** 重新拉取。[push] = 主控推送触发：主控据此不发「订阅已拉取」通知。返回更新后的那条。 */
    fun refresh(entry: JSONObject, push: Boolean = false): JSONObject {
        val url = entry.text("url")
        if (url.isEmpty()) throw IOException("这份配置没有订阅地址，不能更新")
        val request = devices?.forSubscription(url, push) ?: { ua: String ->
            fetchSubscription(url, ua, push, route(), kernel::fetch)
        }
        var reply = request(USER_AGENT)
        // 有的服务看 UA 里有没有 clash 决定给什么：给成分享链接时换个 UA 再要一次
        if (isShareLinks(reply.text)) reply = request("clash.meta")
        if (isShareLinks(reply.text)) throw IOException("订阅返回的是分享链接列表，不是 Clash 配置，暂不支持；请换用 Clash 格式的订阅地址")
        kernel.validate(reply.text)
        val next = JSONObject(entry.toString())
        if (!next.optBoolean("named")) {
            next.put("name", title(reply.header("profile-title")) ?: next.text("name").ifEmpty { host(url) })
        }
        val usage = reply.header("subscription-userinfo").split(';').mapNotNull {
            val (key, value) = it.split('=', limit = 2).takeIf { p -> p.size == 2 } ?: return@mapNotNull null
            key.trim() to (value.trim().toDoubleOrNull()?.toLong() ?: 0)
        }.toMap()
        next.put("used", (usage["upload"] ?: 0) + (usage["download"] ?: 0)).put("total", usage["total"] ?: 0)
            .put("expire", usage["expire"] ?: 0).put("updated", System.currentTimeMillis())
            .put("interval", reply.header("profile-update-interval").toIntOrNull()?.takeIf { it > 0 } ?: 24)
            .put("key", reply.header("mmwx-sub-key")).put("rev", reply.header("mmwx-sub-rev"))
            .put("realtimeUrl", reply.header("mmwx-realtime-url")).put("realtime", reply.header("mmwx-realtime"))
        store(next, reply.text)
        return next
    }

    /** 正文与上次不同才算变了，调用方据此决定要不要重新装载 */
    @Volatile var changedBody = false
        private set

    @Synchronized private fun store(entry: JSONObject, text: String) {
        folder.mkdirs()
        val id = entry.text("id")
        val target = file(id)
        changedBody = !target.isFile || target.readText() != text
        if (changedBody) target.replaceWith(text)
        val list = all()
        val at = list.indexOfFirst { it.text("id") == id }
        save(if (at < 0) list + entry else list.mapIndexed { i, old -> if (i == at) entry else old }, currentId())
    }

    companion object {
        /** 开头的 mihomo/1.19.0 位置别动：订阅服务按它认格式；妙妙屋X 主控认 `MeowX/` */
        val USER_AGENT = "mihomo/1.19.0 MeowX/${BuildConfig.VERSION_NAME} (Android TV)"
        private val SCHEMES = setOf("vmess", "vless", "ss", "ssr", "trojan", "hysteria", "hysteria2", "hy2", "tuic", "anytls",
            "wireguard", "socks5", "mieru", "xwan")

        fun host(url: String): String = runCatching { URI(url.trim()).host }.getOrNull()?.lowercase().orEmpty()

        fun title(header: String): String? {
            val text = header.trim()
            if (!text.startsWith("base64:", true)) return text.ifEmpty { null }
            return runCatching { String(Base64.decode(text.substring(7).trim(), Base64.DEFAULT)).trim() }.getOrNull()?.ifEmpty { null }
        }

        fun isShareLinks(text: String): Boolean {
            fun mostly(body: String): Boolean {
                val lines = body.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                val links = lines.count { it.substringBefore("://", "").lowercase() in SCHEMES }
                return links > 0 && links * 2 >= lines.size
            }
            if (mostly(text)) return true
            val compact = text.filterNot(Char::isWhitespace)
            if (compact.isEmpty() || !compact.all { it.isLetterOrDigit() && it.code < 128 || it in "+/_-=" }) return false
            return runCatching {
                mostly(String(Base64.decode(compact.replace('-', '+').replace('_', '/'), Base64.DEFAULT)))
            }.getOrDefault(false)
        }
    }
}
