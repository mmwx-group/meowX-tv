package net.meowx.tv.core

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 保活记录：第 0 期要知道老电视放片时内核进程会不会被杀。
 * 每分钟写一次心跳；进程被杀没机会收尾，下次起来看到没收尾的记录就知道上次是异常中断的。
 */
internal class SoakLog(private val context: Context) {
    private val file = File(context.filesDir, "soak.json")
    private var session: JSONObject? = null

    private fun read(): JSONArray = runCatching { JSONArray(file.readText()) }.getOrDefault(JSONArray())
    private fun write(all: JSONArray) {
        val temp = File(file.path + ".tmp")
        temp.writeText(all.toString())
        temp.renameTo(file)
    }

    @Synchronized fun begin(reason: String) {
        val all = read()
        val kept = JSONArray()
        for (i in maxOf(0, all.length() - 19) until all.length()) kept.put(all.getJSONObject(i))
        val now = System.currentTimeMillis()
        val entry = JSONObject().put("start", now).put("beat", now).put("minutes", 0).put("reason", reason)
            .put("peakPssKb", 0).put("cpuMs", 0)
        kept.put(entry)
        session = entry
        startedCpu = Process.getElapsedCpuTime()
        startedAt = android.os.SystemClock.elapsedRealtime()
        write(kept)
    }

    private var startedCpu = 0L
    private var startedAt = 0L

    @Synchronized fun beat(up: Long, down: Long) = update { entry ->
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val pss = Debug.getPss()
        entry.put("pssKb", pss).put("peakPssKb", maxOf(entry.optLong("peakPssKb"), pss))
            .put("availMb", memory.availMem shr 20).put("up", up).put("down", down)
    }

    @Synchronized fun end(how: String) {
        update { it.put("end", how) }
        session = null
    }

    private fun update(change: (JSONObject) -> Unit) {
        val entry = session ?: return
        // 时长按开机计时算：老盒子联网校时会让系统时间跳几十年
        entry.put("beat", System.currentTimeMillis())
            .put("minutes", (android.os.SystemClock.elapsedRealtime() - startedAt) / 60_000)
            .put("cpuMs", Process.getElapsedCpuTime() - startedCpu)
        change(entry)
        val all = read()
        if (all.length() > 0) all.put(all.length() - 1, entry)
        write(all)
    }

    /** 正在跑的那条带 `running`；其余没有 `end` 的就是被杀的 */
    @Synchronized fun entries(): JSONArray {
        val all = read()
        if (session != null && all.length() > 0) all.getJSONObject(all.length() - 1).put("running", true)
        return all
    }
}
