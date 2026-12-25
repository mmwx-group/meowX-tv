package net.meowx.tv.ui

import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import net.meowx.tv.MainActivity
import net.meowx.tv.core.text
import org.json.JSONObject

/** 盖在主界面上的页：左上标题，返回键关掉 */
abstract class SheetPage(host: MainActivity, private val title: String) : Page(host) {
    protected val message: TextView = ui.text("", 15, Palette.T2, lines = 4).apply { visible(false) }

    protected fun say(text: String, color: Int = Palette.T2) {
        message.show(text)
        message.setTextColor(color)
        message.visible(text.isNotEmpty())
    }

    /** 居中一栏：标题、内容、提示 */
    protected fun sheet(vararg views: View, width: Number = 520, gap: Number = 14): View {
        val body = ui.column(ui.text(title, 28, bold = true, lines = 2), *views, message, gap = gap)
        return ScrollView(host).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            isFillViewport = true
            addView(LinearLayout(host).apply {
                gravity = Gravity.CENTER
                clipChildren = false
                addView(body, LinearLayout.LayoutParams(ui.px(width), WRAP_CONTENT))
            })
        }
    }

    protected fun field(hint: String, type: Int, last: Boolean = false, done: () -> Unit = {}): EditText = EditText(host).apply {
        this.hint = hint
        inputType = type   // 不能再调 setSingleLine：它会把密码的圆点换掉
        if (type and InputType.TYPE_TEXT_VARIATION_PASSWORD != 0) typeface = android.graphics.Typeface.DEFAULT
        imeOptions = (if (last) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT) or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.px(16).toFloat())
        setTextColor(Palette.T1)
        setHintTextColor(Palette.T3)
        setPadding(ui.px(18), ui.px(14), ui.px(18), ui.px(14))
        background = ui.states(ui.box(Palette.FILL, 13), ui.box(Palette.FILL, 13, Palette.PINK, 2))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        // 实体键盘按回车时 action 是 0，按下、抬起各来一次
        if (last) setOnEditorActionListener { _, _, event -> if (event == null || event.action == KeyEvent.ACTION_DOWN) done(); true }
    }
}

/** 第一次打开：扫码把手机上的登录和配置文件发过来 */
class SetupPage(host: MainActivity) : Page(host) {
    private val login = ui.button("账号登录") { host.push(LoginPage(host)) }
    private val web = ui.button("网页导入") { host.push(WebImportPage(host)) }
    private val url = ui.button("输入地址") { host.push(UrlPage(host)) }
    private val later = ui.button("稍后") { host.dismissSetup() }
    private val qr = QrPanel(host, 230) { host.refresh() }

    override val view: View = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        addView(ui.column(ui.text("欢迎使用 MeowX", 36, bold = true),
            ui.text("用手机帮这台电视完成设置，不用在电视上打字。", 16, Palette.T2, lines = 2),
            step(1, "在手机上打开 MeowX（先在手机上登录或导入配置文件）"),
            step(2, "点「我的」里的扫码，对准右边的二维码"),
            step(3, "在手机上确认发送，电视会自动登录并导入配置文件"),
            ui.text("手机没装 MeowX 也可以：选「网页导入」，用手机浏览器粘贴订阅地址", 14, Palette.T2, lines = 2),
            ui.row(login, web, url, later, gap = 14).apply { setPadding(0, ui.px(14), 0, 0) }, gap = 16), weight(1f))
        addView(ui.glass(qr.view).apply {
            layoutParams = LinearLayout.LayoutParams(ui.px(290), WRAP_CONTENT).apply { leftMargin = ui.px(36) }
        })
    }
    override val entry: View get() = login

    private fun step(number: Int, text: String) = ui.row(ui.text("$number", 14, Palette.INK, bold = true).apply {
        gravity = Gravity.CENTER
        background = ui.box(Palette.PINK, 13)
        layoutParams = LinearLayout.LayoutParams(ui.px(26), ui.px(26))
    }, ui.text(text, 16, lines = 2).apply { layoutParams = weight(1f) }, gap = 13)

    override fun onShow() = qr.poll()
    override fun onHide() = qr.stop()
    override fun update(state: JSONObject) {
        qr.poll()
        // 导入好了就进主界面
        if (state.has("profile")) host.dismissSetup()
    }
    override fun back(): Boolean { host.dismissSetup(); return true }
}

/** 手机没装 MeowX：扫码打开电视上的小网页，粘贴订阅地址 */
class WebImportPage(host: MainActivity) : Page(host) {
    private val done = ui.button("返回") { host.pop(this) }
    private val qr = QrPanel(host, 230, "web") { message -> host.pop(this); host.toast(message) }

    override val view: View = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        addView(ui.column(ui.text("用手机浏览器导入", 30, bold = true),
            ui.text("手机和电视连同一个网络，用相机、微信或浏览器扫右边的二维码，在打开的网页里粘贴订阅地址。", 16, Palette.T2, lines = 3),
            ui.text("网页没有加密，请只在自己家的网络里使用。离开这一页，网页就关掉了。", 14, Palette.T2, lines = 2),
            ui.row(done).apply { setPadding(0, ui.px(14), 0, 0) }, gap = 16), weight(1f))
        addView(ui.glass(qr.view).apply {
            layoutParams = LinearLayout.LayoutParams(ui.px(290), WRAP_CONTENT).apply { leftMargin = ui.px(36) }
        })
    }
    override val entry: View get() = done
    override fun onShow() = qr.poll()
    override fun onHide() = qr.stop()
    override fun update(state: JSONObject) = qr.poll()
}

class LoginPage(host: MainActivity) : SheetPage(host, "账号密码登录") {
    private val address = field("主控地址（例如 panel.example.com）", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
    private val user = field("用户名", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
    private val password = field("密码", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, last = true) { submit() }
    private val code = field("验证码", InputType.TYPE_CLASS_NUMBER, last = true) { submit() }
    private val enter = ui.button("登录", primary = true) { submit() }
    private val other = ui.button("改用恢复码") { recovery = !recovery }
    private var ticket = ""
    private var busy = false
    private var recovery = false
        set(value) {
            field = value
            code.hint = if (value) "恢复码" else "验证码"
            code.inputType = if (value) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_CLASS_NUMBER
            other.show(if (value) "改用验证码" else "改用恢复码")
        }

    override val view = sheet(address, user, password, code, ui.row(enter, other, gap = 14))
    override val entry: View get() = if (address.text.isEmpty()) address else user

    init {
        code.visible(false)
        other.visible(false)
        address.setText(host.state?.optJSONObject("account")?.text("base").orEmpty())
    }

    private fun submit() {
        if (busy) return
        val method = if (ticket.isEmpty()) "login" else "second"
        val args = if (ticket.isEmpty()) JSONObject().put("host", address.text.trim()).put("username", user.text.trim()).put("password", password.text.toString())
            else JSONObject().put("host", address.text.trim()).put("ticket", ticket).put("code", code.text.trim()).put("recovery", recovery)
        if (listOf("host", "username", "password", "code").any { args.has(it) && args.get(it).toString().isEmpty() }) return say("请填完整", Palette.BAD)
        for (key in listOf("host", "username", "code")) if (args.has(key)) args.put(key, args.get(key).toString())
        busy = true
        say("正在登录…")
        core.run({ core.objectOf(method, args) }) { result ->
            busy = false
            result.onSuccess { reply ->
                ticket = reply.text("ticket")
                if (ticket.isEmpty()) {
                    password.setText("")
                    host.toast("登录成功")
                    host.loggedIn()
                } else {
                    say("这个账号开了两步验证")
                    for (view in listOf(address, user, password)) view.visible(false)
                    code.visible(true)
                    other.visible(true)
                    code.requestFocus()
                }
            }.onFailure { say(it.message ?: "登录失败", Palette.BAD) }
        }
    }
}

class UrlPage(host: MainActivity) : SheetPage(host, "输入订阅地址") {
    private val url = field("https://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, last = true) { submit() }
    private var busy = false
    override val view = sheet(url, ui.text("支持 Clash / mihomo 格式的订阅", 13, Palette.T2), ui.button("导入", primary = true) { submit() })
    override val entry: View get() = url

    private fun submit() {
        val address = url.text.toString().trim()
        if (busy || address.isEmpty()) return
        busy = true
        say("正在导入…")
        core.run({ core.call("import", JSONObject().put("url", if ("://" in address) address else "https://$address")) }) { result ->
            busy = false
            result.onSuccess { host.toast("已导入"); host.pop(this) }.onFailure { say(it.message ?: "导入失败", Palette.BAD) }
        }
    }
}

class ConfirmPage(host: MainActivity, title: String, text: String, action: String, confirmed: () -> Unit) : SheetPage(host, title) {
    private val cancel = ui.button("取消") { host.pop(this) }
    override val view = sheet(ui.text(text, 16, Palette.T2, lines = 5),
        ui.row(ui.button(action, primary = true) { host.pop(this); confirmed() }, cancel, gap = 14), gap = 20)
    override val entry: View get() = cancel   // 误按确认键不会出事
}
