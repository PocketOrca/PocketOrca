package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.BotDdl
import com.pocketorca.bot.core.db.createJvmDb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P0-1/1b（1214 FIXPLAN §1）：事实身份键——无结构事实走 note 容器。
 * 连续 remember 三条无 pred 的事实，三条都必须活着（旧 uq_facts_live 会让 note 互相吞）。
 */
class MemoryInvariantTest {

    private val NOW = 1_797_000_000_000L

    @Test
    fun threeDifferentUnstructuredFactsAllSurvive() {
        val db = createJvmDb()
        val fs = FactStore(db, null) { NOW }
        val a = fs.put("我", "", "车是黑色途观", "车是黑色途观", "note", "tool", "", 0.8, 0L, NOW)
        val b = fs.put("我", "", "我对花生过敏", "我对花生过敏", "note", "tool", "", 0.8, 0L, NOW)
        val c = fs.put("我", "", "生日3月5日", "生日3月5日", "note", "tool", "", 0.8, 0L, NOW)
        assertTrue(a.isNotEmpty() && b.isNotEmpty() && c.isNotEmpty(), "三条都必须写成功：$a/$b/$c")
        assertEquals(3, fs.noteRows(10).size, "三条 note 全部 active，互不 superseded")
        // 三条注入行互不相同
        val lines = fs.noteRows(10).map { FactLogic.line(it) }.toSet()
        assertEquals(3, lines.size)
    }

    @Test
    fun structuredAndNoteKindsCoexist() {
        val db = createJvmDb()
        val fs = FactStore(db, null) { NOW }
        fs.put("我", "车", "黑色途观", "我的车是黑色途观", "fact", "tool", "", 0.8, 0L, NOW)
        fs.put("我", "", "车是黑色途观", "车是黑色途观", "note", "tool", "", 0.8, 0L, NOW)
        assertEquals(1, fs.activeRows().count { it.kind == "fact" })
        assertEquals(1, fs.noteRows(10).size)
    }
}

/** P0-1b：两条不同内容 note 都落库且 active；相同内容第二次不新增行、返回同 id。 */
class NoteKindDedupTest {

    private val NOW = 1_797_000_000_000L

    @Test
    fun differentNotesBothActiveSameNoteReturnsSameId() {
        val db = createJvmDb()
        val fs = FactStore(db, null) { NOW }
        val a = fs.put("我", "", "车是黑色途观", "", "note", "tool", "", 0.8, 0L, NOW)
        val b = fs.put("我", "", "我对花生过敏", "", "note", "tool", "", 0.8, 0L, NOW)
        assertTrue(a.isNotEmpty() && b.isNotEmpty() && a != b)
        val again = fs.put("我", "", "车是黑色途观", "", "note", "tool", "", 0.8, 0L, NOW)
        assertEquals(a, again, "相同内容第二次必须返回旧 id（去重，不许报失败）")
        assertEquals(2, fs.noteRows(10).size)
    }
}

/** P0-1b：DDL v2 门禁——MIGRATIONS 九条仍与 LLM 侧逐字节一致（对拍只到 v1）；V2 分流语句钉住。 */
class DdlV2ConstantTest {

    @Test
    fun migrationsStillMatchLegacyAndV2IsPinned() {
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest(BotDdl.MIGRATIONS.joinToString("\n").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals("142268e98ac02b5189f91ed01713b82b", md5, "MIGRATIONS 不得改（对拍基线）")
        assertEquals(3L, BotDdl.VERSION)
        assertEquals(4, BotDdl.V2.size)
        assertTrue(BotDdl.V2[1].contains("kind<>'note'"), "事实索引排除 note")
        assertTrue(BotDdl.V2[2].contains("ON facts(val)"), "note 索引按 val")
    }

    @Test
    fun migrateIsIdempotent() {
        val db = createJvmDb() // 新库直接 v2：create 后 migrate 必须 0
        assertEquals(0, BotDdl.migrate(db))
        assertTrue(!BotDdl.needsMigrate(db))
    }
}
