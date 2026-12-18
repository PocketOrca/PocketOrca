package com.pocketorca.bot.core

/**
 * UI 批次 2（1218）引用交互：编号→来源的确定性映射。
 *
 * 红线（任务书 §3）：编号映射由代码做，不赌模型——模型会错标、会编造 [5]。
 * 映射来源 = web_research 素材块（WebResearchTool ⑥ 带引用合成）里的编号来源表，
 * 逐条格式：`[正文 N] 标题\nURL\n摘录` 或 `[摘要 N] 标题\nURL\n摘录`。
 * 正文里出现的 [n] 只有命中本表才渲染为可点角标；超出范围的编号按普通文本显示。
 */
data class CitationSource(
    val no: Int,
    val title: String,
    val url: String,
    /** 页内日期（如 2026-12-15），摘录里没有就为空串。 */
    val date: String = "",
    /** 是否摘要兜底（正文=抓到了全文，摘要=只有 SERP 摘要）。 */
    val fromSnippet: Boolean = false,
)

object Citations {
    /** 与 WebResearchTool 拼块格式逐字对应：`[正文 1] 标题\nURL\n摘录`。 */
    private val SOURCE_LINE =
        Regex("""^\[(正文|摘要)\s+(\d{1,2})]\s*([^\n]+)\n(https?://[^\s，。；、）)】\]"'<>]+)""", RegexOption.MULTILINE)

    /** 摘录/标题里的页内日期（2026-12-15 / 2026年12月15 / 2026.12.15 等），取第一个。 */
    private val DATE = Regex("""(20\d{2})[-年./](\d{1,2})(?:[-月./](\d{1,2}))?""")

    /**
     * 从 web_research 素材块解析来源表。编号取块内标注值（正文/摘要混排时编号连续），
     * 同号重复以后者为准（理论不会出现，防御性覆盖）。
     * 页内日期只在**本条摘录块内**找（到下一个空行/下一条来源为止），不越块取数。
     */
    fun parse(material: String): List<CitationSource> {
        if (material.isEmpty()) return emptyList()
        val ms = SOURCE_LINE.findAll(material).toList()
        val byNo = LinkedHashMap<Int, CitationSource>()
        for ((idx, m) in ms.withIndex()) {
            val no = m.groupValues[2].toIntOrNull() ?: continue
            if (no <= 0) continue
            val url = m.groupValues[4].trimEnd('.', ',', '，', '。', '；', ';', '、')
            if (url.isBlank()) continue
            val title = m.groupValues[3].trim()
            // 本条摘录块 = URL 行尾 → 下一个空行 / 下一条来源行（取近者）
            val from = m.range.last + 1
            var to = material.indexOf("\n\n", from).let { if (it < 0) material.length else it }
            if (idx + 1 < ms.size && ms[idx + 1].range.first < to) to = ms[idx + 1].range.first
            val dm = DATE.find(material.substring(from, to))
            byNo[no] = CitationSource(
                no = no,
                title = title,
                url = url,
                date = dm?.value ?: "",
                fromSnippet = m.groupValues[1] == "摘要",
            )
        }
        return byNo.values.sortedBy { it.no }
    }
}
