package net.meowx.tv.ui

import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import net.meowx.tv.BuildConfig
import net.meowx.tv.MainActivity
import net.meowx.tv.core.text
import org.json.JSONObject

/** 「用手机发送」那块：二维码 + 一行提示。看得见时每秒问一次内核，监听也只在这时开着 */
class QrPanel(private val host: MainActivity, side: Number, private val method: String = "pair", private val received: (String) -> Unit = {}) {
    private val ui = host.ui
    private val code = QrView(host).apply { background = ui.box(0xFFFFFFFF.toInt(), 14) }
    private val hint = ui.text(HINT, 13, Palette.T2, lines = 4).apply { gravity = Gravity.CENTER }
    private var seen = -1
    val view: LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(code, LinearLayout.LayoutParams(ui.px(side), ui.px(side)))
        addView(hint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(14) })
    }

    fun poll() = host.core.run({ host.core.objectOf(method) }) { result ->
        result.onSuccess { s ->
            val error = s.text("error")
            code.set(s.optJSONObject("qr"))
            val message = error.ifEmpty { s.text("message") }
            // 网页那个二维码下面写上地址，电脑上也能照着打开
            hint.show(message.ifEmpty { s.text("url").ifEmpty { HINT } })
            hint.setTextColor(when {
                message.isEmpty() || s.optBoolean("busy") -> Palette.T2
                error.isNotEmpty() || !s.optBoolean("ok") -> Palette.BAD
                else -> Palette.GOOD
            })
            val count = s.optInt("received")
            if (seen in 0 until count) received(message)
            seen = count
        }.onFailure { hint.show(it.message.orEmpty()) }
    }

    fun stop() { host.core.run({ host.core.call("${method}Stop") }) {} }

    private companion object { const val HINT = "用手机上的 MeowX 扫码（手机和电视要在同一个网络）" }
}

class SettingsPage(host: MainActivity) : Page(host) {
    private val account = Row("账户") { accountTapped() }
    private val auto = Row("开机自动连接") { set("autoStart", !flag("autoStart")) }
    private val way = Row("连接方式") { switchWay() }
    private val proxy = Row("本机代理怎么用") { host.push(ProxyPage(host)) }
    private val apps = Row("分应用代理") { host.push(AppsPage(host)) }
    private val mkcloud = Row("Mkcloud IP 白名单") { MkcloudDialog(host).show() }
    private val diagnose = Row("诊断与测速") { host.push(DiagnosticsPage(host)) }
    private val update = Row("检查更新") { host.push(UpdatePage(host)) }
    private val qr = QrPanel(host, 190)
    private var state = JSONObject()

    override val view: View = LinearLayout(host).apply {
        addView(ScrollView(host).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, 0, 0, ui.px(20))
            addView(ui.column(account.view, auto.view, way.view, proxy.view, apps.view, mkcloud.view, diagnose.view, update.view,
                ui.text("MeowX TV ${BuildConfig.VERSION_NAME} · GPL-3.0 开源 · github.com/mmwx-group/meowX-tv", 12, Palette.T3), gap = 10))
        }, weight(1f, MATCH_PARENT))
        addView(ui.glass(ui.text("用手机发送", 17, bold = true), ui.text("把手机上的登录和配置文件发到这台电视", 12, Palette.T2, lines = 2), qr.view, gap = 9).apply {
            layoutParams = LinearLayout.LayoutParams(ui.px(270), WRAP_CONTENT).apply { leftMargin = ui.px(28) }
        })
    }
    override val entry: View get() = account.view

    private inner class Row(title: String, action: () -> Unit) {
        private val value: TextView = ui.follow(ui.text("", 14, bold = true), Palette.PINK, Palette.INK)
        private val detail: TextView = ui.follow(ui.text("", 12, lines = 3), Palette.T2, Palette.INK2)
        val view = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(ui.px(17), ui.px(13), ui.px(17), ui.px(13))
            background = ui.states(ui.box(Palette.GLASS, 14, Palette.FILL), ui.box(Palette.FOCUS, 14))
            addView(LinearLayout(host).apply {
                isDuplicateParentStateEnabled = true
                addView(ui.follow(ui.text(title, 16, bold = true), Palette.T1, Palette.INK), weight(1f))
                addView(value)
            })
            addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.px(6) })
            setOnClickListener { action() }
        }

        fun set(value: String, detail: String) {
            this.value.show(value)
            this.detail.show(detail)
            this.detail.visible(detail.isNotEmpty())
        }
    }

    private fun flag(name: String) = state.optJSONObject("settings")?.optBoolean(name) == true

    private fun set(name: String, on: Boolean) = core.run({ core.call(name, JSONObject().put("on", on)) }) { it.onSuccess { host.refresh() }.onFailure(host::toast) }

    override fun onShow() { qr.poll() }
    override fun onHide() { qr.stop() }

    override fun update(state: JSONObject) {
        this.state = state
        qr.poll()
        val user = state.optJSONObject("account") ?: JSONObject()
        if (user.optBoolean("loggedIn")) account.set("退出登录", "已登录 ${user.text("name")} · ${user.text("host")}")
        else account.set("账号密码登录", (if (user.text("name").isEmpty()) "" else "${user.text("name")} 的登录已过期，请重新登录。") + "手机上装了 MeowX 的话，扫右边的二维码更方便")
        auto.set(if (flag("autoStart")) "开" else "关",
            if (flag("autoStart")) "关机前连着，开机就自动连上。如果没有生效，请到电视自带的「管家」类应用里允许 MeowX TV 自启动" else "开机后要手动连接")
        way.set(if (flag("proxyOnly")) "本机代理" else "VPN",
            if (flag("proxyOnly")) "只对遵守系统代理的应用有效。电视支持 VPN 的话建议换回去" else "接管整台电视的流量。系统没有 VPN 功能时，可以改用本机代理")
        proxy.view.visible(flag("proxyOnly"))
        proxy.set(if (state.optBoolean("proxyAllowed")) "已授权" else "未授权", if (state.optBoolean("proxyAllowed")) "连接时自动设好系统代理，断开时清掉" else "授权后自动设系统代理，或者自己手动填")
        apps.view.visible(!flag("proxyOnly"))
        val chosen = state.optJSONObject("settings")?.optJSONArray("apps")?.length() ?: 0
        when (state.optJSONObject("settings")?.text("appMode").orEmpty().takeIf { chosen > 0 }) {
            "only" -> apps.set("只代理 $chosen 个", "只有选中的应用走代理，别的直连")
            "skip" -> apps.set("排除 $chosen 个", "选中的应用直连，别的走代理")
            else -> apps.set("全部应用", "可以让某些应用不走代理，或者只让某些应用走代理")
        }
        mkcloud.set("", "配置产品密钥，网络变化时自动添加直连公网 IPv4")
        diagnose.set("", "安卓 ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
        update.set(host.newVersion.ifEmpty { "" }.let { if (it.isEmpty()) "" else "有新版本 $it" }, "当前版本 ${BuildConfig.VERSION_NAME}")
    }

    private fun accountTapped() {
        if (state.optJSONObject("account")?.optBoolean("loggedIn") != true) return host.push(LoginPage(host))
        host.push(ConfirmPage(host, "退出登录？", "从这个主控导入的配置文件会一起删掉。", "退出登录") {
            core.run({ core.call("logout") }) { it.onSuccess { host.toast("已退出登录"); host.refresh() }.onFailure(host::toast) }
        })
    }

    private fun switchWay() {
        val on = !flag("proxyOnly")
        val change = { set("proxyOnly", on); if (on) host.push(ProxyPage(host)) }
        if (state.text("state") == "idle") return change()
        host.push(ConfirmPage(host, "换连接方式？", "现在的连接会断开，换好后再按「连接」。", "更换", change))
    }
}
