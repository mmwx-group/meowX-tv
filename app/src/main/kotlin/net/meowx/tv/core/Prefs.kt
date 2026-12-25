package net.meowx.tv.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 用户设置，存 `settings.json`。只由内核进程写。 */
internal class Prefs(home: File) {
    private val file = File(home, "settings.json")
    private var data = file.readJson()

    /** 出站模式 rule / global / direct；空 = 用配置文件里写的 */
    var mode: String get() = data.text("mode"); set(v) = put("mode", v)
    /** 连接方式：VPN，或只开本机代理端口（系统没有 VPN 功能时用） */
    var proxyOnly: Boolean get() = data.optBoolean("proxyOnly"); set(v) = put("proxyOnly", v)
    /** 关机前连着的话，开机自动连上 */
    var autoStart: Boolean get() = data.optBoolean("autoStart", true); set(v) = put("autoStart", v)
    /** 分应用代理：空 = 全部应用，only = 只有 [apps] 走代理，skip = [apps] 不走代理 */
    var appMode: String get() = data.text("appMode"); set(v) = put("appMode", v)
    var apps: List<String> get() = data.optJSONArray("apps").strings(); set(v) = put("apps", JSONArray(v))
    /** 本机代理接管前系统里原来的代理设置；null = 现在没有接管 */
    var savedProxy: String? get() = if (data.has("savedProxy")) data.text("savedProxy") else null
        set(v) = put("savedProxy", v)

    @Synchronized private fun put(key: String, value: Any?) {
        if (value == null) data.remove(key) else data.put(key, value)
        file.replaceWith(data.toString())
    }

    fun json(): JSONObject = json("mode" to mode, "proxyOnly" to proxyOnly, "autoStart" to autoStart,
        "appMode" to appMode, "apps" to JSONArray(apps))
}
