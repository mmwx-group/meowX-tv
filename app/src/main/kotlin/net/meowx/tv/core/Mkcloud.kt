package net.meowx.tv.core

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Only the VPN process sees the stored keys. Do not block the tunnel worker on a report. */
internal class Mkcloud(private val context: Context, private val kernel: Kernel) {
    private val file = File(context.noBackupFilesDir, "mkcloud.enc")
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val results = mutableMapOf<String, String>()
    private val ips = mutableMapOf<String, String>()
    private val validId = Regex("[1-9][0-9]{0,17}")
    private val validKey = Regex("pwl_[A-Za-z0-9_-]{8,256}")

    fun start() {
        executor.scheduleWithFixedDelay({ runCatching { report(checkOnly = true) } }, 0, 10, TimeUnit.MINUTES)
    }

    fun changed() {
        if (!executor.isShutdown) executor.execute { runCatching { report(checkOnly = true) } }
    }

    fun stop() { executor.shutdownNow() }

    private fun secret(): SecretKeySpec {
        // Contains a path so it cannot be a subscription origin.
        val bytes = SubscriptionIdentity.readOrCreate(context, "https://local.invalid/meowx/mkcloud/v1")
        return SecretKeySpec(Base64.decode(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), "AES")
    }

    private fun read(): JSONObject {
        if (!file.exists()) return json("enabled" to false, "products" to JSONObject())
        val blob = Base64.decode(file.readText(), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, blob, 0, 12))
        return JSONObject(String(cipher.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8))
    }

    private fun save(config: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        val bytes = cipher.iv + cipher.doFinal(config.toString().toByteArray(Charsets.UTF_8))
        file.replaceWith(Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    @Synchronized
    private fun report(checkOnly: Boolean) {
        val config = read()
        if (!config.optBoolean("enabled")) return
        kernel.init()
        val products = config.getJSONObject("products")
        for (id in products.keys()) {
            val input = json("hosting_id" to id, "key" to products.getString(id))
            if (checkOnly) input.put("skip_ip", ips[id])
            val reply = runCatching { kernel.objectOf("meowMkcloud", input) }.getOrNull()
            if (reply != null && reply.optBoolean("ok")) {
                val ip = reply.text("ip")
                ips[id] = ip
                if (!reply.optBoolean("skipped")) {
                    val old = reply.text("removed_ip")
                    results[id] = "已添加 $ip" + if (old.isEmpty()) "" else "，已移除 $old"
                }
            } else {
                ips.remove(id)
                results[id] = reply?.text("error") ?: "上报失败，请检查内核版本"
            }
        }
    }

    @Synchronized
    fun action(input: JSONObject): JSONObject {
        val config = read()
        val products = config.getJSONObject("products")
        val id = input.text("hosting_id").trim()
        val op = input.text("action")
        when (op) {
            "set" -> {
                val key = input.text("key").trim()
                require(validId.matches(id) && validKey.matches(key)) { "请填写有效的 hosting_id 和 pwl_ 开头的 API Key" }
                products.put(id, key)
                results.remove(id)
                ips.remove(id)
            }
            "remove" -> {
                products.remove(id)
                results.remove(id)
                ips.remove(id)
                if (products.length() == 0) config.put("enabled", false)
            }
            "enable", "disable" -> {
                require(products.length() > 0) { "请先添加产品" }
                config.put("enabled", op == "enable")
                ips.clear()
            }
            "status", "report" -> Unit
            else -> error("未知操作")
        }
        if (op != "status" && op != "report") save(config)
        if (op == "enable" || op == "set" || op == "report") report(checkOnly = op == "set")
        val rows = JSONArray()
        for (product in products.keys()) {
            rows.put(json("id" to product, "result" to (results[product] ?: "尚未上报")))
        }
        return json("enabled" to config.optBoolean("enabled"), "products" to rows)
    }
}
