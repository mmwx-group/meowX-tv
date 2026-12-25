package net.meowx.tv.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import net.meowx.tv.MainActivity
import net.meowx.tv.core.strings
import net.meowx.tv.core.text
import org.json.JSONArray
import org.json.JSONObject
import java.text.Collator
import java.util.Locale

/** 分应用代理：选哪些应用走、哪些不走。每按一次就存下来，离开这一页时才重建隧道，免得挑一个断一次 */
class AppsPage(host: MainActivity) : Page(host) {
    private class App(val name: String, val label: String, val info: ResolveInfo, var icon: Bitmap? = null)

    private var apps: List<App> = emptyList()
    private val saved = host.state?.optJSONObject("settings") ?: JSONObject()
    private var mode = saved.text("appMode")
    private val chosen = LinkedHashSet(saved.optJSONArray("apps").strings())
    private val side = ui.px(38)

    private val items = object : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(position: Int): Any = apps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup): View = (old as? Card ?: Card()).apply { set(apps[position]) }
    }
    private val grid = KeepGrid(host).apply {
        numColumns = 3
        horizontalSpacing = ui.px(12)
        verticalSpacing = ui.px(12)
        adapter = items
        setOnItemClickListener { _, _, position, _ ->
            val name = apps[position].name
            if (!chosen.remove(name)) chosen += name
            save()
        }
    }
    private val modes = listOf("" to "全部应用", "only" to "只代理选中的", "skip" to "选中的不走代理").map { (key, label) ->
        key to ui.button(label) { mode = key; save() }.apply {
            background = ui.states(ui.box(Palette.FILL, 30), ui.box(Palette.FOCUS, 30), ui.box(Palette.soft(Palette.PINK), 30, Palette.PINK))
            setTextColor(ui.colors(Palette.T1, Palette.INK, Palette.PINK))
        }
    }
    private val hint: TextView = ui.text("", 14, Palette.T2, lines = 2)

    override val view: View = ui.column(ui.text("分应用代理", 28, bold = true), ui.row(*modes.map { it.second }.toTypedArray(), gap = 12), hint, gap = 14).apply {
        addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.px(14) })
    }
    override val entry: View get() = modes.first { it.first == mode }.second

    init {
        grid.id = View.generateViewId()
        for ((_, button) in modes) { button.id = View.generateViewId(); button.nextFocusDownId = grid.id }
        show()
        load()
    }

    override fun onHide() = core.run({ core.call("appsApply") }) { it.onFailure(host::toast) }

    private fun show() {
        for ((key, button) in modes) button.isActivated = key == mode
        grid.nextFocusUpId = entry.id
        grid.visible(mode.isNotEmpty())
        hint.show(when {
            mode.isEmpty() -> "所有应用都走代理，按分流规则决定哪些直连"
            chosen.isEmpty() -> "还没有选应用，现在仍然是全部走代理"
            mode == "only" -> "已选 ${chosen.size} 个，只有它们走代理，别的应用直连"
            else -> "已选 ${chosen.size} 个，它们直连，别的应用走代理"
        } + if (host.state?.text("state") == "connected") "。离开这一页时生效，会断开重连一次" else "")
        items.notifyDataSetChanged()
    }

    private fun save() {
        show()
        val args = JSONObject().put("mode", mode).put("list", JSONArray(chosen.toList()))
        core.run({ core.call("apps", args) }) { it.onFailure(host::toast) }
    }

    /** 名字先出来，图标后面补：老盒子上解一百个图标要几秒 */
    private fun load() = core.run({
        val manager = host.packageManager
        val collator = Collator.getInstance(Locale.CHINA)
        @Suppress("DEPRECATION")
        listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
            .flatMap { manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
            .distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != host.packageName }
            .map { App(it.activityInfo.packageName, it.activityInfo.applicationInfo.loadLabel(manager).toString(), it) }
            .sortedWith { a, b -> collator.compare(a.label, b.label) }.sortedByDescending { it.name in chosen }
    }) { result ->
        result.onSuccess { list ->
            apps = list
            // 卸载了的不留在名单里，不然「已选几个」对不上
            if (list.isNotEmpty() && chosen.retainAll(list.map { it.name }.toSet())) save() else show()
            icons(0)
        }.onFailure(host::toast)
    }

    private fun icons(from: Int) {
        val part = apps.drop(from).take(12)
        if (part.isEmpty() || host.isDestroyed) return
        core.run({
            for (app in part) app.icon = runCatching {
                val drawable = app.info.activityInfo.applicationInfo.loadIcon(host.packageManager)
                Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { drawable.setBounds(0, 0, side, side); drawable.draw(Canvas(it)) }
            }.getOrNull()
        }) { items.notifyDataSetChanged(); icons(from + 12) }
    }

    @SuppressLint("ViewConstructor")
    private inner class Card : LinearLayout(host) {
        private val icon = ImageView(host)
        private val label = ui.follow(ui.text("", 15, bold = true), Palette.T1, Palette.INK)
        private val tick = ui.text("✓", 12, Palette.INK, bold = true).apply { background = ui.box(Palette.PINK, 10); gravity = Gravity.CENTER }

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.px(14), 0, ui.px(14), 0)
            background = ui.states(ui.box(Palette.GLASS, 15, Palette.FILL), ui.box(Palette.FOCUS, 15), ui.box(Palette.GLASS, 15, 0xCCFFB3CD.toInt(), 1.5f))
            layoutParams = AbsListView.LayoutParams(MATCH_PARENT, ui.px(66))
            addView(icon, LayoutParams(side, side))
            addView(label, LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ui.px(12); rightMargin = ui.px(8) })
            addView(tick, LayoutParams(ui.px(20), ui.px(20)))
        }

        fun set(app: App) {
            icon.setImageBitmap(app.icon)
            label.show(app.label)
            isActivated = app.name in chosen
            tick.visibility = if (isActivated) VISIBLE else INVISIBLE
        }
    }
}
