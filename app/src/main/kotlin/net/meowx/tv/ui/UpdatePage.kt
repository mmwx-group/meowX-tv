package net.meowx.tv.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import net.meowx.tv.BuildConfig
import net.meowx.tv.MainActivity
import net.meowx.tv.core.text
import org.json.JSONObject
import java.io.File

/** App 内更新：查清单 → 内核下载并核对 → 交给系统安装器 */
class UpdatePage(host: MainActivity) : SheetPage(host, "检查更新") {
    private val action = ui.button("重新检查", primary = true) { tapped() }
    private val close = ui.button("返回") { host.pop(this) }
    private val bar = UsageBar(host, ui.px(3).toFloat()).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.px(6)) }
    override val view = sheet(bar, ui.row(action, close, gap = 14), gap = 18)
    override val entry: View get() = action

    private enum class Step { CHECKING, IDLE, FOUND, LOADING, READY }
    private var step = Step.IDLE
        set(value) {
            field = value
            bar.visibility = if (value == Step.LOADING) View.VISIBLE else View.INVISIBLE
            action.show(when (value) {
                Step.FOUND -> "下载并安装"; Step.LOADING -> "取消"; Step.READY -> "安装"; Step.CHECKING -> "正在检查…"; Step.IDLE -> "重新检查"
            })
        }
    private var found = JSONObject()
    private var package_ = ""

    override fun onShow() { if (step == Step.IDLE) check() }
    override fun onHide() { if (step == Step.LOADING) { step = Step.FOUND; core.run({ core.call("updateCancel") }) {} } }

    private fun tapped() = when (step) {
        Step.IDLE -> check()
        Step.FOUND -> download()
        Step.LOADING -> { step = Step.FOUND; core.run({ core.call("updateCancel") }) {}; say("已取消") }
        Step.READY -> install()
        Step.CHECKING -> {}
    }

    private fun check() {
        step = Step.CHECKING
        say("正在检查…")
        core.run({ core.objectOf("updateCheck") }) { result ->
            result.onSuccess {
                found = it
                val available = it.optBoolean("available")
                step = if (available) Step.FOUND else Step.IDLE
                if (available) say("发现新版本 ${it.text("version")}（现在是 ${BuildConfig.VERSION_NAME}）· ${Format.size(it.getJSONObject("file").optLong("size"))}", Palette.GOOD)
                else say("已经是最新版本 ${BuildConfig.VERSION_NAME}")
            }.onFailure { step = Step.IDLE; say("检查失败：${it.message}", Palette.BAD) }
        }
    }

    private fun download() {
        step = Step.LOADING
        bar.fraction = 0f
        say("正在下载…")
        core.run({ core.call("updateStart", found) }) { it.onFailure { e -> step = Step.FOUND; say(e.message.orEmpty(), Palette.BAD) } }
    }

    override fun update(state: JSONObject) {
        if (step != Step.LOADING) return
        core.run({ core.objectOf("updateStatus") }) { result ->
            val s = result.getOrNull() ?: return@run
            if (step != Step.LOADING) return@run
            val total = maxOf(1, s.optLong("total"))
            bar.fraction = s.optLong("received").toFloat() / total
            say("正在下载 ${Format.size(s.optLong("received"))} / ${Format.size(total)}")
            if (s.text("error").isNotEmpty()) { step = Step.FOUND; say("下载失败：${s.text("error")}", Palette.BAD) }
            if (s.optBoolean("done")) { step = Step.READY; package_ = s.text("path"); install() }
        }
    }

    private fun install() {
        if (Build.VERSION.SDK_INT >= 26 && !host.packageManager.canRequestPackageInstalls()) {
            say("系统还不允许 MeowX TV 安装应用。请在打开的页面里允许，再回来按「安装」", Palette.MID)
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${host.packageName}"))
            runCatching { host.startActivity(intent) }
                .onFailure { say("请到系统设置 → 安全 → 未知来源里允许 MeowX TV，再回来按「安装」", Palette.MID) }
            return
        }
        say("正在交给系统安装…")
        listener = ::installed
        core.run({ commit(File(package_)) }) { it.onFailure { e -> say("安装不了：${e.message}", Palette.BAD) } }
    }

    /** 用安装会话而不是打开文件：不用再配 FileProvider，安卓 6 起都一样 */
    private fun commit(file: File) {
        val installer = host.packageManager.packageInstaller
        for (old in installer.mySessions) runCatching { installer.abandonSession(old.sessionId) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(host.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
                session.fsync(out)
            }
            val back = Intent(host, ResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(host, id, back, flags).intentSender)
        }
    }

    private fun installed(intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> say("请在系统窗口里确认安装。装好后再打开 MeowX TV")
            PackageInstaller.STATUS_SUCCESS -> say("已安装", Palette.GOOD)
            PackageInstaller.STATUS_FAILURE_ABORTED -> say("已取消安装")
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                say("和已安装的版本签名不一致，要先卸载旧版再安装", Palette.BAD)
            PackageInstaller.STATUS_FAILURE_STORAGE -> say("电视的存储空间不够", Palette.BAD)
            else -> say("安装失败（$status）${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}", Palette.BAD)
        }
    }

    /**
     * 接系统安装器的答复。不导出：答复里带着一个要由我们打开的 Intent，别的应用能冒充的话，就能借我们的身份打开任意页面。
     * 用广播而不是 Activity：安卓 14 起系统不许它从后台拉起我们的 Activity，会没有下文。
     */
    class ResultReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, 0) == PackageInstaller.STATUS_PENDING_USER_ACTION) try {
                @Suppress("DEPRECATION") val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                context.startActivity(ask!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                intent.putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                    .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "系统的安装界面打不开")
            }
            listener?.invoke(intent)
        }
    }

    private companion object { var listener: ((Intent) -> Unit)? = null }
}
