package net.meowx.tv.core

import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 主控实时通道的宿主这一侧（通道本身在内核里，规格 miaomiaowuC Design/entry-realtime.md）：告诉内核该连哪些主控，
 * 收到「订阅变了」就重拉那几份。节点入口切换由内核自己处理。逻辑同 meowX-android 的 panel/realtime.dart。
 */
internal class Realtime(private val kernel: Kernel, private val profiles: Profiles, private val account: Account) {
    private var sent = ""
    private var retryAt = 0L
    private var failures = 0

    private fun login(): String? = normalize(account.base)?.takeIf { account.token.isNotEmpty() }

    /** 这份订阅归哪个主控 */
    private fun baseOf(profile: JSONObject, login: String?): String? {
        val channel = normalize(profile.text("realtimeUrl"))
        val own = normalize(profile.text("url"))
        if (login != null && (channel == login || own != null && Uri.parse(own).host == Uri.parse(login).host)) return login
        return channel ?: own
    }

    /** 登录、订阅、当前档变了之后调；没变化时不打扰内核 */
    fun configure() {
        val login = login()
        val current = profiles.currentId()
        val channels = JSONArray()
        if (login != null) channels.put(json("base" to login, "token" to account.token))
        val subs = JSONArray()
        val readonly = sortedMapOf<String, JSONObject>()
        var source: String? = null
        for (profile in profiles.all()) {
            val base = baseOf(profile, login)
            if (profile.text("id") == current) source = base
            if (base == null) continue
            if (profile.text("key").isNotEmpty() && profile.text("rev").isNotEmpty()) {
                subs.put(json("base" to base, "key" to profile.text("key"), "rev" to profile.text("rev")))
            }
            if (base == login || profile.text("realtime").isEmpty() || normalize(profile.text("realtimeUrl")) == null) continue
            // 一个主控一条：优先当前在用的，其次最近拉过的
            val known = readonly[base]
            val better = known == null || known.text("id") != current &&
                (profile.text("id") == current || profile.optLong("updated") > known.optLong("updated"))
            if (better) readonly[base] = profile
        }
        for ((base, profile) in readonly) channels.put(json("base" to base, "rt" to profile.text("realtime")))
        val plan = json("op" to "configure", "channels" to channels, "subs" to subs, "activeSource" to source)
        if (plan.toString() == sent) return
        kernel.objectOf("meowRealtime", plan)
        sent = plan.toString()
    }

    /** 处理主控推来的订阅变更。返回当前在用的那份是不是变了（要重新装载） */
    fun drain(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < retryAt) return false
        val items = kernel.objectOf("meowRealtime", json("op" to "pending")).optJSONArray("items").objects()
        if (items.isEmpty()) return false
        val login = login()
        val done = JSONArray()
        val refreshed = mutableSetOf<String>()
        var reload = false
        var failed = false
        for (item in items) {
            var ok = true
            for (profile in profiles.all()) {
                val id = profile.text("id")
                if (profile.text("url").isEmpty() || id in refreshed || baseOf(profile, login) != item.text("base")) continue
                val key = item.text("key")
                if (key.isNotEmpty() && profile.text("key").isNotEmpty()) {
                    if (profile.text("key") != key) continue
                    if (profile.text("rev").isNotEmpty() && profile.text("rev") == item.text("rev")) continue
                }
                try {
                    profiles.refresh(profile, push = true)
                    refreshed += id
                    if (id == profiles.currentId() && profiles.changedBody) reload = true
                } catch (e: Exception) {
                    Log.w(TAG, "pushed refresh: ${e.message}")
                    ok = false
                    failed = true
                }
            }
            if (ok) done.put(json("base" to item.text("base"), "key" to item.text("key"), "rev" to item.text("rev")))
        }
        if (done.length() > 0) kernel.objectOf("meowRealtime", json("op" to "ack", "items" to done))
        // 失败的 1、2、4… 分钟后再试，封顶 30 分钟
        failures = if (failed) failures + 1 else 0
        retryAt = if (failed) now + minOf(30L, 1L shl minOf(failures - 1, 5)) * 60_000 else 0
        configure()
        return reload
    }

    companion object {
        /** `scheme://host[:port]`，与内核同一口径 */
        fun normalize(raw: String): String? {
            if (raw.isBlank()) return null
            val uri = Uri.parse(if ("://" in raw) raw.trim() else "https://${raw.trim()}")
            val scheme = uri.scheme?.lowercase()
            if (scheme != "https" && scheme != "http" || uri.host.isNullOrEmpty()) return null
            return "$scheme://${uri.host!!.lowercase()}${if (uri.port > 0) ":${uri.port}" else ""}"
        }
    }
}
