package com.pocketorca.bot.core.memo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * vc74 新增行为（非平移）：splitSentence 把「X的生日是三月十八」类陈述句剥成 ent/pred/val。
 * 旧行为（val=整句）的实锤：WriteIntent 写入路径落库 (我,生日,我女儿的生日是三月十八)。
 */
class NormSplitSentenceTest {

    @Test
    fun splitsCarSentenceWithSingleCharPredicate() {
        // vc81：PRED 补「车」键。「我的车是黑色途观」此前无键可拆 → 整句落 note 永不取代
        assertEquals(Triple("我", "车", "黑色途观"), Norm.splitSentence("我的车是黑色途观"))
        assertEquals(Triple("女儿", "车", "白色"), Norm.splitSentence("我女儿的车是白色"))
        assertEquals(Triple("我", "车", "小米SU7"), Norm.splitSentence("我的车型是小米SU7"))
    }

    @Test
    fun splitsSubjectPredicateValue() {
        // 实锤原句：ent 应剥出「女儿」，val 应剥出「三月十八」
        assertEquals(Triple("女儿", "生日", "三月十八"), Norm.splitSentence("我女儿的生日是三月十八"))
    }

    @Test
    fun myBirthdayFallsBackToMe() {
        assertEquals(Triple("我", "生日", "3月5日"), Norm.splitSentence("我的生日是3月5日"))
        assertEquals(Triple("我", "生日", "5月8日"), Norm.splitSentence("生日是5月8日"))
    }

    @Test
    fun stripsTrailingPunctuationAndCopula() {
        assertEquals(Triple("我", "居住地", "杭州"), Norm.splitSentence("我住在杭州。"))
        assertEquals(Triple("我", "手机号", "13800000000"), Norm.splitSentence("我的电话号码是13800000000"))
    }

    @Test
    fun longestPredicateKeyWins() {
        // 「生日日期」是长键，不能被「生日」抢先且把「日期」漏进值
        assertEquals(Triple("我", "生日", "3月5日"), Norm.splitSentence("我的生日日期是3月5日"))
    }

    @Test
    fun noPredicateOrNullValueFallsBack() {
        assertNull(Norm.splitSentence("我对花生过敏"))       // 谓词表无「过敏」
        assertNull(Norm.splitSentence("记住"))               // 空
        assertNull(Norm.splitSentence("我的生日是"))         // 谓词后无值
    }
}
