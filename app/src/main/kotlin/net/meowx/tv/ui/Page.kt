package net.meowx.tv.ui

import android.view.View
import net.meowx.tv.MainActivity
import org.json.JSONObject

/** 一个页面。Tab 页一直留着，盖在上面的页（登录、诊断…）用完就扔。 */
abstract class Page(protected val host: MainActivity) {
    protected val ui: Ui get() = host.ui
    protected val core get() = host.core
    abstract val view: View
    var visible = false
        private set

    fun appear() { visible = true; onShow() }
    fun vanish() { visible = false; onHide() }

    protected open fun onShow() {}
    protected open fun onHide() {}
    /** 每秒一次，只在看得见时调 */
    open fun update(state: JSONObject) {}
    /** 返回键；false = 交给外面处理 */
    open fun back(): Boolean = false
    /** 从 Tab 往下按、或刚打开时，焦点落在哪 */
    abstract val entry: View?
}
