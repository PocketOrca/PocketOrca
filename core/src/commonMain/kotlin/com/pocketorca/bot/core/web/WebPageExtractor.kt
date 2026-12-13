package com.pocketorca.bot.core.web

// HTML → 正文抽取。策略：<p> 段落 + <table> 行；样板行黑名单；全段去重保序。
// 与原型 weblookup_v2.py 的 extract() 等价（实测素材：pcauto 销量表、pconline 报价页、163 新闻）。

object WebPageExtractor {

    private val DROP_BLOCKS = Regex(
        "(?is)<(script|style|noscript|svg|nav|footer|header|form|iframe)[^>]*>.*?</\\1>"
    )
    private val P = Regex("(?is)<p[^>]*>(.*?)</p>")
    private val TABLE = Regex("(?is)<table[^>]*>(.*?)</table>")
    private val ROW = Regex("(?is)<tr[^>]*>(.*?)</tr>")
    private val CELL = Regex("(?is)<t[dh][^>]*>(.*?)</t[dh]>")
    private val TITLE = Regex("(?is)<title[^>]*>(.*?)</title>")
    private val TAG = Regex("(?s)<[^>]+>")
    private val BLOCK_BREAK = Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>")

    /** 实测高频样板（pcauto/pconline/163）：命中即整行丢弃。 */
    private val BOILERPLATE = Regex(
        "备案|许可证|举报邮箱|未经授权禁止转载|免责声明|Copyright|版权所有|增值电信业务|" +
            "公网安备|经营许可证|服务条款|意见反馈|扫码关注|下载客户端"
    )
    private val WS = Regex("[ \\t\\u00a0\\u3000]+")
    private val NL = Regex("\\n\\s*\\n+")

    fun title(html: String): String? =
        TITLE.find(html)?.groupValues?.get(1)?.let { clean(it) }?.takeIf { it.isNotEmpty() }

    fun extract(html: String): String {
        val body = html.replace(DROP_BLOCKS, " ")
        val lines = LinkedHashSet<String>()

        for (m in P.findAll(body)) {
            val t = clean(m.groupValues[1])
            if (t.length >= 12 && !isBoilerplate(t)) lines += t
        }
        for (table in TABLE.findAll(body)) {
            for (row in ROW.findAll(table.groupValues[1])) {
                val cells = CELL.findAll(row.groupValues[1])
                    .map { clean(it.groupValues[1]) }
                    .filter { it.isNotEmpty() }
                    .toList()
                if (cells.size >= 2) {
                    val line = cells.joinToString(" | ")
                    if (!isBoilerplate(line)) lines += line
                }
            }
        }
        // 段落不足时降级：按块级标签断行，逐行过滤
        if (lines.sumOf { it.length } < 300) {
            val flat = body.replace(BLOCK_BREAK, "\n").replace(TAG, " ")
            for (raw in flat.split('\n')) {
                val t = clean(raw)
                if (t.length >= 20 && t.count { it == ' ' } < t.length / 3 && !isBoilerplate(t)) lines += t
            }
        }
        return NL.replace(lines.joinToString("\n"), "\n").trim()
    }

    private fun isBoilerplate(line: String) = BOILERPLATE.containsMatchIn(line)

    private fun clean(s: String): String = WS.replace(
        s.replace(TAG, " ")
            .replace("&nbsp;", " ")
            .replace("&nbsp", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">"),
        " "
    ).trim()
}
