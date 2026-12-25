package net.meowx.tv.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/** 开机、App 更新后：关机前（更新前）连着的就连回去。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context.filesDir)
        // 上次没来得及收拾的系统代理先清掉，不然电视一开机就上不了网
        runCatching { SystemProxy(context, prefs).clear() }
        val wanted = KeepAlive.wanted(context.filesDir)
        if (!wanted.exists()) return
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED && !prefs.autoStart) {
            wanted.delete()
            return
        }
        val connect = Intent(context, TvVpnService::class.java).setAction(TvVpnService.ACTION_BOOT)
        runCatching { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(connect) else context.startService(connect) }
            .onFailure { Log.e(TAG, "boot", it) }
    }
}
