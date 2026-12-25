package net.meowx.tv.ui

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import net.meowx.tv.MainActivity
import net.meowx.tv.core.objects
import net.meowx.tv.core.text
import org.json.JSONArray
import org.json.JSONObject

class ProfilesPage(host: MainActivity) : Page(host) {
    private val list = ui.column()
    private val add = ui.button("输入订阅地址") { host.push(UrlPage(host)) }
    private val web = ui.button("用手机浏览器导入") { host.push(WebImportPage(host)) }
    private var shown = ""
    private var remote: List<JSONObject> = emptyList()
    private var busy = ""   // 正在更新 / 导入的那一项
    private var first: View? = null

    override val view: View = ScrollView(host).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        isFillViewport = true
        setPadding(0, 0, 0, ui.px(20))
        addView(ui.column(ui.row(ui.text("配置文件", 25, bold = true), ui.space(), web, add, gap = 14), list, gap = 16))
    }
    override val entry: View get() = first ?: add

    override fun onShow() {
        reload()
        if (host.state?.optJSONObject("account")?.optBoolean("loggedIn") == true) {
            core.run({ core.arrayOf("remote").objects() }) { result ->
                result.onSuccess { remote = it; reload() }.onFailure(host::toast)
            }
        } else remote = emptyList()
    }

    private var ticks = 0
    override fun update(state: JSONObject) { if (++ticks % 5 == 0) reload() }

    private fun reload() = core.run({ core.objectOf("profiles") }) { result -> result.onSuccess(::render).onFailure(host::toast) }

    private fun render(data: JSONObject) {
        val key = "$data$remote$busy"
        if (key == shown) return
        shown = key
        val focused = list.findFocus()?.tag   // 重画之后焦点放回同一颗按钮
        if (focused != null) add.requestFocus()
        list.removeAllViews()
        first = null
        val profiles = data.optJSONArray("list").objects()
        val current = data.text("current")
        for (p in profiles) {
            val id = p.text("id")
            val active = id == current
            val total = p.optLong("total")
            val card = card("use:$id", (if (active) "✓  " else "") + p.text("name"), listOfNotNull(
                Format.usage(p.optLong("used"), total, p.optLong("expire")).ifEmpty { null }, Format.ago(p.optLong("updated"))).joinToString(" · "),
                active, if (total > 0) p.optLong("used").toFloat() / total else null) {
                if (!active) act("use:$id", "use", JSONObject().put("id", id), "已切换到 ${p.text("name")}")
            }
            val row = LinearLayout(host).apply { clipChildren = false; addView(card, weight(1f)) }
            if (p.optBoolean("refreshable")) row.addView(side("refresh:$id", if (busy == "refresh:$id") "更新中…" else "更新") {
                act("refresh:$id", "refresh", JSONObject().put("id", id), "已更新 ${p.text("name")}")
            })
            row.addView(side("remove:$id", "删除") {
                host.push(ConfirmPage(host, "删除「${p.text("name")}」？", "电视上的这份配置会被删掉，手机和主控上的不受影响。", "删除") {
                    act("remove:$id", "remove", JSONObject().put("id", id), "已删除")
                })
            })
            add(row)
        }
        val extra = remote.filter { r -> profiles.none { it.text("name") == title(r) } }
        if (extra.isNotEmpty()) add(ui.text("账户里的其他订阅", 14, Palette.T2))
        for (r in extra) add(card("import:${title(r)}", title(r), if (busy == "import:${title(r)}") "正在导入…" else "按确认键导入到这台电视", false, null) {
            act("import:${title(r)}", "importRemote", JSONObject().put("subscription", r), "已导入 ${title(r)}")
        })
        if (profiles.isEmpty() && extra.isEmpty()) {
            add(ui.text("还没有配置文件。到「设置」用手机扫码发送，或在这里输入订阅地址。", 15, Palette.T2, lines = 2))
        }
        if (focused != null) (list.findViewWithTag(focused) ?: entry).requestFocus()
    }

    private fun title(r: JSONObject) = r.text("name").ifEmpty { r.text("filename") }
    private fun add(row: View) = list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ui.px(12) })

    private fun card(tag: String, name: String, detail: String, active: Boolean, usage: Float?, action: () -> Unit): View {
        val card = ui.column(ui.follow(ui.text(name, 17, bold = true), Palette.T1, Palette.INK, Palette.PINK),
            ui.follow(ui.text(detail, 13), Palette.T2, Palette.INK2), gap = 8)
        if (usage != null) card.addView(UsageBar(host, ui.px(3).toFloat()).apply { fraction = usage },
            LinearLayout.LayoutParams(MATCH_PARENT, ui.px(5)).apply { topMargin = ui.px(10) })
        card.tag = tag
        card.isFocusable = true
        card.isClickable = true
        card.isActivated = active
        card.setPadding(ui.px(18), ui.px(15), ui.px(18), ui.px(15))
        card.background = ui.states(ui.box(Palette.GLASS, 15, Palette.FILL), ui.box(Palette.FOCUS, 15), ui.box(Palette.GLASS, 15, 0xCCFFB3CD.toInt(), 1.5f))
        card.setOnClickListener { action() }
        if (first == null || active) first = card
        return card
    }

    private fun side(tag: String, label: String, action: () -> Unit) = ui.button(label, action = action).apply {
        this.tag = tag
        setPadding(ui.px(18), 0, ui.px(18), 0)
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, ui.px(46)).apply { leftMargin = ui.px(12); gravity = android.view.Gravity.CENTER_VERTICAL }
    }

    private fun act(key: String, method: String, args: JSONObject, done: String) {
        if (busy.isNotEmpty()) return
        busy = key
        reload()
        core.run({ core.call(method, args) }) { result ->
            busy = ""
            result.onSuccess { host.toast(done) }.onFailure(host::toast)
            onShow()
        }
    }
}
