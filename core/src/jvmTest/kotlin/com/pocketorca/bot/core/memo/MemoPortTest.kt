package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.pocketorca.bot.core.port.MemoNames
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * BC-4c：MemoPort 行为测试（不含 golden —— 旧端口无独立探针，字节等价已由
 * InjectE2EGoldenTest / InjectGoldenTest 覆盖；这里验的是「端口编排」这一层：
 * 冻结、幂等、开关、注入位置、每轮工具循环重复调用不膨胀）。
 */
class MemoPortTest {

    private val now = 1_780_000_000_000L

    private fun store(dir: File): Pair<MemoStore, MapFlagStore> {
        val flags = MapFlagStore()
        val ms = MemoStore(FileMemoFiles(File(dir, "memo")), flags, createJvmDb()) { now }
        ms.writeAtomic(MemoNames.SETTING, "## 我是谁\n- 叫达沃，做安卓 ROM 出身\n")
        return ms to flags
    }

    private fun msgs(vararg pairs: Pair<String, String>): JArr {
        val a = JArr()
        for ((role, content) in pairs) a.put(JObj().put("role", role).put("content", content))
        return a
    }

    private fun blocks(a: JArr): List<String> {
        val out = ArrayList<String>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val c = o.optString("content", "")
            if (c.startsWith("<memo")) out += c
        }
        return out
    }

    private fun systemText(a: JArr): String {
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("role", "") == "system") return o.optString("content", "")
        }
        return ""
    }

    @Test
    fun injectsS0AndFrozenBlockThenStaysIdempotent() = runBlocking {
        val dir = Files.createTempDirectory("memoport").toFile()
        val (ms, _) = store(dir)
        val port = MemoPort(ms)

        val m = msgs("system" to "你是助手。", "user" to "我在做什么")
        port.inject(m)

        assertTrue(systemText(m).isNotEmpty(), "S0 未落进 system")
        val b1 = blocks(m)
        assertEquals(1, b1.size, "应恰好注入一个 <memo> 块，实际 ${b1.size}")
        // 块必须在最后一条 user 之前，且不进 system
        val lastUser = (0 until m.length()).last { m.optJSONObject(it)?.optString("role", "") == "user" }
        val blockIdx = (0 until m.length()).first { (m.optJSONObject(it)?.optString("content", "") ?: "").startsWith("<memo") }
        assertTrue(blockIdx < lastUser, "块必须插在最后一条 user 之前")

        // 幂等：同一会话内再调一次，字节不变（工具循环每轮都会调）
        val before = m.toString()
        port.inject(m)
        port.inject(m)
        assertEquals(before, m.toString(), "重复注入必须字节不变")
        assertEquals(b1, blocks(m))

        // 冻结证据：缓存块 == 实际注入块
        assertEquals(b1[0], port.frozenBlock())
    }

    @Test
    fun injectBodyRewritesJsonBody() = runBlocking {
        val dir = Files.createTempDirectory("memoport").toFile()
        val (ms, _) = store(dir)
        val port = MemoPort(ms)
        val body = "{\"model\":\"local\",\"messages\":[{\"role\":\"user\",\"content\":\"我在做什么\"}]}"
        val out = port.injectBody(body)
        val j = parseJson(out) as JObj
        val arr = j.optJSONArray("messages")!!
        assertEquals(1, blocks(arr).size, "injectBody 未注入块")
        assertEquals("local", j.optString("model", ""), "其余字段必须原样保留")
    }

    @Test
    fun switchOffRemovesS0AndBlock() = runBlocking {
        val dir = Files.createTempDirectory("memoport").toFile()
        val (ms, flags) = store(dir)
        val port = MemoPort(ms)
        val m = msgs("system" to "你是助手。", "user" to "我在做什么")
        port.inject(m)
        assertTrue(blocks(m).isNotEmpty())

        flags.putBool("memoInject", false)
        port.inject(m)
        assertTrue(blocks(m).isEmpty(), "关掉注入后块必须移除")
        assertEquals("你是助手。", systemText(m), "关掉注入后 system 必须还原成原始文案（S0 全剥）")
    }

    @Test
    fun newSessionRecomputesBlock() = runBlocking {
        val dir = Files.createTempDirectory("memoport").toFile()
        val (ms, _) = store(dir)
        val port = MemoPort(ms)
        val m1 = msgs("user" to "我在做什么")
        port.inject(m1)
        val b1 = blocks(m1).first()

        // 换会话（新 epoch）→ 必须重算，而不是沿用冻结块
        ms.bumpSession()
        ms.writeAtomic(MemoNames.SETTING, "## 我是谁\n- 叫达沃，做安卓 ROM 出身\n- 最近在写 PocketOrca\n")
        val m2 = msgs("user" to "我在做什么")
        port.inject(m2)
        val b2 = blocks(m2).let { assertNotNull(it.firstOrNull()); it.first() }
        assertTrue(b1 != b2, "新会话 + 设定变更后块必须重算")
        assertTrue(b2.contains("PocketOrca"), "重算后的块必须反映新设定")
    }

    @Test
    fun requestRefreshRecomputesInSameSession() = runBlocking {
        val dir = Files.createTempDirectory("memoport").toFile()
        val (ms, _) = store(dir)
        val port = MemoPort(ms)
        val m = msgs("user" to "我在做什么")
        port.inject(m)
        val b1 = blocks(m).first()

        ms.writeAtomic(MemoNames.SETTING, "## 我是谁\n- 叫达沃\n- 今天刷新过\n")
        port.requestRefresh()
        port.inject(m)
        val b2 = blocks(m)
        assertEquals(1, b2.size, "刷新后仍应只有一个块（旧的必须被替换而非叠加）")
        assertTrue(b1 != b2[0], "requestRefresh 后块必须重算")
    }

    @Test
    fun nullPortIsNoOp() = runBlocking {
        val port = MemoPort(null)
        val m = msgs("user" to "hi")
        val before = m.toString()
        port.inject(m)
        assertEquals(before, m.toString())
        assertEquals("{\"messages\":[]}", port.injectBody("{\"messages\":[]}"))
    }
}
