package net.meowx.tv.core

import net.meowx.tv.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI

/** App 内更新：看发布清单、下载并核对。安装要弹系统界面，由界面进程做。 */
internal class Updates(home: File, private val kernel: Kernel) {
    private val folder = File(home, "update")
    private var target: File? = null

    /** 清单与手机 / 桌面版是同一份（由 scripts/publish_cdn.py 写），电视版在 `platforms["android-tv"]` */
    fun check(): JSONObject {
        val manifest = JSONObject(kernel.fetch(BuildConfig.UPDATE_URL, "MeowX-TV/${BuildConfig.VERSION_NAME}").text)
        val platform = manifest.optJSONObject("platforms")?.optJSONObject("android-tv") ?: return json("available" to false)
        val version = platform.text("version")
        val file = platform.optJSONArray("files").objects().firstOrNull {
            it.text("kind") == "apk" && trusted(it.text("url")) && it.text("sha256").length == 64 && it.optLong("size") > 0
        }
        return json("available" to (file != null && newer(version, BuildConfig.VERSION_NAME)), "version" to version, "file" to file)
    }

    /** 只信与清单同一个站点的包：清单被改成外链时不下载 */
    private fun trusted(url: String): Boolean = runCatching {
        val (a, b) = URI(url) to URI(BuildConfig.UPDATE_URL)
        a.scheme == b.scheme && a.authority == b.authority
    }.getOrDefault(false)

    fun start(update: JSONObject) {
        val file = update.getJSONObject("file")
        if (!trusted(file.text("url"))) throw IOException("更新地址不可信")
        folder.mkdirs()
        folder.listFiles()?.forEach { it.delete() }
        val path = File(folder, "MeowX-TV.apk").also { target = it }
        kernel.objectOf("meowDownload", json("op" to "start", "url" to file.text("url"), "path" to path.path,
            "sha256" to file.text("sha256"), "size" to file.optLong("size")))
    }

    fun status(): JSONObject = kernel.objectOf("meowDownload", json("op" to "status")).put("path", target?.path.orEmpty())

    fun cancel() { kernel.objectOf("meowDownload", json("op" to "cancel")) }

    companion object {
        /** 逐段按数字比：0.0.10 > 0.0.9。预览版后缀（-beta）不参与比较 */
        fun newer(version: String, than: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val (a, b) = parts(version) to parts(than)
            for (i in 0 until maxOf(a.size, b.size)) {
                val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
                if (diff != 0) return diff > 0
            }
            return false
        }
    }
}
