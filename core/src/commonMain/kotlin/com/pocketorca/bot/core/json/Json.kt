package com.pocketorca.bot.core.json

/**
 * org.json 兼容薄封装（BC-0 R1 对策）。
 *
 * 旧实现全链用 org.json 的 JSONObject/JSONArray：put 语义、optString 回退、字段顺序、
 * 以及 toString 的转义规则都会进入 HTTP body 与 golden 的 md5。这里不换语义，只换实现：
 *  - 字段顺序 = 插入顺序（LinkedHashMap，与 org.json 相同）；
 *  - [JObj.toString]/[JArr.toString] 复刻 org.json 的 quote()：
 *      `"` `\` `/` 反斜杠转义；\b \t \n \f \r 短转义；
 *      c < 0x20、0x80..0x9F、0x2000..0x20FF → \u00xx
 *  - [JArr.put] 为「按下标赋值，必要时补 null」，与 org.json JSONArray.put(int,Object) 一致
 *    （旧代码用「先 put(NULL) 撑长再逐位后移」做插入，依赖的正是这个语义）。
 */
class JObj {

    internal val map: LinkedHashMap<String, Any?> = LinkedHashMap()

    fun put(key: String, value: Any?): JObj {
        map[key] = value
        return this
    }

    fun has(key: String): Boolean = map.containsKey(key)

    /** org.json JSONObject.opt：缺失返回 null；值原样（不做 String 转换）。 */
    fun opt(key: String): Any? = map[key]

    fun remove(key: String) {
        map.remove(key)
    }

    fun length(): Int = map.size

    fun keySet(): List<String> = map.keys.toList()

    /** org.json 语义：String 原样；null/缺失 → def；其它 String.valueOf(v)。 */
    fun optString(key: String, def: String = ""): String {
        val v = map[key] ?: return def
        return if (v is String) v else v.toString()
    }

    fun optInt(key: String, def: Int = 0): Int {
        val v = map[key] ?: return def
        return when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: def
            // org.json 语义：Boolean 不是数字 → 回落默认值（BC-4a 对拍实测，勿改成 true=1）
            else -> def
        }
    }

    fun optBoolean(key: String, def: Boolean = false): Boolean {
        val v = map[key] ?: return def
        return when (v) {
            is Boolean -> v
            is String -> v.equals("true", ignoreCase = true)
            else -> def
        }
    }

    fun optJSONObject(key: String): JObj? = map[key] as? JObj

    fun optJSONArray(key: String): JArr? = map[key] as? JArr

    override fun toString(): String = JsonText.write(this)
}

class JArr {

    internal val list: ArrayList<Any?> = ArrayList()

    fun put(value: Any?): JArr {
        list.add(value)
        return this
    }

    /** org.json JSONArray.put(index, value)：下标存在则覆盖，否则用 null 补齐到该下标。 */
    fun put(index: Int, value: Any?): JArr {
        require(index >= 0) { "index < 0" }
        if (index < list.size) {
            list[index] = value
        } else {
            while (index != list.size) list.add(null)
            list.add(value)
        }
        return this
    }

    fun get(index: Int): Any? = list[index]

    fun optJSONObject(index: Int): JObj? = if (index in list.indices) list[index] as? JObj else null

    fun optString(index: Int, def: String = ""): String {
        if (index !in list.indices) return def
        val v = list[index] ?: return def
        return if (v is String) v else v.toString()
    }

    fun remove(index: Int) {
        if (index in list.indices) list.removeAt(index)
    }

    fun length(): Int = list.size

    fun isEmpty(): Boolean = list.isEmpty()

    override fun toString(): String = JsonText.write(this)
}

internal object JsonText {

    fun write(v: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, v)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(sb, v)
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int -> sb.append(v)
            is Long -> sb.append(v)
            is Double -> sb.append(numberToString(v))
            is Float -> sb.append(numberToString(v.toDouble()))
            is JObj -> {
                sb.append('{')
                var first = true
                for ((k, value) in v.map) {
                    if (!first) sb.append(',')
                    first = false
                    quote(sb, k)
                    sb.append(':')
                    writeValue(sb, value)
                }
                sb.append('}')
            }
            is JArr -> {
                sb.append('[')
                for (i in v.list.indices) {
                    if (i > 0) sb.append(',')
                    writeValue(sb, v.list[i])
                }
                sb.append(']')
            }
            else -> quote(sb, v.toString())
        }
    }

    /** org.json JSONObject.numberToString。 */
    private fun numberToString(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return "null"
        val l = d.toLong()
        return if (l.toDouble() == d) l.toString() else d.toString()
    }

    /** org.json JSONStringer.quote 的逐字符复刻。 */
    fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"', '\\', '/' -> sb.append('\\').append(c)
                '\b' -> sb.append("\\b")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                '\u000C' -> sb.append("\\f")
                '\r' -> sb.append("\\r")
                else -> {
                    if (c < ' ' || (c in '\u0080'..'\u009F') || (c in '\u2000'..'\u20FF')) {
                        sb.append("\\u")
                        val code = c.code
                        sb.append(HEX[(code shr 12) and 0xF])
                        sb.append(HEX[(code shr 8) and 0xF])
                        sb.append(HEX[(code shr 4) and 0xF])
                        sb.append(HEX[code and 0xF])
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
    }

    private const val HEX = "0123456789abcdef"

    /* ---------------- 解析（测试/录制回放用；只支持标准 JSON） ---------------- */

    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value()
        p.ws()
        require(p.pos == text.length) { "trailing chars at ${p.pos}" }
        return v
    }

    private class Parser(val s: String) {
        var pos = 0

        fun ws() {
            while (pos < s.length) {
                val c = s[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        fun value(): Any? {
            ws()
            require(pos < s.length) { "unexpected end" }
            return when (s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"', '\'' -> str()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> num()
            }
        }

        fun obj(): JObj {
            pos++ // {
            val o = JObj()
            ws()
            if (pos < s.length && s[pos] == '}') { pos++; return o }
            while (true) {
                ws()
                val k = str()
                ws()
                require(pos < s.length && s[pos] == ':') { "expect :" }
                pos++
                o.put(k, value())
                ws()
                require(pos < s.length) { "unexpected end in object" }
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return o }
                    else -> error("expect , or } at $pos")
                }
            }
        }

        fun arr(): JArr {
            pos++ // [
            val a = JArr()
            ws()
            if (pos < s.length && s[pos] == ']') { pos++; return a }
            while (true) {
                a.put(value())
                ws()
                require(pos < s.length) { "unexpected end in array" }
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return a }
                    else -> error("expect , or ] at $pos")
                }
            }
        }

        fun str(): String {
            // 旧实现吃的是 org.json（Android JSONTokener）：字符串可用单引号或双引号开引，
            // 遇到同种引号即结束。ExtractLogic.parse 解析模型输出，宽松语义必须一致。
            require(pos < s.length && (s[pos] == '"' || s[pos] == '\'')) { "expect string at $pos" }
            val q = s[pos]
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    q -> return sb.toString()
                    '\\' -> {
                        require(pos < s.length) { "bad escape" }
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            't' -> sb.append('\t')
                            'n' -> sb.append('\n')
                            'f' -> sb.append('\u000C')
                            'r' -> sb.append('\r')
                            'u' -> {
                                require(pos + 4 <= s.length) { "bad unicode escape" }
                                val hex = s.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> error("bad escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("unterminated string")
        }

        fun num(): Number {
            val start = pos
            if (pos < s.length && (s[pos] == '-' || s[pos] == '+')) pos++
            var isDouble = false
            while (pos < s.length) {
                val c = s[pos]
                if (c in '0'..'9') { pos++ }
                else if (c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') { isDouble = true; pos++ }
                else break
            }
            val t = s.substring(start, pos)
            return if (isDouble) t.toDouble() else (t.toLongOrNull() ?: t.toDouble())
        }

        fun expect(word: String) {
            require(s.startsWith(word, pos)) { "expect $word at $pos" }
            pos += word.length
        }
    }
}

/** 测试/录制回放便利入口。 */
fun parseJson(text: String): Any? = JsonText.parse(text)
