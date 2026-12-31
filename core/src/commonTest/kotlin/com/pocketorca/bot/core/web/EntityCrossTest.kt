package com.pocketorca.bot.core.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P2-1（v0.1.1 任务书 §P2-1）：实体级交叉验证。1230 取证锚点——
 * 「1923年法国总统是谁」sogou 零结果、baidu 片段/文库页（731 字节反爬壳）均不含「米勒兰」，
 * 素材层无答案时 4B 硬编「杜美格」；本类负责把「分歧/单一来源/无候选」确定性写进素材块。
 */
class EntityCrossTest {

    @Test
    fun `attribution query with disagreeing candidates from two sources`() {
        val q = "1923年 法国总统 是谁"
        val sources = listOf(
            "文库页" to "1923年，法国的总统是谁？许多资料说是杜美格。",
            "百科" to "1921-1924年担任法国总统的是米勒兰（Millerand）。",
        )
        val note = EntityCross.annotate(q, sources)
        assertTrue(note.contains("来源不一致"), note)
        assertTrue(note.contains("文库页") && note.contains("百科"), note)
        assertTrue(note.contains("不要自行取舍"), note)
    }

    @Test
    fun `single source only gets single-source warning`() {
        val q = "相对论是谁提出的"
        val sources = listOf(
            "杂谈" to "很多人说是爱因斯坦提出的相对论。",
            "新闻" to "今日股市收盘，三大指数集体上涨，成交额突破万亿。",
        )
        val note = EntityCross.annotate(q, sources)
        assertTrue(note.contains("仅 1 个来源"), note)
        assertTrue(note.contains("未经多源交叉验证"), note)
    }

    @Test
    fun `no candidates returns empty and no false positive on numbers`() {
        val q = "1923年 法国总统 是谁"
        val sources = listOf(
            "文库页" to "1923年，法国的总统是谁？_百度文库",
            "知乎" to "巴黎奥运进入倒计时，法国人却已躺平。",
        )
        assertEquals("", EntityCross.annotate(q, sources))
    }

    @Test
    fun `non attribution query never annotates`() {
        val q = "美联储 最新 利率"
        val sources = listOf(
            "A" to "美联储主席鲍威尔鲍威尔鲍威尔发表讲话。",
            "B" to "Fed Chair Powell spoke in Washington.",
        )
        assertEquals("", EntityCross.annotate(q, sources))
    }

    @Test
    fun `agreement across two sources is silent`() {
        val q = "1923年 法国总统 是谁"
        val sources = listOf(
            "A" to "1923年出任法国总统的是米勒兰。",
            "B" to "米勒兰担任法国总统直至1924年。",
        )
        assertEquals("", EntityCross.annotate(q, sources))
    }

    @Test
    fun `latin stoplist and role words are filtered`() {
        val cands = EntityCross.candidates("United States President spoke; Alexandre Millerand attended.")
        assertTrue(cands.contains("Alexandre Millerand"), cands.toString())
        assertTrue(cands.none { it.startsWith("United") }, cands.toString())
    }
}
