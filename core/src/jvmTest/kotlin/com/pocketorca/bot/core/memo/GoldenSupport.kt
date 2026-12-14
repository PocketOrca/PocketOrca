package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long

/** golden JSON → 旧实现等价结构。仅测试用。 */
object GoldenSupport {

    fun loadArray(resource: String): JsonArray {
        val text = requireNotNull(GoldenSupport::class.java.getResourceAsStream(resource)) {
            "缺少 golden 资源 $resource，先跑 tools/golden/probe-logic.sh / record.sh"
        }.bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text) as JsonArray
    }

    fun JsonElement.toAny(): Any? = when (this) {
        is JsonNull -> null
        is JsonPrimitive -> when {
            isString -> content
            content == "true" -> true
            content == "false" -> false
            else -> content.toLongOrNull() ?: content.toDouble()
        }
        is JsonObject -> toJObj()
        is JsonArray -> toJArr()
    }

    fun JsonObject.toJObj(): JObj {
        val o = JObj()
        for ((k, v) in this) o.put(k, v.toAny())
        return o
    }

    fun JsonArray.toJArr(): JArr {
        val a = JArr()
        for (v in this) a.put(v.toAny())
        return a
    }

    fun JsonObject.strOrNull(key: String): String? {
        val v = this[key] ?: return null
        if (v is JsonNull) return null
        return (v as JsonPrimitive).content
    }

    fun JsonObject.stringListOrNull(key: String): List<String>? {
        val v = this[key] ?: return null
        if (v is JsonNull) return null
        return (v as JsonArray).map { (it as JsonPrimitive).content }
    }

    fun JsonObject.long(key: String): Long = (this[key] as JsonPrimitive).long
    fun JsonObject.int(key: String): Int = (this[key] as JsonPrimitive).int
    fun JsonObject.bool(key: String): Boolean = (this[key] as JsonPrimitive).boolean

    /**
     * 结构化输出比较：JSON 对象键序无关（旧 golden 用 JSON-java 录制，其 HashMap 键序不是
     * Android 的插入序；值等价才算数）。两边都能解析成 JSON 时按结构比，否则按字节比。
     */
    fun jsonEquivalent(a: String?, b: String?): Boolean {
        if (a == b) return true
        if (a == null || b == null) return false
        return try {
            Json.parseToJsonElement(a) == Json.parseToJsonElement(b)
        } catch (t: Throwable) {
            false
        }
    }

    fun md5(s: String): String {
        val d = java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        for (b in d) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0xF])
        }
        return sb.toString()
    }

    /**
     * P0-1(1214) 有意偏差的归一：note 行新渲染 `- [备忘] MM-dd 原句`，旧实现是裸原句。
     * golden 不重录，两侧比前把新格式归一回旧形态（偏差记 docs/BC-3c-CHATSTORE.md）。
     */
    fun normNoteRender(s: String): String =
        s.replace(Regex("- \\[备忘\\] (\\d{2}-\\d{2} )?"), "")

    private const val HEX = "0123456789abcdef"
}
