package net.meowx.tv

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import net.meowx.tv.core.TvVpnService
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 界面进程这一侧：绑定内核进程，后台线程上调用，结果回主线程。内核进程被杀后下一次调用会自动重新拉起。 */
class CoreClient(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newFixedThreadPool(3)
    @Volatile private var core: ICore? = null
    @Volatile private var bound = CountDownLatch(1)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            core = ICore.Stub.asInterface(binder)
            bound.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            core = null
            bound = CountDownLatch(1)   // BIND_AUTO_CREATE：系统会重新拉起并再次回调
        }
    }

    fun open() {
        context.bindService(Intent(context, TvVpnService::class.java).setAction(TvVpnService.ACTION_BIND),
            connection, Context.BIND_AUTO_CREATE)
    }

    fun close() {
        runCatching { context.unbindService(connection) }
        core = null
        bound = CountDownLatch(1)
        background.shutdownNow()
    }

    /** 阻塞调用，只在后台线程用 */
    fun call(method: String, args: JSONObject = JSONObject()): Any? {
        bound.await(15, TimeUnit.SECONDS)
        val target = core ?: throw IOException("内核进程没有起来")
        val reply = try {
            JSONObject(target.call(method, args.toString()))
        } catch (e: RemoteException) {
            throw IOException("内核进程中断", e)
        }
        if (reply.has("error")) throw IOException(reply.getString("error"))
        return reply.opt("data")
    }

    fun objectOf(method: String, args: JSONObject = JSONObject()): JSONObject = call(method, args) as JSONObject
    fun arrayOf(method: String, args: JSONObject = JSONObject()): JSONArray = call(method, args) as JSONArray

    /** 后台跑 [work]，主线程收结果 */
    fun <T> run(work: () -> T, done: (Result<T>) -> Unit) {
        if (background.isShutdown) return
        background.execute {
            val result = runCatching(work)
            main.post { done(result) }
        }
    }

    fun connect() {
        val intent = Intent(context, TvVpnService::class.java).setAction(TvVpnService.ACTION_CONNECT)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }

    fun disconnect() {
        context.startService(Intent(context, TvVpnService::class.java).setAction(TvVpnService.ACTION_DISCONNECT))
    }
}
