package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** InjectLogic 行为单测（断言随迁自 LlamaLogicTest vc234/vc236/vc237/vc238 相关用例）。 */
class InjectLogicTest {

    private val tz = TimeZone.of("Asia/Shanghai")

    private fun msgs(vararg kv: String): JArr {
        val a = JArr()
        var i = 0
        while (i + 1 < kv.size) {
            a.put(JObj().put("role", kv[i]).put("content", kv[i + 1]))
            i += 2
        }
        return a
    }

    @Test
    fun s0ConstantIsFrozen() {
        val s0 = InjectLogic.S0
        val tok = MemoLogic.estTokens(s0)
        assertTrue(tok in 300..470, "vc85: S0 v5 估算 token 在 300-470（估 $tok；478 tok Qwen 实测口径）")
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest(s0.encodeToByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("d4e42260d0a661b0176625c0be1442b0", md5, "S0 v5 md5 对账（真值=docs/SYSTEM-S0-v5.md）")
        assertFalse(s0.contains("三句以内"), "vc85: 删「三句以内」铁律")
        assertTrue(s0.contains("长度跟着问题走") && s0.contains("不要空洞总结"), "vc85: 域分流+信息量条款在位")
        assertFalse(InjectLogic.isBlockText(s0), "vc234A2: S0 提到 <memo v=N> 不得被判成块")
        assertTrue(s0.contains("【角色】") && s0.contains("【红线】"), "vc234B")
        assertTrue(s0.indexOf("[今天]") > 0, "vc234C")
    }

    @Test
    fun todayLineFormat() {
        val tl = InjectLogic.todayLine(1796546332961L, tz)
        assertEquals("[今天] 2026-12-06", tl)
        assertTrue(Regex("^\\[今天] \\d{4}-\\d{2}-\\d{2}$").matches(tl))
    }

    @Test
    fun ensureSystemIdempotentInsertAndAppend() {
        val s0 = InjectLogic.S0
        val m1 = msgs("user", "你好")
        assertEquals(1, InjectLogic.ensureSystem(m1, s0), "vc234G: 无 system → 插到最前")
        assertEquals("system", m1.optJSONObject(0)!!.optString("role"), "vc234H")
        assertEquals(0, InjectLogic.ensureSystem(m1, s0), "vc234I: 已有 S0 → 幂等")
        assertEquals(s0, m1.optJSONObject(0)!!.optString("content"), "vc234J: system 字节不变")

        val m2 = msgs("system", "工具档硬约束", "user", "你好")
        assertEquals(2, InjectLogic.ensureSystem(m2, s0), "vc234K: 已有其它 system → 追加")
        assertTrue(m2.optJSONObject(0)!!.optString("content").startsWith("工具档硬约束"), "vc234L")

        assertEquals(0, InjectLogic.ensureSystem(null, s0))
        assertEquals(0, InjectLogic.ensureSystem(m2, ""))
    }

    @Test
    fun blockPlacementAndReplacement() {
        val blk = MemoLogic.build("设定A", "", listOf("- [确] 2026-03-12 妈妈 生日 三月十二"), 7, "[今天] 2026-12-06").text
        val m = msgs("system", "工具档硬约束", "user", "第一问", "assistant", "答", "user", "第二问")
        assertEquals(1, InjectLogic.ensureBlock(m, blk), "vc234M")
        assertEquals(5, m.length(), "vc234N")
        assertEquals("user", m.optJSONObject(3)!!.optString("role"), "vc234O")
        assertTrue(m.optJSONObject(3)!!.optString("content").startsWith("<memo v=7>"), "vc234P")
        assertTrue(m.optJSONObject(0)!!.optString("content").startsWith("工具档硬约束"), "vc234P2")
        assertEquals("第二问", m.optJSONObject(4)!!.optString("content"), "vc234Q")
        assertEquals(0, InjectLogic.ensureBlock(m, blk), "vc234R")
        assertEquals(2, InjectLogic.ensureBlock(m, blk.replace("设定A", "设定B")), "vc234T")
        assertTrue(m.optJSONObject(3)!!.optString("content").contains("设定B"), "vc234U")
        InjectLogic.removeBlock(m)
        assertEquals(4, m.length(), "vc234V")
        assertFalse(InjectLogic.hasBlock(m), "vc234W")

        // 没有 user → 追加到末尾
        val noUser = msgs("system", "硬约束", "assistant", "答")
        assertEquals(1, InjectLogic.ensureBlock(noUser, blk))
        assertEquals(3, noUser.length())
    }

    @Test
    fun blockContentOrdering() {
        val blk = MemoLogic.build(
            "设定A", "", listOf("- [确] 2026-03-12 妈妈 生日 三月十二"), 7, "[今天] 2026-12-06",
        ).text
        assertTrue(blk.indexOf("[今天] 2026-12-06") > 0 && blk.indexOf("[今天]") < blk.indexOf("[设定]"), "vc234X")
        assertTrue(blk.contains("[相关记忆]"), "vc234Y")
        assertFalse(blk.contains("superseded") || blk.contains("pending"), "vc234Z")
        val noHit = MemoLogic.build("设定A", "", emptyList(), 7, "[今天] 2026-12-06").text
        assertFalse(noHit.contains("[相关记忆]"), "vc234AA")
    }

    @Test
    fun needRefreshMatrix() {
        val old = listOf("- [确] A")
        val same = listOf("- [确] A")
        val more = listOf("- [确] A", "- [确] B")
        assertTrue(InjectLogic.needRefresh(true, false, false, "q", "q", old, same), "vc234AB")
        assertTrue(InjectLogic.needRefresh(false, true, false, "q", "q", old, same), "vc234AC")
        assertTrue(InjectLogic.needRefresh(false, false, true, "q", "q", old, same), "vc234AD")
        assertFalse(InjectLogic.needRefresh(false, false, false, "q", "q", old, same), "vc234AE")
        assertFalse(InjectLogic.needRefresh(false, false, false, "q1", "q2", old, same), "vc234AF")
        assertTrue(InjectLogic.needRefresh(false, false, false, "q1", "q2", old, more), "vc234AG")
        assertTrue(InjectLogic.needRefresh(false, false, false, null, "q", old, same))
        assertFalse(InjectLogic.needRefresh(false, false, false, "q", null, old, same))
        assertFalse(InjectLogic.needRefresh(false, false, false, "q1", "q2", old, emptyList()))
    }

    @Test
    fun fieldsFromLinePrefersStructuredRow() {
        val f1 = InjectLogic.fieldsFromLine("- [偏好] 12-06 我：偏好 = 了吗 (src:import)", "我：偏好 = 了吗")
        assertEquals("我", f1[0], "vc234AH")
        assertEquals("偏好", f1[1], "vc234AI")
        assertEquals("了吗", f1[2], "vc234AJ")
        val f3 = InjectLogic.fieldsFromLine("- [偏好] 12-06 我: 偏好 = 了吗 (src:import)", "我: 偏好 = 了吗")
        assertEquals("了吗", f3[2], "vc234AJ2")
        val f2 = InjectLogic.fieldsFromLine("- [偏好] 12-06 我想吃火锅 (src:chat)", "我想吃火锅")
        assertEquals("我想吃火锅", f2[2], "vc234AK")
        assertEquals("我", f2[0])
        assertEquals("偏好", f2[1])
    }

    @Test
    fun customS0SwitchesAndStripsCleanly() {
        val custom = "你是老板的私人助理。\n只回答要点。"
        val m = msgs("user", "你好")
        assertEquals(1, InjectLogic.ensureSystem(m, custom), "vc236A: 自定义 S0 首次插入")
        assertEquals(0, InjectLogic.ensureSystem(m, custom), "vc236B: 第二轮 0 改动")
        assertTrue(InjectLogic.hasS0(m, custom), "vc236D: hasS0 认自定义文案")
        assertFalse(InjectLogic.hasS0(m, InjectLogic.S0), "vc236E")

        // 自定义文案 → 默认文案：旧段被剥掉，不叠加
        assertEquals(2, InjectLogic.ensureSystem(m, InjectLogic.S0, custom))
        assertEquals(InjectLogic.S0, m.optJSONObject(0)!!.optString("content"))
        InjectLogic.removeAll(m, InjectLogic.S0, custom)
        assertEquals(1, m.length(), "removeAll 后只剩 user")
        assertEquals("你好", m.optJSONObject(0)!!.optString("content"))
    }

    @Test
    fun stripHelpersOnlyTouchTailSections() {
        val s0 = InjectLogic.S0
        assertEquals("硬约束", InjectLogic.stripS0("硬约束\n\n$s0"))
        assertEquals("只有硬约束", InjectLogic.stripS0("只有硬约束"))
        assertEquals("", InjectLogic.stripS0(null))
        assertEquals("硬约束", InjectLogic.stripPrev("硬约束\n\n自定义", "自定义"))
        assertEquals("硬约束\n\n自定义", InjectLogic.stripPrev("硬约束\n\n自定义", "别的"))
        assertEquals(null, InjectLogic.stripPrev(null, null))
        assertEquals("前文", InjectLogic.stripTail("前文\n\n$s0", s0))
    }

}
