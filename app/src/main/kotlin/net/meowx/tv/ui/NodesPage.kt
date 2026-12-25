package net.meowx.tv.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import net.meowx.tv.MainActivity
import net.meowx.tv.core.objects
import net.meowx.tv.core.text
import org.json.JSONObject

class NodesPage(host: MainActivity) : Page(host) {
    private var groups: List<JSONObject> = emptyList()
    private var members: List<JSONObject> = emptyList()
    private var group = ""
    private var now = ""
    private var testing = false
    private var ticks = 0

    private val groupItems: BaseAdapter = object : Items() {
        override fun getCount() = groups.size
        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val row = old ?: ui.column(ui.follow(ui.text("", 16, bold = true), Palette.T1, Palette.INK, Palette.PINK),
                ui.follow(ui.text("", 12), Palette.T2, Palette.INK2), gap = 7).apply {
                setPadding(ui.px(15), ui.px(13), ui.px(15), ui.px(13))
                background = ui.states(ui.box(Palette.FILL, 13), ui.box(Palette.FOCUS, 13),
                    ui.box(Palette.soft(Palette.PINK), 13, 0x99FFB3CD.toInt()))
                layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val item = groups[position]
            fill(row, 0, item.text("name"))
            fill(row, 1, item.text("now").ifEmpty { item.text("type") })
            row.isActivated = item.text("name") == group
            return row
        }
    }

    private val memberItems: BaseAdapter = object : Items() {
        override fun getCount() = members.size
        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val card = old as? Card ?: Card()
            card.set(members[position])
            return card
        }
    }

    private val list = KeepList(host).apply {
        dividerHeight = ui.px(8)
        adapter = groupItems
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            // 焦点移到哪组，右边就换成哪组
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                groups.getOrNull(position)?.let { if (it.text("name") != group) choose(it.text("name")) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        setOnItemClickListener { _, _, position, _ -> choose(groups[position].text("name")); grid.requestFocus() }
    }
    private val heading = ui.text("", 25, bold = true).apply { maxWidth = ui.px(300) }
    private val summary = ui.text("", 13, Palette.T2).apply { maxWidth = ui.px(230) }
    private val test = ui.button("测速") { startTest() }.apply { setPadding(ui.px(20), ui.px(10), ui.px(20), ui.px(10)) }
    private val grid: KeepGrid = KeepGrid(host).apply {
        numColumns = 3
        horizontalSpacing = ui.px(12)
        verticalSpacing = ui.px(12)
        adapter = memberItems
        setOnItemClickListener { _, _, position, _ -> members.getOrNull(position)?.let(::select) }
    }
    private val empty = ui.text("", 16, Palette.T2, lines = 3).apply { gravity = Gravity.CENTER }
    private val content = LinearLayout(host).apply {
        addView(list, LinearLayout.LayoutParams(ui.px(230), MATCH_PARENT))
        addView(ui.column(ui.row(heading, summary, ui.space(), test, gap = 12), gap = 0).apply {
            addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.px(14) })
        }, weight(1f, MATCH_PARENT).apply { leftMargin = ui.px(28) })
    }
    override val view: View = FrameLayout(host).apply {
        clipChildren = false
        addView(content)
        addView(empty, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }
    override val entry: View? get() = if (groups.isEmpty()) null else list

    init {
        // 按位置找的话，从网格往上会越过测速按钮，直接到顶部的 Tab
        for (v in listOf(list, test, grid)) v.id = View.generateViewId()
        grid.nextFocusUpId = test.id
        grid.nextFocusLeftId = list.id
        test.nextFocusDownId = grid.id
        test.nextFocusLeftId = list.id
        list.nextFocusRightId = grid.id
    }

    override fun onShow() { ticks = 0; reload() }

    override fun update(state: JSONObject) {
        ticks++
        // 自动选择的组会自己换节点，隔几秒看一眼；测速时每秒刷新
        if (ticks % 5 == 0) reload() else if (testing) loadMembers()
    }

    private fun reload() = core.run({ core.arrayOf("groups").objects() }) { result ->
        result.onSuccess { next ->
            empty.visible(next.isEmpty())
            content.visible(next.isNotEmpty())
            if (next.isEmpty()) empty.show("这份配置没有代理组")
            if (next.map(JSONObject::toString) != groups.map(JSONObject::toString)) {
                groups = next
                groupItems.notifyDataSetChanged()
            }
            if (next.none { it.text("name") == group }) {
                next.firstOrNull()?.let { choose(it.text("name")); list.setSelection(0) }
            } else loadMembers()
        }.onFailure {
            empty.visible(true)
            content.visible(false)
            empty.show(if (host.state?.optJSONObject("profile") == null) "先在「设置」里用手机扫码登录或发送配置文件" else it.message.orEmpty())
        }
    }

    private fun choose(name: String) {
        group = name
        members = emptyList()
        memberItems.notifyDataSetChanged()
        groupItems.notifyDataSetChanged()
        heading.show(Flags.show(host, name, heading.textSize))
        summary.show("")
        loadMembers(jump = true)
    }

    private fun loadMembers(jump: Boolean = false) {
        val asked = group
        core.run({ core.objectOf("members", JSONObject().put("group", asked)) }) { result ->
            if (asked != group) return@run
            result.onSuccess { reply ->
                val next = reply.optJSONArray("members").objects()
                now = reply.text("now")
                testing = reply.optBoolean("testing")
                test.show(if (testing) "正在测速…" else "测速")
                summary.show(Flags.show(host, "${next.size} 个节点" + if (now.isEmpty()) "" else " · $now", summary.textSize))
                val same = next.map(JSONObject::toString) == members.map(JSONObject::toString)
                members = next
                if (!same) memberItems.notifyDataSetChanged()
                if (jump) grid.setSelection(maxOf(0, next.indexOfFirst { it.text("name") == now }))
            }.onFailure(host::toast)
        }
    }

    private fun startTest() {
        val asked = group
        testing = true
        test.show("正在测速…")
        core.run({ core.call("test", JSONObject().put("group", asked)) }) { it.onFailure(host::toast) }
    }

    private fun select(member: JSONObject) {
        val target = groups.firstOrNull { it.text("name") == group } ?: return
        if (!target.optBoolean("selectable")) return host.toast("「$group」会自动选节点，不能手动选")
        now = member.text("name")
        memberItems.notifyDataSetChanged()
        core.run({ core.call("select", JSONObject().put("group", group).put("node", now)) }) { result ->
            result.onSuccess { reload() }.onFailure(host::toast)
        }
    }

    // MARK: 列表项

    private fun fill(row: View, index: Int, value: String) {
        val label = (row as ViewGroup).getChildAt(index) as TextView
        label.text = Flags.show(host, value, label.textSize)
    }

    private inner class Card : LinearLayout(host) {
        private val name = ui.follow(ui.text("", 15, bold = true), Palette.T1, Palette.INK)
        private val type = ui.follow(ui.text("", 12), Palette.T2, Palette.INK2)
        private val delay = ui.text("", 13, bold = true)
        private val tick = ui.text("✓", 12, Palette.INK, bold = true).apply {
            background = ui.box(Palette.PINK, 10)
            gravity = Gravity.CENTER
        }
        private var ms = 0

        init {
            orientation = VERTICAL
            setPadding(ui.px(15), ui.px(14), ui.px(15), ui.px(14))
            background = ui.states(ui.box(Palette.GLASS, 15, Palette.FILL), ui.box(Palette.FOCUS, 15), ui.box(Palette.GLASS, 15, 0xCCFFB3CD.toInt(), 1.5f))
            layoutParams = AbsListView.LayoutParams(MATCH_PARENT, ui.px(80))
            addView(row(name, tick, LayoutParams(ui.px(20), ui.px(20))), LayoutParams(MATCH_PARENT, 0, 1f))
            addView(row(type, delay, LayoutParams(WRAP_CONTENT, WRAP_CONTENT)), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        /** 父视图的状态要一层层传到文字上 */
        private fun row(left: View, right: View, size: LayoutParams) = LinearLayout(host).apply {
            isDuplicateParentStateEnabled = true
            gravity = Gravity.CENTER_VERTICAL
            addView(left, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(right, size.apply { leftMargin = ui.px(8) })
        }

        override fun setSelected(selected: Boolean) {
            super.setSelected(selected)
            delay.setTextColor(Palette.delay(ms, onLight = selected))
        }

        fun set(member: JSONObject) {
            name.text = Flags.show(host, member.text("name"), name.textSize)
            type.text = Flags.show(host, member.text("now").ifEmpty { member.text("type").lowercase() }, type.textSize)
            ms = member.optInt("delay")
            delay.text = Format.delay(ms)
            delay.setTextColor(Palette.delay(ms, onLight = isSelected))
            isActivated = member.text("name") == now
            tick.visibility = if (isActivated) View.VISIBLE else View.INVISIBLE
        }
    }

    private abstract class Items : BaseAdapter() {
        override fun getItem(position: Int): Any = position
        override fun getItemId(position: Int): Long = position.toLong()
    }
}
