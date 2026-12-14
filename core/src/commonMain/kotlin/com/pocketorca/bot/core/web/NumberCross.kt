package com.pocketorca.bot.core.web

/**
 * W3 ⑤ 数字交叉验证（任务书 §5 W3）：各源正文抽数字+单位，同实体多源一致→高置信；
 * 分歧→两数字+各自来源都写进素材块标注「来源不一致：A 说 x，B 说 y」，禁模型擅自取一。
 *
 * 实体邻近词 = 数字前紧邻的连续 CJK 串（≤8 字）；单位归类货币/百分比/基点/电量/其他，
 * 同类单位内做数值归一（万亿/亿/万 换算成「亿」）再比对。
 */
object NumberCross {

    /** 一条源内抽到的数字。 */
    data class Num(val context: String, val value: Double, val unitClass: String, val unit: String)

    /** 供合成用的分歧/一致行。 */
    data class Cross(val key: String, val agree: Boolean, val entries: List<Pair<String, String>>)

    private val NUM = Regex("""(\d[\d,，]*(?:\.\d+)?)\s*(%|％|个基点|bps|美元|\$|元|人民币|千瓦时|度|℃|万亿|千亿|百万|亿|万)""")

    /** 单位 → 归一类；数值归一系数（统一到该类基准单位）。 */
    private val UNITS: Map<String, Pair<String, Double>> = mapOf(
        "%" to ("pct" to 1.0), "％" to ("pct" to 1.0),
        "美元" to ("cur" to 1.0), "\$" to ("cur" to 1.0), "元" to ("cur" to 1.0), "人民币" to ("cur" to 1.0),
        "个基点" to ("bps" to 1.0), "bps" to ("bps" to 1.0),
        "千瓦时" to ("energy" to 1.0), "度" to ("energy" to 1.0),
        "万亿" to ("num" to 10000.0), "千亿" to ("num" to 1000.0), "亿" to ("num" to 1.0),
        "百万" to ("num" to 0.01), "万" to ("num" to 0.0001),
    )

    fun extract(text: String): List<Num> {
        val out = ArrayList<Num>()
        for (m in NUM.findAll(text)) {
            val v = m.groupValues[1].replace(",", "").replace("，", "").toDoubleOrNull() ?: continue
            val unit = m.groupValues[2]
            val cls = UNITS[unit]?.first ?: continue
            val start = (m.range.first - 10).coerceAtLeast(0)
            val before = text.substring(start, m.range.first)
            val rawEntity = Regex("[\\u4e00-\\u9fff]{2,8}\$").find(before.trim())?.value ?: ""
            val entity = rawEntity
                ?.replace(Regex("(约|近|超|超过|高达|达|达到|增至|为|计|累计|共)+\$"), "") ?: ""
            if (entity.isBlank()) continue
            out.add(Num(entity, v * (UNITS[unit]?.second ?: 1.0), cls, unit))
        }
        return out
    }

    /** 逐源比对。sources = [(来源名, 正文/摘要)]。只报 ≥2 源共有的键。 */
    fun cross(sources: List<Pair<String, String>>): List<Cross> {
        // key = unitClass + "|" + entity；value = (来源名, 显示值, 归一值)
        val groups = LinkedHashMap<String, MutableList<Triple<String, String, Double>>>()
        for ((name, text) in sources) {
            for (n in extract(text)) {
                if (n.context.isBlank()) continue
                val key = n.unitClass + "|" + n.context
                groups.getOrPut(key) { mutableListOf() }.add(Triple(name, n.unit, n.value))
            }
        }
        val out = ArrayList<Cross>()
        for ((key, list) in groups) {
            if (list.size < 2) continue
            val names = list.map { it.first }.toSet()
            if (names.size < 2) continue // 同一来源重复数字不算交叉
            val v0 = list.first().third
            val agree = list.all { kotlin.math.abs(it.third - v0) < 1e-9 }
            val entries = list.map { it.first to fmt(it.third, it.second) }
            out.add(Cross(key, agree, entries))
        }
        return out
    }

    /** 合成进素材块的标注段（无交叉信息返回空串）。 */
    fun annotate(sources: List<Pair<String, String>>): String {
        val crosses = cross(sources)
        if (crosses.isEmpty()) return ""
        val disagree = crosses.filter { !it.agree }
        if (disagree.isEmpty()) return ""
        val lines = disagree.map { c ->
            val shown = c.entries.joinToString("，") { "${it.first} 说 ${it.second}" }
            "来源不一致：$shown。请以来源原文为准，不要自行取舍。"
        }
        return "\n\n[数字交叉验证] " + lines.joinToString("；")
    }

    private fun fmt(value: Double, unit: String): String {
        val scaled = UNITS[unit]?.second ?: 1.0
        val v = value / scaled
        val s = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.2f".format(v).trimEnd('0').trimEnd('.')
        return s + unit
    }
}
