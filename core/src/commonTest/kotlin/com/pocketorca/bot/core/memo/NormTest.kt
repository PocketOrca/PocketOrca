package com.pocketorca.bot.core.memo

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

/** Norm 平移等价单测：断言取自 LLM 侧 LlamaLogicTest（vc231/vc233/vc240 相关用例），时区固定 Asia/Shanghai。 */
class NormTest {

    private val tz = TimeZone.of("Asia/Shanghai")

    @Test
    fun textNormalizesFullwidthAndTrailingPunct() {
        // 旧 Java 的 String.trim() 只去 <= U+0020；全角空格 U+3000 必须保留，否则实体名与旧库不一致
        assertEquals("　ABC123", Norm.text("　ＡＢＣ１２３  "))
        assertEquals("ABC123", Norm.text("  ＡＢＣ１２３  "))
        assertEquals("abc", Norm.text("ａｂｃ"))
        assertEquals("妈妈生日", Norm.text("妈妈生日。"))
        assertEquals("妈妈生日", Norm.text("妈妈生日，,！"))
        assertEquals("", Norm.text(null))
        assertEquals("", Norm.text("   "))
    }

    @Test
    fun entityStripsPossessivePrefixThenAlias() {
        assertEquals("妈妈", Norm.entity("我的妈妈"))
        assertEquals("妈妈", Norm.entity("我妈"))
        assertEquals("老婆", Norm.entity("我的媳妇"))
        assertEquals("老婆", Norm.entity("老婆"))
        assertEquals("我", Norm.entity("本人"))
        assertEquals("海康", Norm.entity("海康威视"))
        assertEquals("自定义实体", Norm.entity("自定义实体"))
        assertEquals("", Norm.entity(""))
    }

    @Test
    fun entityInPicksLongestAlias() {
        assertEquals("妈妈", Norm.entityIn("我妈的生日是哪天"))
        // 「我爸爸」比「爸爸」长，命中最长者 → 爸爸
        assertEquals("爸爸", Norm.entityIn("我爸爸今年几岁"))
        assertEquals("", Norm.entityIn("今天天气怎么样"))
    }

    @Test
    fun predicateMapping() {
        assertEquals("生日", Norm.predicate("过生日"))
        assertEquals("生日", Norm.predicate("生日"))
        assertEquals("手机号", Norm.predicate("电话"))
        assertEquals("持仓股数", Norm.predicate("持有"))
        assertEquals("未知谓词", Norm.predicate("未知谓词"))
        // 最长优先；「哪天」「生日」并列 2 字，取表中先出现者「哪天」→ 日期
        assertEquals("日期", Norm.predicateIn("我想问一下妈妈的生日是哪天"))
        assertEquals("生日", Norm.predicateIn("妈妈的生日日期"))
    }

    @Test
    fun isoRoundTripAtLocalMidnight() {
        val ms = Norm.isoToMs("2026-12-12", tz)
        assertEquals("2026-12-12", Norm.msToIso(ms, tz))
        assertEquals(0L, Norm.isoToMs("bad", tz))
        assertEquals("", Norm.mmdd(0, tz))
        assertEquals("12-06", Norm.mmdd(Norm.isoToMs("2026-12-06", tz), tz))
    }

    @Test
    fun relativeDaysAgainstFixedNow() {
        // 2026-12-12 09:00 +08:00
        val now = Norm.isoToMs("2026-12-12", tz) + 9 * 3600_000L
        assertEquals("2026-12-12", Norm.date("今天", now, tz))
        assertEquals("2026-12-11", Norm.date("昨天", now, tz))
        assertEquals("2026-12-10", Norm.date("前天", now, tz))
        assertEquals("2026-12-13", Norm.date("明天", now, tz))
        assertEquals("2026-12-14", Norm.date("后天", now, tz))
        assertEquals("2026-12-15", Norm.date("大后天", now, tz))
        assertEquals("2026-12-05", Norm.date("上周", now, tz))
        assertEquals("2026-12-12", Norm.date("本周", now, tz))
        assertEquals("2026-12-19", Norm.date("下周", now, tz))
    }

    @Test
    fun relativeMonthsAndYearsClampDay() {
        // 2026-03-31 上个月 → 2 月末（2026 非闰年 28 日）
        val m31 = Norm.isoToMs("2026-03-31", tz) + 9 * 3600_000L
        assertEquals("2026-02-28", Norm.date("上个月", m31, tz))
        assertEquals("2026-04-30", Norm.date("下个月", m31, tz))
        val now = Norm.isoToMs("2026-12-12", tz) + 9 * 3600_000L
        assertEquals("2025-12-12", Norm.date("去年", now, tz))
        assertEquals("2027-12-12", Norm.date("明年", now, tz))
        assertEquals("2026-12-12", Norm.date("今年", now, tz))
    }

    @Test
    fun explicitDatesNormalize() {
        assertEquals("2026-03-12", Norm.date("2026-3-12", 0L, tz))
        assertEquals("2026-03-12", Norm.date("03-12", Norm.isoToMs("2026-12-12", tz), tz))
        assertEquals("", Norm.date("不知道哪天", 0L, tz))
    }

    @Test
    fun chineseMonthDay() {
        val now = Norm.isoToMs("2026-12-12", tz)
        assertEquals("2026-03-12", Norm.date("三月十二", now, tz))
        assertEquals("2026-12-06", Norm.date("12月6日", now, tz))
        assertEquals("2026-10-01", Norm.date("10月1号", now, tz))
        assertEquals("", Norm.date("十三月一日", now, tz))
        assertEquals("", Norm.date("三月三十二", now, tz))
    }

    @Test
    fun cnIntParsesChineseNumerals() {
        assertEquals(12, Norm.cnInt("十二"))
        assertEquals(10, Norm.cnInt("十"))
        assertEquals(20, Norm.cnInt("二十"))
        assertEquals(3, Norm.cnInt("三"))
        assertEquals(6, Norm.cnInt("6"))
        assertEquals(-1, Norm.cnInt("百"))
        assertEquals(-1, Norm.cnInt(""))
    }

    @Test
    fun dictionaryAccessorsMatchOriginalTables() {
        assertEquals(37, Norm.entCount)
        // vc81：PRED 增「车型/车→车」两键（33→35），车句拆键用；PRED 末键随之变为「车」
        assertEquals(35, Norm.predCount)
        assertEquals("我妈", Norm.entKey(0))
        assertEquals("妈妈", Norm.entValue(0))
        assertEquals("车", Norm.predKey(Norm.predCount - 1))
        assertEquals("车", Norm.predValue(Norm.predCount - 1))
    }
}
