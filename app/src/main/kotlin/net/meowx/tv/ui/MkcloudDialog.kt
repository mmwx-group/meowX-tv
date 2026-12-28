package net.meowx.tv.ui

import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import net.meowx.tv.MainActivity
import net.meowx.tv.core.json
import net.meowx.tv.core.text
import org.json.JSONObject

internal class MkcloudDialog(private val host: MainActivity) {
    fun show(action: String = "status", id: String = "", key: String = "") {
        val args = json("action" to action, "hosting_id" to id, "key" to key)
        host.core.run({ host.core.objectOf("mkcloud", args) }) { result ->
            result.onSuccess { if (!host.isFinishing && !host.isDestroyed) render(it) }
                .onFailure { host.toast("操作失败，请检查产品编号、密钥和安全存储") }
        }
    }

    private fun render(config: JSONObject) {
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        val enabled = config.optBoolean("enabled")
        val products = config.getJSONArray("products")
        if (products.length() > 0) {
            choices.add(if (enabled) "关闭自动加白" to { show("disable") } else "开启自动加白" to { show("enable") })
        }
        if (enabled) choices.add("立即加白" to { show("report") })
        choices.add("添加产品或更换密钥" to { add() })
        for (i in 0 until products.length()) {
            val p = products.getJSONObject(i)
            val id = p.text("id")
            choices.add("#$id · ${p.text("result")} · 从本机移除" to {
                AlertDialog.Builder(host).setMessage("从本机移除产品 #$id？")
                    .setPositiveButton("移除") { _, _ -> show("remove", id) }
                    .setNegativeButton("取消", null).show()
                Unit
            })
        }
        AlertDialog.Builder(host)
            .setTitle("Mkcloud IP 白名单\n自动添加直连公网 IPv4 会切换至 IP 模式。满额时移除最早的规则（含手动添加的网段）。")
            .setItems(choices.map { it.first }.toTypedArray()) { _, i -> choices[i].second() }
            .setNegativeButton("关闭", null).show()
    }

    private fun add() {
        val id = EditText(host).apply { hint = "产品 hosting_id"; inputType = InputType.TYPE_CLASS_NUMBER }
        val key = EditText(host).apply {
            hint = "API Key（pwl_…）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        val form = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            addView(id)
            addView(key)
        }
        AlertDialog.Builder(host).setTitle("添加产品或更换密钥").setView(form)
            .setPositiveButton("保存") { _, _ -> show("set", id.text.toString(), key.text.toString()) }
            .setNegativeButton("取消", null).show()
    }
}
