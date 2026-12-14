package com.pocketorca.bot.core.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** W3 ⑤：数字交叉验证 fixture 测试。 */
class NumberCrossTest {

    @Test
    fun extractsNumberWithUnitAndEntityContext() {
        val nums = NumberCross.extract("宁德时代麒麟电池能量密度达到255Wh/kg，市占率37.6%。")
        // Wh/kg 不在单位表内，37.6% 应抽出，实体邻近词=「市占率」
        assertTrue(nums.any { it.unitClass == "pct" && it.context.contains("市占率") }, "$nums")
    }

    @Test
    fun sameValueAcrossSourcesIsAgreement() {
        val c = NumberCross.cross(
            listOf(
                "源A" to "研发投入 200亿元。",
                "源B" to "研发投入约 200亿元。",
            ),
        )
        assertTrue(c.isNotEmpty() && c.all { it.agree }, "$c")
    }

    @Test
    fun disagreeingValuesAreFlaggedWithSources() {
        val c = NumberCross.cross(
            listOf(
                "新华网" to "全年营收 3500亿元。",
                "证券时报" to "全年营收 3600亿元。",
            ),
        )
        assertTrue(c.isNotEmpty() && c.none { it.agree }, "$c")
        val note = NumberCross.annotate(
            listOf(
                "新华网" to "全年营收 3500亿元。",
                "证券时报" to "全年营收 3600亿元。",
            ),
        )
        assertTrue(note.contains("来源不一致") && note.contains("新华网") && note.contains("3600亿"), note)
    }

    @Test
    fun unitScalingNormalizesTrillionToYi() {
        val c = NumberCross.cross(
            listOf(
                "A" to "宁德时代市值 1.2万亿元。",
                "B" to "宁德时代市值 12000亿元。",
            ),
        )
        assertTrue(c.isNotEmpty() && c.all { it.agree }, "$c")
    }

    @Test
    fun singleSourceNumbersAreIgnored() {
        assertEquals(emptyList(), NumberCross.cross(listOf("A" to "营收 5000亿元，利润 300亿元。")))
    }

    @Test
    fun sameSourceRepeatedNumberDoesNotCross() {
        val c = NumberCross.cross(listOf("A" to "营收 5000亿元。", "A" to "又说 5000亿元。"))
        assertEquals(emptyList(), c)
    }
}
