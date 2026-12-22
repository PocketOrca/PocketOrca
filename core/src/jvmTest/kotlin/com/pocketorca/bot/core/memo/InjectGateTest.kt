package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.pocketorca.bot.core.port.MemoNames
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * vc71 注入相关性门控：[常驻]/[备忘]/[经历] 按查询实词过滤，无关问题看不到无关记忆。
 * 病灶=vc60 测试残留「老婆生日是5月8日」在《沙丘3》问答里被 4B 提及（真机 1222）。
 */
class InjectGateTest {

    private val NOW = 1_797_000_000_000L

    private fun newStore(): MemoStore = MemoStore(FileMemoFiles(createTempDir()), MapFlagStore(), createJvmDb()) { NOW }

    @Test
    fun termsStripStopwordsAndGenericWords() {
        val ts = InjectGate.terms("香港的上映日期", NOW)
        assertTrue(ts.any { it.contains("香港") }, "实词要含香港：$ts")
        assertTrue(InjectGate.terms("讲讲历史", NOW).isEmpty(), "纯泛词→空：${InjectGate.terms("讲讲历史", NOW)}")
        assertTrue(InjectGate.terms("", NOW).isEmpty())
    }

    @Test
    fun filterLinesKeepsOnlyOverlappingLines() {
        val lines = listOf("我老婆生日是5月8日", "《沙丘3》定于12月16日在香港上映")
        val out = InjectGate.filterLines(lines, "香港的", NOW)
        assertTrue(out?.any { it.contains("香港") } == true)
        assertTrue(out?.none { it.contains("老婆生日") } == true, "无关行要被滤掉：$out")
        assertEquals(lines, InjectGate.filterLines(lines, null, NOW), "query=null 原样放行")
        assertEquals(emptyList(), InjectGate.filterLines(lines, "讲讲历史", NOW), "纯泛词→整块不进")
    }

    @Test
    fun gatedBuildForHidesUnrelatedFact() {
        val store = newStore()
        store.facts().put("我", "老婆生日", "5月8日", "", "", "tool", "", 0.9, NOW, NOW)
        val unrelated = store.buildFor("《沙丘3》香港的上映日期", relevanceGate = true)?.text ?: ""
        assertFalse(unrelated.contains("老婆生日"), "门控后无关问题不应看到该事实：$unrelated")

        val related = store.buildFor("我老婆生日是什么", relevanceGate = true)?.text ?: ""
        assertTrue(related.contains("老婆生日"), "相关问句仍应看到：$related")
    }

    @Test
    fun defaultBuildForKeepsLegacyBehavior() {
        val store = newStore()
        store.facts().put("我", "老婆生日", "5月8日", "", "", "tool", "", 0.9, NOW, NOW)
        val block = store.buildFor("《沙丘3》香港的上映日期")?.text ?: ""
        assertTrue(block.contains("老婆生日"), "默认关门控=旧行为（golden 字节等价）：$block")
    }

    @Test
    fun settingSegmentIsNotGated() {
        val store = newStore()
        store.writeAtomic(MemoNames.SETTING, "喜欢简洁的回答")
        store.facts().put("我", "老婆生日", "5月8日", "", "", "tool", "", 0.9, NOW, NOW)
        val block = store.buildFor("《沙丘3》香港的上映日期", relevanceGate = true)?.text ?: ""
        assertTrue(block.contains("[设定]"), "[设定] 不参与门控：$block")
        assertFalse(block.contains("老婆生日"), "抽取产物仍要被滤掉：$block")
    }
}
