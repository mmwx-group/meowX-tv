package net.meowx.tv.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import net.meowx.tv.MainActivity
import net.meowx.tv.core.text
import org.json.JSONObject

class HomePage(host: MainActivity) : Page(host) {
    private val chip = ui.text("", 13, bold = true).apply { setPadding(ui.px(12), ui.px(6), ui.px(12), ui.px(6)) }
    private val title = ui.text("", 44, bold = true)
    private val detail = ui.text("", 15, Palette.T2, lines = 2).apply { maxWidth = ui.px(560) }
    private val node = ui.text("", 23, bold = true).apply { maxWidth = ui.px(420) }
    private val path = ui.text("", 12, Palette.T2).apply { maxWidth = ui.px(420) }
    private val delay = ui.text("", 14, bold = true).apply { setPadding(ui.px(9), ui.px(5), ui.px(9), ui.px(5)) }
    private val exit = ui.column(ui.row(node, delay, gap = 14), path, gap = 6)
    private val toggle = ui.button("连接", primary = true) { host.toggle() }.apply { minWidth = ui.px(150) }
    private val change = ui.button("切换节点") { host.open(MainActivity.NODES, focusPage = true) }
    private val modes = MODES.map { (id, label) ->
        ui.text(label, 14, bold = true).apply {
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            setPadding(ui.px(19), ui.px(11), ui.px(19), ui.px(11))
            background = ui.states(ui.box(0, 24), ui.box(Palette.FOCUS, 24), ui.box(0x38FFFFFF, 24))
            setTextColor(ui.colors(Palette.T2, Palette.INK, Palette.T1))
            setOnClickListener { setMode(id) }
        }
    }
    private val segments = ui.row(*modes.toTypedArray()).apply {
        background = ui.box(Palette.FILL, 28)
        setPadding(ui.px(4), ui.px(4), ui.px(4), ui.px(4))
    }
    private val down = Metric("↓ 下载")
    private val up = Metric("↑ 上传")
    private val total = Metric("Σ 本次流量")
    private val time = Metric("◷ 运行时长")
    private val profile = ui.text("", 15, bold = true)
    private val bar = UsageBar(host, ui.px(3).toFloat()).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.px(5)) }
    private val usage = ui.text("", 11, Palette.T2, lines = 2)
    private val usageCard = ui.glass(ui.text("配置文件", 12, Palette.T2), profile, bar, usage, gap = 7)
    private val cards = LinearLayout(host).apply {
        for (metric in listOf(down, up, total, time)) addView(metric.view, weight(1f, MATCH_PARENT).apply { rightMargin = ui.px(12) })
        addView(usageCard, weight(1.6f, MATCH_PARENT))
    }

    private inner class Metric(label: String) {
        val value: TextView = ui.text("—", 20, bold = true)
        val view = ui.glass(ui.text(label, 12, Palette.T2), value, gap = 9)
    }

    override val view: View = ui.column(
        chip, title.also { it.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ui.px(14) } },
        detail.also { it.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ui.px(10) } },
        ui.space(), exit, ui.space(), ui.row(toggle, change, segments, gap = 14), ui.space(),
        cards.also { it.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.px(122)) })
    override val entry: View get() = toggle

    private fun setMode(id: String) {
        for ((i, mode) in MODES.withIndex()) modes[i].isActivated = mode.first == id
        core.run({ core.call("mode", JSONObject().put("mode", id)) }) { it.onFailure(host::toast) }
    }

    override fun update(state: JSONObject) {
        val status = state.text("state")
        val connected = status == "connected"
        val error = state.text("error")
        val profile = state.optJSONObject("profile")
        val mode = state.text("mode")
        val color = if (connected) Palette.GOOD else if (status == "connecting") Palette.MID else Palette.T2
        val label = MODES.firstOrNull { it.first == mode }?.second ?: "规则"
        chip.show("●  " + when {
            connected && state.optBoolean("proxying") -> "${label}模式 · 本机代理"
            connected -> "${label}模式 · 保护中"
            status == "connecting" -> "正在连接"
            else -> "${label}模式 · 未连接"
        })
        chip.setTextColor(color)
        chip.background = ui.box(Palette.soft(color), 16)
        title.show(if (connected) "已连接" else if (status == "connecting") "正在连接…" else "未连接")
        detail.setTextColor(if (error.isNotEmpty() && !connected) Palette.BAD else Palette.T2)
        detail.show(when {
            connected && state.optBoolean("proxying") -> if (state.optBoolean("proxySet")) "系统代理已指向本机，只对遵守系统代理的应用有效"
                else "还差一步：到电视的网络设置里把代理填成 127.0.0.1，端口 7890"
            connected && state.optBoolean("clockWrong") -> "电视的时间不对，请到系统设置里打开自动校时"
            connected -> "已运行 ${Format.span(state.optLong("seconds"))}"
            error.isNotEmpty() -> error
            profile == null -> "还没有配置文件：到「设置」用手机扫码发送"
            else -> "按「连接」开始"
        })
        val now = state.optJSONObject("exit")
        exit.visibility = if (now == null) View.INVISIBLE else View.VISIBLE
        if (now != null) {
            node.show(Flags.show(host, now.text("name"), node.textSize))
            path.show(Flags.show(host, now.text("path"), path.textSize))
            path.visible(now.text("path").isNotEmpty())
            val ms = now.optInt("delay")
            delay.visible(ms != 0 && now.text("path").isNotEmpty())
            delay.show(Format.delay(ms))
            delay.setTextColor(Palette.delay(ms))
            delay.background = ui.box(Palette.soft(Palette.delay(ms)), 7)
        }
        toggle.show(if (status == "idle") "连接" else "断开")
        for ((i, item) in MODES.withIndex()) modes[i].isActivated = item.first == mode
        val rate = state.optJSONObject("rate")
        val sum = state.optJSONObject("total")
        down.value.show(if (rate == null) "—" else Format.size(rate.optLong("down")) + "/s")
        up.value.show(if (rate == null) "—" else Format.size(rate.optLong("up")) + "/s")
        total.value.show(if (sum == null) "—" else Format.size(sum.optLong("down") + sum.optLong("up")))
        time.value.show(if (connected) Format.span(state.optLong("seconds")) else "—")
        this.profile.show(profile?.text("name") ?: "还没有")
        val limit = profile?.optLong("total") ?: 0
        bar.visible(limit > 0)
        if (limit > 0) bar.fraction = profile!!.optLong("used").toFloat() / limit
        usage.show(if (profile == null) "" else Format.usage(profile.optLong("used"), limit, profile.optLong("expire"), "\n"))
    }

    companion object { val MODES = listOf("rule" to "规则", "global" to "全局", "direct" to "直连") }
}
