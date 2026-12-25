package net.meowx.tv.ui

import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.provider.Settings
import android.view.View
import android.widget.TextView
import net.meowx.tv.LocalAdb
import net.meowx.tv.MainActivity
import net.meowx.tv.core.lanAddress
import org.json.JSONObject

/** 「一键授权」那颗按钮：App 自己连电视的网络 ADB 执行 [command]。成不成由页面照实际权限判断，这里只管过程中的提示 */
private class Grant(private val host: MainActivity, private val command: String, private val say: (String, Int) -> Unit) {
    val button: TextView = host.ui.button("一键授权", primary = true) { start() }
    private var adb: LocalAdb? = null

    private fun start() {
        adb?.close()
        val mine = LocalAdb(host.filesDir)
        adb = mine
        say("正在连接电视的 ADB…", Palette.T2)
        val asking = { host.runOnUiThread { if (adb === mine) say("请在弹出的窗口里选「允许」，并勾上「一律允许」", Palette.PINK) } }
        host.core.run({ mine.run(command, asking) }) { result ->
            if (adb !== mine) return@run
            result.onSuccess { output -> say(if (output.isEmpty()) "已执行，正在确认…" else "电视回复：$output", Palette.T2) }
                .onFailure { say(if (it.message == "网络调试没有打开") CLOSED else it.message.orEmpty(), Palette.BAD) }
        }
    }

    private companion object {
        const val CLOSED = "电视的网络调试没有打开。到「开发者选项」里打开 USB 调试和网络调试（没有这一项就先在「关于」里连按几次版本号），再回来按一次"
    }
}

/** 开发者选项没开过时系统打不开那一页，退到设置首页 */
private fun MainActivity.openDeveloperOptions() {
    for (page in listOf(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, Settings.ACTION_SETTINGS)) {
        if (runCatching { startActivity(Intent(page)) }.isSuccess) return
    }
    toast("打不开系统设置，请从电视桌面进入")
}

private fun Ui.command(text: String) = text(text, 16, Palette.PINK, bold = true, lines = 3).apply {
    background = box(Palette.GLASS, 12, Palette.FILL)
    setPadding(px(16), px(12), px(16), px(12))
}

/** 还没有 VPN 授权：再弹一次窗；系统没有授权窗口（不少电视固件删掉了）就用 ADB，授权后自动连上；或改用本机代理 */
class AuthorizePage(host: MainActivity, reason: String, private val noDialog: Boolean) : SheetPage(host, reason) {
    private val retry = ui.button("再试一次") { host.pop(this); host.toggle() }
    private val grant = Grant(host, "appops set ${host.packageName} ACTIVATE_VPN allow", ::say)
    override val view = sheet(
        ui.text(if (noDialog) "不少电视的系统删掉了 VPN 授权窗口。可以改用 ADB 授权一次，以后都不用再弄。"
            else "按「再试一次」，在弹出的窗口里选「确定」。窗口一闪就没了的话，说明电视的系统删掉了它，可以改用 ADB 授权一次。", 16, Palette.T2, lines = 3),
        ui.row(*(if (noDialog) arrayOf(grant.button, retry) else arrayOf(retry, grant.button)),
            ui.button("开发者选项") { host.openDeveloperOptions() }, ui.button("改用本机代理") { useProxy() }, gap = 12),
        ui.text("一键授权不行的话，用同一个网络里的电脑依次运行：", 14, Palette.T2),
        ui.command("adb connect ${host.getSystemService(ConnectivityManager::class.java).lanAddress().ifEmpty { "电视的 IP 地址" }}:5555"),
        ui.command("adb shell appops set ${host.packageName} ACTIVATE_VPN allow"), width = 640, gap = 12)
    override val entry: View get() = if (noDialog) grant.button else retry

    override fun update(state: JSONObject) {
        if (runCatching { VpnService.prepare(host) == null }.getOrDefault(false)) {
            host.pop(this)
            host.toast("已授权，正在连接")
            host.core.connect()
        }
    }

    private fun useProxy() = core.run({ core.call("proxyOnly", JSONObject().put("on", true)) }) { result ->
        result.onSuccess { host.pop(this); host.push(ProxyPage(host)) }.onFailure(host::toast)
    }
}

class ProxyPage(host: MainActivity) : SheetPage(host, "本机代理") {
    private val done = ui.button("知道了") { host.pop(this) }
    private val command = "pm grant ${host.packageName} android.permission.WRITE_SECURE_SETTINGS"
    private var allowed = false
    private val grant = Grant(host, command) { text, color -> if (!allowed) say(text, color) }
    override val view = sheet(
        ui.text("内核只在电视本机开一个代理端口，不接管全部流量。只有遵守系统代理的应用才会走代理，不少播放器不遵守。", 16, Palette.T2, lines = 4),
        ui.text("自动设置（推荐）：用 ADB 授权一次，之后连接时自动设好，断开时自动清掉。别在连接中「强行停止」MeowX TV：代理会留在系统里，重新打开一次才会清掉", 15, lines = 3),
        ui.row(grant.button, ui.button("开发者选项") { host.openDeveloperOptions() }, done, gap = 12),
        ui.text("一键授权不行的话，用电脑运行：", 14, Palette.T2),
        ui.command("adb shell $command"),
        ui.text("手动设置：电视的 Wi-Fi 高级设置里，代理选「手动」，主机名 127.0.0.1，端口 7890。断开前记得改回「无」，否则电视会上不了网", 15, lines = 3),
        width = 640, gap = 12)
    override val entry: View get() = if (host.state?.optBoolean("proxyAllowed") == true) done else grant.button

    override fun update(state: JSONObject) {
        if (state.optBoolean("proxyAllowed") == allowed) return
        allowed = !allowed
        if (allowed) say("已经授权，连接时会自动设置系统代理", Palette.GOOD) else say("现在还没有授权")
    }
}
