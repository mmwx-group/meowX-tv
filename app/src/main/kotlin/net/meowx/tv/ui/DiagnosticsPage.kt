package net.meowx.tv.ui

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import net.meowx.tv.BuildConfig
import net.meowx.tv.Diagnostics
import net.meowx.tv.MainActivity
import net.meowx.tv.core.objects
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Queue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** 诊断、测速、保活记录：用户拍一张照就能反馈。明细都是一行一条的文字 */
class DiagnosticsPage(host: MainActivity) : Page(host) {
    private val buttons = listOf(ui.button("诊断") { diagnose() }, ui.button("加密测速") { bench() }, ui.button("下载测速") { download() },
        ui.button("保活记录") { soak() }, ui.button("异常记录") { events() }, ui.button("返回") { host.pop(this) })
    private val output = ui.column()
    /** 点新的功能时加一，旧任务的结果就不再往页面上写 */
    private var turn = 0
    override val view: View = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        for (button in buttons) button.setPadding(ui.px(18), ui.px(11), ui.px(18), ui.px(11))
        addView(ui.row(*buttons.toTypedArray(), gap = 10))
        addView(ScrollView(host).apply {
            isFocusable = true   // 纯文字也要能用方向键滚动
            isVerticalScrollBarEnabled = true
            addView(output, MATCH_PARENT, WRAP_CONTENT)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.px(16) })
    }
    override val entry: View get() = buttons.first()

    override fun onShow() { if (turn == 0) diagnose() }

    private fun line(text: String, color: Int = Palette.T1) =
        output.addView(ui.text(text, 15, color, lines = 3).apply { setPadding(0, ui.px(4), 0, ui.px(4)) })

    /** 清空、显示「正在…」，后台跑完再由 [show] 画结果 */
    private fun <T> begin(waiting: String, work: () -> T, show: (T) -> Unit) {
        val mine = ++turn
        output.removeAllViews()
        line(waiting, Palette.T2)
        core.run(work) { result ->
            if (mine != turn) return@run
            output.removeAllViews()
            result.onSuccess(show).onFailure { line(it.message ?: it.toString(), Palette.BAD) }
        }
    }

    private fun diagnose() = begin("正在检查，约 10 秒…", { Diagnostics.run(host.applicationContext, core) }) { items ->
        for (item in items) line("${item.name}　${item.text}", when (item.level) {
            Diagnostics.Level.OK -> Palette.GOOD
            Diagnostics.Level.WARN -> Palette.MID
            Diagnostics.Level.BAD -> Palette.BAD
            Diagnostics.Level.INFO -> Palette.T1
        })
    }

    private fun bench() = begin("正在测单核加密速度，约 5 秒…", { core.objectOf("bench", JSONObject().put("ms", 700)) }) { report ->
        line("单核加密速度（MB/s，乘 8 是 Mbps）", Palette.T2)
        for (name in listOf("aes-128-gcm", "aes-256-gcm", "chacha20-poly1305")) {
            val row = report.getJSONObject(name)
            line("$name　TCP 类协议 ${row.opt("boring")}　·　其余 ${row.opt("ring")}")
        }
    }

    private class Speed(val mbps: Double, val cpu: Long, val memory: Long)

    /** 本应用自己的流量也走隧道，所以连上后测的就是经节点的速度；没连时是直连。15 秒，四条连接 */
    private fun download() {
        val through = if (host.state?.optString("state") == "connected") "经节点" else "直连"
        begin("正在测下载（$through），15 秒…", {
            val before = core.objectOf("stats")
            val bytes = AtomicLong()
            val errors = ConcurrentLinkedQueue<String>()
            val source = AtomicInteger()
            val start = SystemClock.elapsedRealtime()
            List(4) { thread { pull(start + 15_000, bytes, source, errors) } }.forEach { it.join(20_000) }
            val spent = SystemClock.elapsedRealtime() - start
            if (bytes.get() == 0L || bytes.get() < SMALLEST && errors.isNotEmpty()) {
                throw IOException("下不动：${errors.distinct().joinToString("；").ifEmpty { "没有数据" }}")
            }
            val after = core.objectOf("stats")
            Speed(bytes.get() * 8 / 1000.0 / spent, (after.getLong("cpuMs") - before.getLong("cpuMs")) * 100 / spent, after.getLong("pssKb") / 1024)
        }) {
            line("$through　${"%.1f".format(Locale.ROOT, it.mbps)} Mbps（15 秒平均）", Palette.GOOD)
            line("测速期间内核进程平均占用 ${it.cpu}%（一个核心满载是 100%），内存 ${it.memory} MB")
        }
    }

    /**
     * 一条下载连接，下完一份接着下，到点为止。[source] 是四条连接共用的「现在用第几个服务器」，出错就换下一个，都不行才停。
     * 明文 HTTP：这里量隧道，不量系统自己的 TLS；老系统的证书也过不了 HTTPS。
     */
    private fun pull(until: Long, bytes: AtomicLong, source: AtomicInteger, errors: Queue<String>) {
        val buffer = ByteArray(64 * 1024)
        while (SystemClock.elapsedRealtime() < until) {
            val index = source.get()
            val url = URL(host.downloads.getOrNull(index) ?: return)
            try {
                val connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                // 系统缺省的 Dalvik/… 会被阿里云拒绝，CacheFly 则只回一行字
                connection.setRequestProperty("User-Agent", "MeowX-TV/${BuildConfig.VERSION_NAME}")
                try {
                    if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
                    connection.inputStream.use { input ->
                        var got = 0L
                        while (SystemClock.elapsedRealtime() < until) {
                            val n = input.read(buffer)
                            // 回了 200 却不是文件，不能反复下它
                            if (n < 0) { if (got < SMALLEST) throw IOException("只给了 $got 字节"); break }
                            got += n
                            bytes.addAndGet(n.toLong())
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                errors += "${url.host} ${e.message ?: e}"
                source.compareAndSet(index, index + 1)
            }
        }
    }

    private fun soak() = begin("正在读取…", { core.arrayOf("soak").objects() }) { all ->
        line(if (all.isEmpty()) "还没有记录，连上之后每分钟记一次" else "最近的连接（新的在上）", Palette.T2)
        val format = SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
        for (e in all.reversed()) {
            val running = e.optBoolean("running")
            val end = e.optString("end")
            val how = when { running -> "正在运行"; end.isNotEmpty() -> end; else -> "进程被杀" }
            line("${format.format(Date(e.getLong("start")))}　${e.optLong("minutes")} 分钟　$how　峰值 ${e.optLong("peakPssKb") / 1024} MB　" +
                "下载 ${Format.size(e.optLong("down"))}　处理器 ${e.optLong("cpuMs") / 1000} 秒　开始：${e.optString("reason")}",
                if (running) Palette.GOOD else if (end.isEmpty()) Palette.BAD else Palette.T1)
        }
    }

    private fun events() = begin("正在读取…", { core.arrayOf("events").objects() }) { all ->
        line(if (all.isEmpty()) "没有记录" else "连接失败与异常（新的在上，一周内）", Palette.T2)
        val format = SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
        for (e in all.sortedByDescending { it.optLong("at") }.take(60)) {
            val count = e.optInt("count", 1)
            line("${format.format(Date(e.optLong("at") * 1000))}　${e.optString("kind")}　${e.optString("subject")}" + if (count > 1) "　×$count" else "")
        }
    }

    private companion object { const val SMALLEST = 1_000_000L }
}
