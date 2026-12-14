package com.pocketorca.bot.core.web

/**
 * HTML 实体解码 + 标签剥离（Bing/维基摘要共用）。
 *
 * 实测（1213，cn.bing.com）：摘要里存在 `&ensp;` 与 `&#0183;` 这类实体；
 * `&#0183;` 是十进制 183（前导零按十进制，不是八进制）。解析后连续空白压成单空格。
 */
object HtmlText {

    private val TAG = Regex("(?is)<[^>]+>")
    private val WS = Regex("[\\s\\u00a0\\u2000-\\u200a\\u3000]+")
    private val NUM_ENTITY = Regex("&#(x?)([0-9a-fA-F]+);")

    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ensp" to "\u2002", "emsp" to "\u2003", "thinsp" to "\u2009",
        "hellip" to "…", "mdash" to "—", "ndash" to "–", "middot" to "·",
        "copy" to "©", "reg" to "®", "trade" to "™", "times" to "×", "divide" to "÷",
    )
    private val NAMED_ENTITY = Regex("&([a-zA-Z]+);")

    /** 剥标签、解实体、压空白。 */
    fun clean(html: String): String {
        val noTags = TAG.replace(html, " ")
        val decoded = decode(noTags)
        return WS.replace(decoded, " ").trim()
    }

    /** 只解实体，不剥标签。 */
    fun decode(s: String): String {
        if (!s.contains('&')) return s
        var out = s
        // 先解数值实体（含 &#x..; 与 &#digits;）
        out = NUM_ENTITY.replace(out) { m ->
            val hex = m.groupValues[1].isNotEmpty()
            val code = m.groupValues[2].toIntOrNull(if (hex) 16 else 10)
            if (code == null || code <= 0 || code > 0x10FFFF) m.value else codeToString(code)
        }
        // 再解命名实体（支持 &amp; 反复出现的简单情形，最多两轮）
        repeat(2) {
            out = NAMED_ENTITY.replace(out) { m ->
                NAMED[m.groupValues[1].lowercase()] ?: m.value
            }
        }
        return out
    }

    private fun codeToString(code: Int): String {
        if (code <= 0xFFFF) return code.toChar().toString()
        val v = code - 0x10000
        val hi = 0xD800 + (v shr 10)
        val lo = 0xDC00 + (v and 0x3FF)
        return charArrayOf(hi.toChar(), lo.toChar()).concatToString()
    }

    /** 百分号解码（urlEncode 的逆；commonMain 无 java.net，%XX 逐字节解 UTF-8）。 */
    fun urlDecode(s: String): String {
        if (!s.contains('%')) return s
        val bytes = ArrayList<Byte>(s.length)
        var i = 0
        fun hex(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val h = hex(s[i + 1])
                val l = hex(s[i + 2])
                if (h >= 0 && l >= 0) {
                    bytes.add(((h shl 4) or l).toByte())
                    i += 3
                    continue
                }
            }
            for (b in c.toString().encodeToByteArray()) bytes.add(b)
            i++
        }
        return bytes.toByteArray().decodeToString()
    }

    /** 百分号编码（RFC 3986 unreserved 之外的 UTF-8 字节）。commonMain 无 java.net。 */
    fun urlEncode(s: String): String {
        val sb = StringBuilder(s.length * 3)
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            val ok = (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            if (ok) sb.append(ch) else sb.append('%').append(HEX[c shr 4]).append(HEX[c and 0xF])
        }
        return sb.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}
