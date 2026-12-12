package com.pocketorca.bot.core.memo

/**
 * Java 语义复刻（Kotlin stdlib 的默认行为不等于 Java，逐字节平移时必须显式复刻）。
 */

/** java.lang.String.trim()：只去 <= U+0020 的字符，全角空格 U+3000 保留。 */
internal fun String.jtrim(): String {
    var a = 0
    var b = length
    while (a < b && this[a] <= '\u0020') a++
    while (b > a && this[b - 1] <= '\u0020') b--
    return substring(a, b)
}

/**
 * java.lang.String.split("\n")（limit=0，丢弃尾部空串）/ split("\n", -1)（全保留）。
 * Kotlin 的 split 不丢尾空串，直接照抄会改变 entryLines/appendOrMerge 的行数。
 */
internal fun javaSplitLines(s: String, keepTrailing: Boolean): List<String> {
    if (s.isEmpty()) return emptyList()
    val out = ArrayList<String>()
    var start = 0
    for (i in s.indices) {
        if (s[i] == '\n') {
            out.add(s.substring(start, i))
            start = i + 1
        }
    }
    out.add(s.substring(start))
    if (!keepTrailing) {
        while (out.isNotEmpty() && out[out.size - 1].isEmpty()) out.removeAt(out.size - 1)
    }
    return out
}
