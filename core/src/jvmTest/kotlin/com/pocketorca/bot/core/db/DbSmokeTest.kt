package com.pocketorca.bot.core.db

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * BC-0 基建烟囱：证明 SQL 端口 + 真 SQLite（JVM 驱动）跑得通，
 * 且 facts 的部分唯一索引行为与 LLM 侧一致（pending=0 才唯一）。
 */
class DbSmokeTest {

    private fun db() = createJvmDb()

    @Test
    fun ddlCreatesAllTablesAndIsIdempotent() {
        val d = db()
        val names = d.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name") { it.str(0) }
        assertEquals(listOf("facts", "msg", "seg"), names)
        BotDdl.create(d) // 再跑一次不炸
        d.close()
    }

    @Test
    fun insertAndQueryWithTypedArgs() {
        val d = db()
        d.exec(
            "INSERT INTO facts(id,ent,pred,val,ts,created,updated) VALUES(?,?,?,?,?,?,?)",
            listOf("f1", "妈妈", "生日", "三月十二", 100L, 100L, 100L),
        )
        assertEquals("三月十二", d.stringOrNull("SELECT val FROM facts WHERE ent=? AND pred=?", listOf("妈妈", "生日")))
        assertEquals(1L, d.longOrZero("SELECT COUNT(*) FROM facts WHERE deleted=0 AND superseded=0 AND pending=0"))
        assertNull(d.stringOrNull("SELECT val FROM facts WHERE ent=?", listOf("老婆")))
        d.close()
    }

    @Test
    fun partialUniqueIndexAllowsPendingAndSupersededDuplicates() {
        val d = db()
        val ins = "INSERT INTO facts(id,ent,pred,val,ts,created,updated,pending,superseded) VALUES(?,?,?,?,0,0,0,?,?)"
        d.exec(ins, listOf("a", "我", "城市", "杭州", 0L, 0L))
        // 同一 (ent,pred) 且 live → 冲突
        assertFailsWith<Exception> { d.exec(ins, listOf("b", "我", "城市", "上海", 0L, 0L)) }
        // pending=1 可共存
        d.exec(ins, listOf("c", "我", "城市", "上海", 1L, 0L))
        // superseded=1 可共存
        d.exec(ins, listOf("d", "我", "城市", "北京", 0L, 1L))
        assertEquals(3L, d.longOrZero("SELECT COUNT(*) FROM facts"))
        d.close()
    }

    @Test
    fun transactionRollsBackOnThrow() {
        val d = db()
        runCatching {
            d.tx {
                d.exec("INSERT INTO facts(id,ent,pred,val,ts,created,updated) VALUES('x','a','b','c',0,0,0)")
                error("boom")
            }
        }
        assertEquals(0L, d.longOrZero("SELECT COUNT(*) FROM facts"))
        d.close()
    }

    @Test
    fun dynamicWhereMatchesLegacyPattern() {
        val d = db()
        d.exec("INSERT INTO facts(id,ent,pred,val,ts,created,updated) VALUES('1','妈妈','生日','三月十二',0,0,0)")
        d.exec("INSERT INTO facts(id,ent,pred,val,ts,created,updated) VALUES('2','老婆','生日','五月一日',0,0,0)")
        // 旧 FactStore 用 StringBuilder 拼 WHERE，这里照同一形态拼
        val where = StringBuilder("ent IN (?,?)")
        val args = mutableListOf<Any?>("妈妈", "老婆")
        where.append(" AND pred=?")
        args.add("生日")
        val vals = d.query("SELECT val FROM facts WHERE superseded=0 AND deleted=0 AND pending=0 AND $where", args) { it.str(0) }
        assertEquals(setOf("三月十二", "五月一日"), vals.toSet())
        d.close()
    }
}
