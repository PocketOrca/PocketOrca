package com.pocketorca.bot.core.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

/** v0.1.1 #2 单位换算：换算表确定性，三组规则 + 方向 + 别名。 */
class UnitConvertTest {

    @Test
    fun kgToJin() {
        val h = UnitConvert.convert("5公斤等于多少斤")
        assertNotNull(h)
        assertEquals("10", h!!.result)
        assertEquals("公斤", h.from)
        assertEquals("斤", h.to)
        assertEquals("5 公斤 = 10 斤", h.reply)
    }

    @Test
    fun jinToKgFraction() {
        val h = UnitConvert.convert("3斤换成公斤是多少")
        assertNotNull(h)
        assertEquals("1.5", h!!.result)
    }

    @Test
    fun celsiusToFahrenheit() {
        val h = UnitConvert.convert("37℃换算成℉是多少")
        assertNotNull(h)
        assertEquals("98.6", h!!.result)
    }

    @Test
    fun fahrenheitToCelsius() {
        val h = UnitConvert.convert("72华氏度等于多少摄氏度")
        assertNotNull(h)
        assertEquals("22.2222222222", h!!.result)
        assertEquals("72", h.value)
    }

    @Test
    fun kmToMilesAndAlias() {
        assertNotNull(UnitConvert.convert("10公里是多少英里"))
        assertEquals(
            UnitConvert.convert("10公里是多少英里")!!.result,
            UnitConvert.convert("10km in miles").also { assertNotNull(it) }!!.result,
        )
        // 英文别名归一到中文展示名
        assertEquals("公里", UnitConvert.convert("10km in miles")!!.from)
    }

    @Test
    fun zeroAndLarge() {
        assertEquals("0", UnitConvert.convert("0公斤等于多少斤")!!.result)
        assertEquals("2000", UnitConvert.convert("1000公斤等于多少斤")!!.result)
    }

    @Test
    fun nonUnitSentencesReturnNull() {
        assertNull(UnitConvert.convert("5加3等于多少"))
        assertNull(UnitConvert.convert("帮我记住我的车是黑色途观"))
        assertNull(UnitConvert.convert(""))
        assertNull(UnitConvert.convert(null))
        // 只有单位没有换算问法 → 不触发
        assertNull(UnitConvert.convert("我的车5米长"))
        // 同温标不换算（from≠to 闸）
        assertNull(UnitConvert.convert("37℃换算成摄氏度是多少"))
    }

    @Test
    fun mileageWordNotConverted() {
        // 「迈」刻意不支持（口语多义：公里/时 vs 英里），不许机械判定
        assertNull(UnitConvert.convert("120迈是多少公里"))
    }
}
