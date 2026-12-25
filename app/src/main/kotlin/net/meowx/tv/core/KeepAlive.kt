package net.meowx.tv.core

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.io.File

/**
 * 内核进程被杀后把连接拉回来。
 *
 * TvVpnService 自己返回 START_STICKY 靠不住：进程一死 TUN 就没了，系统的 VPN 模块马上去解绑它，发现进程已死便把这条服务记录
 * 清成「没有进程」（ActiveServices 的 "Exception when unbinding service"），轮到处理进程死亡时就漏掉它，不再重启。
 * 谁先谁后看运气，实测多数时候不恢复。这个服务同在内核进程、但系统不绑定它，走得到正常的重启流程。
 */
class KeepAlive : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) return START_STICKY   // 连上时启动的，什么都不用做
        if (!wanted(filesDir).exists()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val restore = Intent(this, TvVpnService::class.java).setAction(TvVpnService.ACTION_RESTORE)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(restore) else startService(restore)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** 「用户想要连着」的标记 */
        fun wanted(filesDir: File) = File(filesDir, "wanted")
    }
}
