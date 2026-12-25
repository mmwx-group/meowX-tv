package net.meowx.tv.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * 本机代理模式下把系统代理指到内核的端口。要先用 ADB 给 `WRITE_SECURE_SETTINGS`，没给就由用户在 Wi-Fi 设置里手填。
 * 进程没了代理还指着这里，电视就断网：断开、开机、进程重启时都要 [clear]。
 */
internal class SystemProxy(private val context: Context, private val prefs: Prefs) {
    private val address = "127.0.0.1:$PORT"

    fun allowed() = context.checkCallingOrSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun current(): String = Settings.Global.getString(context.contentResolver, Settings.Global.HTTP_PROXY).orEmpty()
    private fun write(value: String) { Settings.Global.putString(context.contentResolver, Settings.Global.HTTP_PROXY, value) }

    /** 返回有没有设上 */
    fun set(): Boolean {
        if (!allowed()) return false
        if (current() != address) {
            prefs.savedProxy = current()   // 先记下再改：改完就崩也知道要恢复成什么
            write(address)
        }
        return true
    }

    fun clear() {
        val saved = prefs.savedProxy ?: return
        if (!allowed()) return
        if (current() == address) write(saved.ifEmpty { ":0" })   // 系统只认「:0」是清掉，空串会被忽略
        prefs.savedProxy = null
    }

    val active: Boolean get() = prefs.savedProxy != null

    companion object { const val PORT = 7890 }
}
