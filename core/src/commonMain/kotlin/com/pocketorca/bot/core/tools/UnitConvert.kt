package com.pocketorca.bot.core.tools

/**
 * 单位换算（v0.1.1 #2，1230 用户拍板四项之一）。
 *
 * 换算表确定性：公斤↔斤 / ℃↔℉ / 公里↔英里。只做这三组（用户定清单），
 * 不猜「斤↔两」「迈」这类口语多义词（「迈」日常既指公里/时也指英里，不可机械判定）。
 *
 * 与 [Calc] 分工：Calc 只吃纯算式（数字+运算符）；「5公斤等于多少斤」抽不出二元算式，
 * 由这里按 (数值, 源单位, 连接词, 目标单位) 机械判定，结果同样确定性——不进模型。
 */
object UnitConvert {

    /** 换算命中：reply 是人话回复（数值已按 Calc.fmt 归一）。 */
    data class Hit(val value: String, val from: String, val to: String, val result: String, val reply: String)

    /** 连接词：源单位与目标单位之间能出现的问法。 */
    private val CONNECTORS = arrayOf("换算成", "换算为", "换成", "换为", "转成", "换算一下是多少", "等于多少", "是多少", "等于几", "是多少来着", "converted to", "in")

    /** 数值+源单位（长词在前防截断：千克先于公斤无冲突，都是完整词）。 */
    private const val NUM = "(\\d+(?:\\.\\d+)?)"

    /** 三组换算：from 单位词数组 → (to 单位数组, 换算函数)。方向单独登记，不写反向函数防错。 */
    private data class Rule(val fromWords: List<String>, val toWords: List<String>, val convert: (Double) -> Double)

    private val RULES = listOf(
        // 公斤/千克 ↔ 斤（1 公斤 = 2 斤）
        Rule(listOf("公斤", "千克", "kg", "kilogram"), listOf("斤"), { it * 2 }),
        Rule(listOf("斤"), listOf("公斤", "千克", "kg", "kilogram"), { it / 2 }),
        // ℃ ↔ ℉
        Rule(listOf("℃", "摄氏度", "°c", "°ｃ"), listOf("℉", "华氏度", "°f", "°ｆ")) { c -> c * 9.0 / 5.0 + 32.0 },
        Rule(listOf("℉", "华氏度", "°f", "°ｆ"), listOf("℃", "摄氏度", "°c", "°ｆ")) { f -> (f - 32.0) * 5.0 / 9.0 },
        // 公里/千米 ↔ 英里（1 km = 0.621371192 mile）
        Rule(listOf("公里", "千米", "km", "kilometer"), listOf("英里", "mile", "miles"), { it * 0.621371192 }),
        Rule(listOf("英里", "mile", "miles"), listOf("公里", "千米", "km", "kilometer"), { it / 0.621371192 }),
    )

    /**
     * 从原话抽「N 源单位 + 连接词 + 目标单位」并本地换算。没有命中返回 null（交回 calc/模型）。
     * 同温标不换算（℃→℃ 之类自动被 from≠to 挡掉）。
     */
    fun convert(text: String?): Hit? {
        val t = text?.trim() ?: ""
        if (t.isEmpty()) return null
        for (r in RULES) {
            for (fw in r.fromWords) {
                for (tw in r.toWords) {
                    if (fw == tw) continue
                    for (c in CONNECTORS) {
                        val re = Regex("$NUM\\s*${Regex.escape(fw)}[^\\n]{0,12}?${Regex.escape(c)}\\s*${Regex.escape(tw)}", RegexOption.IGNORE_CASE)
                        val m = re.find(t) ?: continue
                        val v = m.groupValues[1].toDoubleOrNull() ?: continue
                        val out = r.convert(v)
                        if (out.isNaN() || out.isInfinite()) continue
                        val res = Calc.fmt(out)
                        val fromName = displayName(fw)
                        val toName = displayName(tw)
                        val valueStr = Calc.fmt(v)
                        return Hit(
                            value = valueStr,
                            from = fromName,
                            to = toName,
                            result = res,
                            reply = "$valueStr $fromName = $res $toName",
                        )
                    }
                }
            }
        }
        return null
    }

    /** 对外展示用规范名（英文小写别名归一到中文名，回复更符合中文用户语感）。 */
    private fun displayName(w: String): String = when {
        w.equals("kg", true) || w.equals("kilogram", true) -> "公斤"
        w.equals("°c", true) || w == "°ｃ" -> "℃"
        w.equals("°f", true) || w == "°ｆ" -> "℉"
        w.equals("km", true) || w.equals("kilometer", true) -> "公里"
        w.equals("miles", true) -> "英里"
        else -> w
    }
}
