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
        assertEquals(listOf("artifact", "facts", "msg", "seg"), names) // M2：产物索引表加入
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

    // ---- BC-3 步骤 0：Db 三缺口 ----

    @Test
    fun execReturnsAffectedRowCount() {
        val d = db()
        val ins = "INSERT INTO facts(id,ent,pred,val,ts,created,updated) VALUES(?,?,?,?,0,0,0)"
        assertEquals(1, d.exec(ins, listOf("1", "我", "城市", "杭州")))
        assertEquals(1, d.exec(ins, listOf("2", "我", "国家", "中国")))
        // 旧码 `db().update(...)>0` 判成功的形态
        assertEquals(1, d.exec("UPDATE facts SET val=? WHERE id=? AND deleted=0", listOf("苏州", "1")))
        assertEquals(0, d.exec("UPDATE facts SET val=? WHERE id=? AND deleted=0", listOf("苏州", "nope")))
        assertEquals(1, d.exec("DELETE FROM facts WHERE id=?", listOf("2")))
        assertEquals(0, d.exec("DELETE FROM facts WHERE id=?", listOf("2")))
        d.close()
    }

    @Test
    fun insertReturnsRowIdLikeAndroid() {
        val d = db()
        val cols = listOf("cid", "started_ts", "model", "engine", "ctx", "maxtok", "caps")
        val id1 = d.insert("seg", cols, listOf("c1", 100L, "m", "e", 4096L, 512L, ""))
        val id2 = d.insert("seg", cols, listOf("c1", 200L, "m", "e", 4096L, 512L, ""))
        assertEquals(true, id1 > 0)
        assertEquals(id1 + 1, id2) // AUTOINCREMENT 连号
        // msg 表：旧码 `long id=db.insert("msg",...)` 后 `id>0`
        val mid = d.insert(
            "msg",
            listOf("cid", "role", "content", "ts"),
            listOf("c1", "user", "你好", 100L),
        )
        assertEquals(true, mid > 0)
        assertEquals(mid, d.longOrZero("SELECT id FROM msg WHERE cid='c1' AND content='你好'"))
        d.close()
    }

    @Test
    fun insertIgnoreReturnsMinusOneAndKeepsFirstRow() {
        val d = db()
        val cols = listOf("id", "ent", "pred", "val", "ts", "created", "updated")
        val first = d.insert("facts", cols, listOf("a", "我", "城市", "杭州", 0L, 0L, 0L))
        assertEquals(true, first > 0)
        // 同 (ent,pred) live 冲突：IGNORE → -1，且不覆盖
        val dup = d.insert("facts", cols, listOf("b", "我", "城市", "上海", 0L, 0L, 0L), Conflict.IGNORE)
        assertEquals(-1L, dup)
        assertEquals("杭州", d.stringOrNull("SELECT val FROM facts WHERE id='a'"))
        assertEquals(1L, d.longOrZero("SELECT COUNT(*) FROM facts"))
        // REPLACE：主键/唯一冲突时替换，rowid 换新
        val rep = d.insert("facts", cols, listOf("a", "我", "城市", "北京", 0L, 0L, 0L), Conflict.REPLACE)
        assertEquals(true, rep > 0)
        assertEquals("北京", d.stringOrNull("SELECT val FROM facts WHERE id='a'"))
        assertEquals(1L, d.longOrZero("SELECT COUNT(*) FROM facts"))
        d.close()
    }

    @Test
    fun foreignKeysPragmaIsOn() {
        val d = db()
        assertEquals(1L, d.longOrZero("PRAGMA foreign_keys"))
        d.close()
    }

    @Test
    fun concurrentWritersAreSerialized() {
        val d = db()
        val threads = 8
        val per = 25
        val errs = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        val ts = (0 until threads).map { t ->
            Thread {
                try {
                    repeat(per) { i ->
                        d.insert(
                            "msg",
                            listOf("cid", "role", "content", "ts"),
                            listOf("c$t", "user", "m$t-$i", (t * 1000 + i).toLong()),
                        )
                    }
                } catch (e: Throwable) { errs.add(e) }
            }
        }
        // 并发事务也必须串行（JVM 单 Connection 不具备并发能力，靠锁兜住）
        val txThreads = (0 until 4).map { t ->
            Thread {
                try {
                    d.tx {
                        d.exec("INSERT INTO seg(cid,started_ts) VALUES(?,?)", listOf("tx$t", 1L))
                        d.exec("UPDATE seg SET model=? WHERE cid=?", listOf("m", "tx$t"))
                    }
                } catch (e: Throwable) { errs.add(e) }
            }
        }
        (ts + txThreads).forEach { it.start() }
        (ts + txThreads).forEach { it.join() }
        assertEquals(emptyList<Throwable>(), errs)
        assertEquals((threads * per).toLong(), d.longOrZero("SELECT COUNT(*) FROM msg"))
        assertEquals(4L, d.longOrZero("SELECT COUNT(*) FROM seg"))
        d.close()
    }
}
