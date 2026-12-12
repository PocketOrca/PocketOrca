package com.pocketorca.bot.core.memo

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * vc238 / vc245 行为断言随迁（旧 LlamaLogicTest 对应方法的非源码断言）。
 *
 * 源码文本断言（vc238AL–AU、vc244A/B、vc245E）按 BC-1b 分母纪律不迁：
 * 它们断的是旧 Java/JS 源码长相，平移后必然失效；真正的契约（SYS 文案、MAX_TOKENS）
 * 由 const val + golden md5 守住（SYS md5 见 ExtractGoldenTest sysMd5）。
 */
class ExtractLogicTest {

    private val TZ = TimeZone.of("Asia/Shanghai")
    private val NOW = 1797037200000L

    private fun row(ent: String, pred: String, v: String, cat: String, conf: Double) =
        ExtractLogic.Row(ent, pred, v, cat, conf)

    @Test
    fun vc238Prompt() {
        val p = ExtractLogic.buildPrompt("我养了一只叫豆豆的猫", "真好，猫多大了", "12-08")
        assertTrue(p.contains("今天日期：12-08"), "vc238A: prompt 带今天日期")
        assertTrue(p.contains("【用户】我养了一只叫豆豆的猫"), "vc238B: prompt 带用户原文")
        assertTrue(p.contains("【助手】真好，猫多大了"), "vc238C: prompt 带助手回复")
        assertTrue(p.contains("示例二"), "vc238D: few-shot 负例在位")
        assertTrue(p.contains("\"cat\""), "vc238E: 输出契约含 cat")
    }

    @Test
    fun vc238Clip() {
        val big = StringBuilder()
        repeat(2500) { big.append('字') }
        val clipped = ExtractLogic.clipInput(big.toString(), "短回复")
        assertTrue(clipped.length <= 2100, "vc238F: 截断后不超预算")
        assertTrue(clipped.contains("中略"), "vc238G: 截断留中略标记")
    }

    @Test
    fun vc238Parse() {
        val good = "```json\n[{\"ent\":\"我\",\"pred\":\"宠物\",\"val\":\"猫，叫豆豆\",\"cat\":\"事实\",\"conf\":0.9}]\n```"
        val g = ExtractLogic.parse(good)
        assertEquals(false, g.failed(), "vc238H: 围栏 JSON 解析成功")
        assertEquals(1, g.rows.size, "vc238I: 解析出 1 条")
        assertEquals("猫，叫豆豆", g.rows[0].value, "vc238J: val 正确")
        assertEquals(0.9, g.rows[0].conf, "vc238K: conf 正确")
        assertEquals(0, ExtractLogic.parse("[]").rows.size, "vc238L: 空数组=0 条且不报错")
        assertEquals(false, ExtractLogic.parse("[]").failed(), "vc238M: 空数组非失败")
        val bad = ExtractLogic.parse("我不记得了")
        assertEquals(true, bad.failed(), "vc238N: 无数组 = 失败（不许静默返空）")
        assertTrue(bad.error.isNotEmpty(), "vc238O: 失败带 error 文案")
        assertEquals(true, ExtractLogic.parse("[{\"ent\":\"我\",]").failed(), "vc238P: 坏 JSON = 失败")
        val drop = ExtractLogic.parse(
            "[{\"ent\":\"我\",\"pred\":\"x\",\"val\":\"\",\"conf\":0.9}," +
                "{\"ent\":\"我\",\"pred\":\"y\",\"val\":\"低置信\",\"conf\":0.1}," +
                "{\"ent\":\"我\",\"pred\":\"z\",\"val\":\"缺 conf\"}," +
                "\"不是对象\"]"
        )
        assertEquals(1, drop.rows.size, "vc238Q: 只留合格项（缺 val/低 conf/非对象全丢）")
        assertEquals(3, drop.dropped, "vc238R: dropped 计数=3")
        assertEquals(0.6, drop.rows[0].conf, "vc238S: 缺 conf 用 DEFAULT_CONF")
        assertEquals(
            0.85,
            ExtractLogic.parse("[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":\"0.85\"}]").rows[0].conf,
            "vc238T: 字符串 conf 可解析"
        )
    }

    @Test
    fun vc238Clean() {
        val cl = ExtractLogic.clean(listOf(row("", "", "我喜欢喝美式咖啡", "偏好", 0.8)), NOW, TZ)
        assertEquals(1, cl.size, "vc238U: 清洗保留 1 条")
        assertTrue(cl[0].ent.isNotEmpty(), "vc238V: ent 缺失时从 val 反推")
        assertEquals("偏好", cl[0].cat, "vc238W: 类别归一")
        assertEquals("事实", ExtractLogic.catOf("乱写"), "vc238X: 未知类别落 事实")
        val abs = ExtractLogic.absolutize("明天去北京", NOW, TZ)
        assertTrue(abs.contains(Norm.date("明天", NOW, TZ)), "vc238Y: 相对时间绝对化")
        val longVal = StringBuilder()
        repeat(80) { longVal.append('长') }
        val truncated = ExtractLogic.clean(listOf(row("我", "x", longVal.toString(), "事实", 0.9)), NOW, TZ)
        assertTrue(
            truncated[0].value.length <= ExtractLogic.MAX_VAL_CHARS,
            "vc238Z: 超长 val 截断"
        )
    }

    @Test
    fun vc238ProposalLine() {
        val cl = ExtractLogic.clean(listOf(row("", "", "我喜欢喝美式咖啡", "偏好", 0.8)), NOW, TZ)
        val line = ExtractLogic.toLine(cl[0], "12-08")
        assertTrue(line.contains("(src:llm)"), "vc238AA: 提案行 src=llm")
        assertTrue(line.contains("conf=0.80"), "vc238AB: 提案行带 conf")
        val body = MemoLogic.bodyOf(line)
        assertTrue(body.endsWith("conf=0.80"), "vc238AC: bodyOf 保留 conf 尾巴")
        assertEquals("我喜欢喝美式咖啡", ExtractLogic.stripConf(body), "vc238AD: stripConf 剥净")
        assertEquals("没有尾巴", ExtractLogic.stripConf("没有尾巴"), "vc238AE: 无 conf 原样返回")
    }

    @Test
    fun vc245Salvage() {
        val trunc = "[{\"ent\":\"我\",\"pred\":\"名字\",\"val\":\"张三\",\"cat\":\"事实\",\"conf\":0.9}," +
            "{\"ent\":\"我\",\"pred\":\"行程\",\"val\":\"下周去北"
        val p1 = ExtractLogic.parse(trunc)
        assertEquals(false, p1.failed(), "vc245A-salvage ok")
        assertEquals(1, p1.rows.size, "vc245A-salvage rows=1")
        val p2 = ExtractLogic.parse("[{\"ent\":\"我\"")
        assertEquals(true, p2.failed(), "vc245B-no-salvage failed")
        assertTrue(p2.error.contains("截断"), "vc245B-no-salvage msg")
        val p3 = ExtractLogic.parse("这段对话没有值得记住的事实。")
        assertEquals(true, p3.failed(), "vc245C-no-array failed")
        assertTrue(p3.error.contains("没有 JSON 数组"), "vc245C-no-array msg")
        val p4 = ExtractLogic.parse(
            "[{\"ent\":\"我\",\"pred\":\"宠物\",\"val\":\"猫\",\"cat\":\"事实\",\"conf\":0.9}]"
        )
        assertEquals(false, p4.failed(), "vc245D-normal ok")
        assertEquals(1, p4.rows.size, "vc245D-normal rows=1")
    }
}
