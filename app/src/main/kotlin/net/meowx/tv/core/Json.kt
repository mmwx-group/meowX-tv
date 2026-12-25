package net.meowx.tv.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal fun json(vararg pairs: Pair<String, Any?>): JSONObject =
    JSONObject().apply { for ((key, value) in pairs) put(key, value ?: JSONObject.NULL) }

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }

/** 缺字段、null 都当空串（optString 会把 null 变成 "null"） */
internal fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

/** 先写临时文件再改名：写到一半断电不会留下半份 */
internal fun File.replaceWith(text: String) {
    val temp = File("$path.tmp")
    temp.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }
    if (!temp.renameTo(this)) throw IOException("写不进 $name")
}

internal fun File.readJson(): JSONObject = runCatching { JSONObject(readText()) }.getOrDefault(JSONObject())
