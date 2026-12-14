package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.pocketorca.bot.core.port.MemoNames
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P0-2（1214 FIXPLAN §2）：注入冻结改按 cid 分管的语义钉子。
 * 会话 A 冻结的块不得泄漏进会话 B；切换会话（dropFrozen）后按新查询重算。
 */
class SessionFreezeTest {

    private val now = 1_780_000_000_000L

    private fun store(dir: File): MemoStore {
        val ms = MemoStore(FileMemoFiles(File(dir, "memo")), MapFlagStore(), createJvmDb()) { now }
        ms.writeAtomic(MemoNames.SETTING, "## 我是谁\n- 叫达沃\n")
        return ms
    }

    private fun msgs(q: String): JArr {
        val a = JArr()
        a.put(JObj().put("role", "system").put("content", "你是助手。"))
        a.put(JObj().put("role", "user").put("content", q))
        return a
    }

    private fun blockText(a: JArr): String? {
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val c = o.optString("content", "")
            if (c.startsWith("<memo")) return c
        }
        return null
    }

    @Test
    fun frozenBlockIsScopedByCid() = runBlocking {
        val dir = Files.createTempDirectory("sfz").toFile()
        try {
            val ms = store(dir)
            ms.facts().put("我", "车", "黑色途观", "我的车是黑色途观", "fact", "user", "", 1.0, 0L, now)
            ms.facts().put("我", "生日", "3月5日", "我生日3月5日", "fact", "user", "", 1.0, 0L, now)
            val port = MemoPort(ms)

            // 会话 A 问「车」→ 冻结块含车
            val a = msgs("车")
            port.inject(a, "conv_A")
            val bA = blockText(a)
            assertTrue(bA?.contains("黑色途观") == true, "A 块应含车：$bA")

            // 会话 B 问「生日」→ 冻结块按 B 自己的查询重算：含生日的命中行。
            // 注意：「车」trust=1.0 属常驻事实，按设计进 [常驻] 段（P0-2 治冻结缓存跨会话复用，不治常驻注入）。
            val b = msgs("生日")
            port.inject(b, "conv_B")
            val bB = blockText(b)
            assertTrue(bB?.contains("3月5日") == true, "B 块应含生日命中：$bB")
            assertTrue(bB != bA, "B 必须是按自己查询重算的新块，不是复用 A 的冻结")

            // A 回来再问（同 cid）→ 冻结不变（块字节与首次一致）
            val a2 = msgs("车")
            port.inject(a2, "conv_A")
            assertEquals(bA, blockText(a2), "同 cid 重复注入必须沿用冻结块")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dropFrozenThenBumpSessionRecomputesForThatCid() = runBlocking {
        val dir = Files.createTempDirectory("sfz2").toFile()
        try {
            val ms = store(dir)
            ms.facts().put("我", "车", "黑色途观", "我的车是黑色途观", "fact", "user", "", 1.0, 0L, now)
            val port = MemoPort(ms)
            val m1 = msgs("车")
            port.inject(m1, "conv_A")
            val b1 = blockText(m1)
            assertTrue(b1?.contains("黑色途观") == true)

            // 新会话：清该 cid 冻结 + bumpSession（AgentChatService.newSession 的两步）
            port.dropFrozen("conv_A")
            ms.bumpSession()
            ms.facts().put("我", "城市", "杭州", "我下周去杭州", "fact", "user", "", 1.0, 0L, now)
            val m2 = msgs("城市")
            port.inject(m2, "conv_A")
            val b2 = blockText(m2)
            assertTrue(b2?.contains("杭州") == true, "dropFrozen 后必须重算：$b2")
            assertTrue(b2 != b1, "新会话后块必须变化")
        } finally {
            dir.deleteRecursively()
        }
    }
}
