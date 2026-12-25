package net.meowx.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import net.meowx.tv.core.text
import net.meowx.tv.ui.AuthorizePage
import net.meowx.tv.ui.Backdrop
import net.meowx.tv.ui.ConfirmPage
import net.meowx.tv.ui.HomePage
import net.meowx.tv.ui.LoginPage
import net.meowx.tv.ui.NodesPage
import net.meowx.tv.ui.Page
import net.meowx.tv.ui.Palette
import net.meowx.tv.ui.ProfilesPage
import net.meowx.tv.ui.SettingsPage
import net.meowx.tv.ui.SetupPage
import net.meowx.tv.ui.Ui
import net.meowx.tv.ui.visible
import org.json.JSONObject

/**
 * 界面只有这一个 Activity：上面四个 Tab，下面一页；登录、诊断这些盖在上面（[push] / [pop]）。
 * 遥控器只有方向键、确认、返回，页面之间的焦点怎么走都在 [Root] 里定。
 */
class MainActivity : Activity() {
    lateinit var core: CoreClient
        private set
    lateinit var ui: Ui
        private set
    /** 内核进程最近一次报的状态 */
    var state: JSONObject? = null
        private set
    var newVersion = ""
        private set
    /** 下载测速的服务器，按顺序试：Cloudflare 短时间测多了会回 429 */
    var downloads = listOf("http://speed.cloudflare.com/__down?bytes=50000000", "http://cachefly.cachefly.net/50mb.test",
        "http://mirrors.aliyun.com/ubuntu/ls-lR.gz")
        private set

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var backdrop: Backdrop
    private lateinit var main: View
    private lateinit var body: FrameLayout
    private lateinit var over: FrameLayout
    private lateinit var toast: TextView
    private lateinit var tabs: List<TextView>
    private lateinit var pages: List<Page>
    private var current = HOME
    private val stack = ArrayList<Page>()
    private var started = false
    private var consentMissing = false

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val manager = getSystemService(ActivityManager::class.java)
        val total = ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem
        ui = Ui(this, manager.isLowRamDevice || total < 1200L shl 20)
        core = CoreClient(applicationContext)
        pages = listOf(HomePage(this), NodesPage(this), ProfilesPage(this), SettingsPage(this))
        setContentView(layout())
        core.open()
        pages[HOME].entry?.requestFocus()
        accept(intent)
        handler.postDelayed({ lookForUpdate() }, 8000)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); accept(intent) }

    override fun onStart() {
        super.onStart()
        started = true
        front().appear()
        handler.post(tick)
    }

    override fun onStop() {
        started = false
        handler.removeCallbacks(tick)
        front().vanish()
        super.onStop()
    }

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); core.close(); super.onDestroy() }

    // MARK: 骨架

    private fun layout(): View {
        backdrop = Backdrop(this, ui.lowMemory)
        body = FrameLayout(this).apply { clipChildren = false }
        over = FrameLayout(this).apply { clipChildren = false; clipToPadding = false; setPadding(ui.px(60), ui.px(34), ui.px(60), ui.px(30)) }
        tabs = TABS.mapIndexed { i, label ->
            ui.text(label, 15, bold = true).apply {
                isFocusable = true
                isClickable = true
                gravity = Gravity.CENTER
                setPadding(ui.px(20), ui.px(11), ui.px(20), ui.px(11))
                background = ui.states(ui.box(0, 24), ui.box(Palette.FOCUS, 24), ui.box(0x38FFFFFF, 24))
                setTextColor(ui.colors(Palette.T2, Palette.INK, Palette.T1))
                setOnFocusChangeListener { _, focused -> if (focused) arrived(i) }
                setOnClickListener { open(i, focusPage = true) }
            }
        }
        val bar = FrameLayout(this).apply {
            addView(ui.row(ImageView(this@MainActivity).apply {
                setImageResource(R.mipmap.ic_launcher)
                layoutParams = LinearLayout.LayoutParams(ui.px(30), ui.px(30))
            }, ui.text("MeowX", 17, bold = true), gap = 10), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(ui.row(*tabs.toTypedArray()).apply {
                background = ui.box(Palette.GLASS, 28, Palette.FILL)
                setPadding(ui.px(4), ui.px(4), ui.px(4), ui.px(4))
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }
        main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(ui.px(56), ui.px(27), ui.px(56), ui.px(27))   // 老电视会裁掉四边约 5%
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, ui.px(48)))
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.px(18) })
        }
        toast = ui.text("", 15, bold = true, lines = 3).apply {
            background = ui.box(0xF0302A3A.toInt(), 22, Palette.FILL)
            setPadding(ui.px(20), ui.px(12), ui.px(20), ui.px(12))
            maxWidth = ui.px(640)
            visible(false)
        }
        for (page in pages) body.addView(page.view.apply { visible(page === pages[HOME]) }, MATCH_PARENT, MATCH_PARENT)
        tabs[HOME].isActivated = true
        return Root(this).apply {
            addView(backdrop, MATCH_PARENT, MATCH_PARENT)
            addView(main, MATCH_PARENT, MATCH_PARENT)
            addView(over, MATCH_PARENT, MATCH_PARENT)
            addView(toast, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.px(34) })
        }
    }

    /** 焦点进出 Tab 栏：往上总是回到当前这个 Tab（按位置找会切到别的页），往下总是到这一页的第一个控件 */
    @SuppressLint("ViewConstructor")
    private inner class Root(context: Context) : FrameLayout(context) {
        override fun focusSearch(focused: View?, direction: Int): View? {
            if (stack.isEmpty() && focused in tabs && direction == FOCUS_DOWN) return pages[current].entry ?: focused
            val next = super.focusSearch(focused, direction)
            return (if (next in tabs && focused !in tabs) tabs[current] else next).also { steering = it in tabs }
        }
    }

    /** 这次焦点落到 Tab 上是用户按出来的 */
    private var steering = false

    private fun arrived(index: Int) {
        val meant = steering
        steering = false
        // 页面重画、控件藏起来时，系统会把焦点塞给屏幕上第一个控件，正好是「首页」，不能当成要切页
        if (meant) open(index) else if (index != current) tabs[index].post {
            if (stack.isEmpty() && tabs[index].isFocused) (pages[current].entry ?: tabs[current]).requestFocus()
        }
    }

    private fun steer(index: Int) { steering = true; tabs[index].requestFocus() }

    private fun front(): Page = stack.lastOrNull() ?: pages[current]

    fun open(index: Int, focusPage: Boolean = false) {
        if (index != current) {
            if (started) pages[current].vanish()
            pages[current].view.visible(false)
            tabs[current].isActivated = false
            current = index
            tabs[index].isActivated = true
            pages[index].view.visible(true)
            backdrop.strength = if (index == HOME) 1f else 0f
            state?.let(pages[index]::update)
            if (started) pages[index].appear()
        }
        if (focusPage) (pages[index].entry ?: tabs[index]).requestFocus()
    }

    private var returnTo: View? = null   // 盖上第一层之前焦点在哪

    fun push(page: Page) {
        if (stack.isEmpty()) returnTo = currentFocus
        if (started) front().vanish()
        stack += page
        over.removeAllViews()
        over.addView(page.view, MATCH_PARENT, MATCH_PARENT)
        main.visible(false)
        backdrop.strength = 0f
        page.entry?.requestFocus()
        state?.let(page::update)
        if (started) page.appear()
    }

    fun pop(page: Page) {
        val at = stack.indexOf(page)
        if (at < 0) return
        val top = at == stack.size - 1
        if (top && started) page.vanish()
        stack.removeAt(at)
        if (!top) return
        over.removeAllViews()
        val under = stack.lastOrNull()
        if (under != null) {
            over.addView(under.view, MATCH_PARENT, MATCH_PARENT)
            under.entry?.requestFocus()
        } else {
            main.visible(true)
            backdrop.strength = if (current == HOME) 1f else 0f
            if (returnTo?.isAttachedToWindow != true || returnTo?.requestFocus() != true) (pages[current].entry ?: tabs[current]).requestFocus()
        }
        if (started) front().appear()
        refresh()
    }

    /** 安卓 16 起缺省不调这个方法，清单里用 enableOnBackInvokedCallback=false 要了回来 */
    @SuppressLint("GestureBackNavigation")
    @Deprecated("minSdk 23，不引 AndroidX")
    override fun onBackPressed() {
        val top = stack.lastOrNull()
        when {
            top != null -> if (!top.back()) pop(top)
            pages[current].back() -> {}
            currentFocus !in tabs -> steer(current)
            current != HOME -> steer(HOME)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    fun toast(text: String) {
        toast.text = text
        toast.visible(true)
        handler.removeCallbacks(hideToast)
        handler.postDelayed(hideToast, 3500)
    }
    fun toast(error: Throwable) = toast(error.message ?: error.toString())
    private val hideToast = Runnable { toast.visible(false) }

    // MARK: 状态

    private var asking = false
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    fun refresh() {
        if (asking) return   // 上一次还没答完（内核正忙）就不再叠一个
        asking = true
        core.run({ core.objectOf("state") }) { result ->
            asking = false
            result.onSuccess { next ->
                val first = state == null
                state = next
                if (first && !next.has("profile") && next.optJSONObject("account")?.optBoolean("loggedIn") != true && stack.isEmpty()) push(SetupPage(this))
                else if (started) front().update(next)
            }.onFailure { if (started && state == null) toast("内核没有起来：${it.message}") }
        }
    }

    fun dismissSetup() {
        pop(stack.firstOrNull { it is SetupPage } ?: return)
        open(HOME, focusPage = stack.isEmpty())
    }

    /** 登录成功：关掉登录页；引导页还在的话一起关。没有自动导入（账户里不止一份）就去选 */
    fun loggedIn() {
        stack.filterIsInstance<LoginPage>().forEach(::pop)
        core.run({ core.objectOf("state") }) { result ->
            result.onSuccess {
                state = it
                stack.firstOrNull { page -> page is SetupPage }?.let(::pop)
                open(if (it.has("profile")) HOME else PROFILES, focusPage = true)
            }
        }
    }

    private fun lookForUpdate() = core.run({ core.objectOf("updateCheck") }) { result ->
        result.onSuccess { if (it.optBoolean("available")) newVersion = it.text("version") }
    }

    // MARK: 连接

    fun toggle() {
        val now = state ?: return
        if (now.text("state") != "idle") return core.disconnect().also { refresh() }
        if (!now.has("profile")) {
            toast("还没有配置文件，先用手机扫码发送")
            return open(SETTINGS, focusPage = true)
        }
        if (now.optJSONObject("settings")?.optBoolean("proxyOnly") == true) return core.connect().also { refresh() }
        val ask = try {
            VpnService.prepare(this)
        } catch (e: Exception) {   // 个别固件把整套 VPN 接口都删了
            return push(AuthorizePage(this, "这台电视不能授权 VPN", noDialog = true))
        } ?: return core.connect().also { refresh() }
        consentMissing = false
        try {
            @Suppress("DEPRECATION") startActivityForResult(ask, REQUEST_VPN)
        } catch (e: ActivityNotFoundException) {
            consentMissing = true
            push(AuthorizePage(this, "这台电视没有 VPN 授权窗口", noDialog = true))
        }
    }

    @Deprecated("minSdk 23，不引 AndroidX")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request != REQUEST_VPN) return
        if (result == RESULT_OK) { core.connect(); refresh(); return }
        // 找不到弹窗时系统除了抛错还会补发一个「取消」，这时办法已经显示出来了
        if (consentMissing) return
        // 有的固件留了个空壳弹窗，一开就自己关掉，和用户按了取消分不出来，所以也把办法给出来
        push(AuthorizePage(this, "还没有授权 VPN", noDialog = false))
    }

    // MARK: 从外面带进来的

    /** `--es url` 导入订阅、`--es speed` 指定测速地址，都是给 ADB 用的。别的应用也发得来，所以导入要用户点头 */
    private fun accept(intent: Intent?) {
        intent?.getStringExtra("speed")?.let { downloads = listOf(it); toast("下载测速改用 $it") }
        val url = intent?.getStringExtra("url") ?: return
        intent.removeExtra("url")
        push(ConfirmPage(this, "导入这份订阅？", url, "导入") {
            toast("正在导入…")
            core.run({ core.call("import", JSONObject().put("url", url)) }) { result ->
                result.onSuccess { toast("已导入"); refresh() }.onFailure(::toast)
            }
        })
    }

    companion object {
        const val HOME = 0
        const val NODES = 1
        const val PROFILES = 2
        const val SETTINGS = 3
        private const val REQUEST_VPN = 1
        private val TABS = listOf("首页", "节点", "配置文件", "设置")
    }
}
