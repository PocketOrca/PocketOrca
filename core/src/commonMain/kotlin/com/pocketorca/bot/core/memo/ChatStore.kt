package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.Conflict
import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import kotlinx.datetime.Clock

/**
 * 聊天记录持久化（旧 `rag/ChatStore.java` 536 行，schema v5）—— 行为等价平移。
 *
 * 只存「能当记忆用的」东西：user / assistant 正文；thinking/工具结果/系统提示不落库。
 *  - msg：id 自增、seg 分段、branch_of/stale 分支、n_tok/n_ms/f_ms 统计脚注；
 *  - seg：每段开始时的模型快照（重启后还原分隔卡）。
 *
 * 偏差（已记 `docs/BC-3c-CHATSTORE.md`）：
 *  - `SQLiteOpenHelper` 生命周期（onCreate/onUpgrade/`backupBeforeUpgrade`）不在本类——
 *    bot 侧库由平台 open 时按 `BotDdl` 建表，bot 首版无旧库要升级，故不做文件级备份；
 *  - `Log.i/Log.w` 观测点不搬；
 *  - `System.currentTimeMillis()` 全部走注入时钟 [now]（生产默认系统钟）。
 *
 * SQL 文本、参数顺序、返回语义（append 幂等 -1、IGNORE 返回 -1）、JSON 字段与插入顺序逐字节照搬。
 */
class ChatStore(
    private val db: Db,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {

    companion object {
        /** 本地 chat 页目前是单会话；cid 预留多会话形态。与 `MemoryWindows.MAIN_CID` 同值。 */
        const val MAIN_CID = "main"

        private const val COLS = "id,role,content,ts,seg,branch_of,stale,n_tok,n_ms,f_ms"

        private fun cid(c: String?): String = if (c.isNullOrEmpty()) MAIN_CID else c
    }

    /** vc223：给一条消息写统计脚注。 */
    fun setStats(id: Long, nTok: Int, nMs: Int, fMs: Int): Boolean {
        if (id <= 0) return false
        return try {
            db.exec(
                "UPDATE msg SET n_tok=?, n_ms=?, f_ms=? WHERE id=?",
                listOf(maxOf(0, nTok), maxOf(0, nMs), maxOf(0, fMs), id),
            ) > 0
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * vc21：同 (cid,role,content) 是否已存在（**不看 ts**）——回填去重用。
     *
     * 由来：旧会话回填用会话里的原始 ts，运行时 [append] 用写入时刻，去重键含 ts 时同一条消息
     * 会落两行（真机 vc20 实测「帮我记住：我的车是黑色途观」两条 ts 差 67s）。
     */
    fun existsMsg(cid: String?, role: String?, content: String?): Boolean {
        if (content == null || content.jtrim().isEmpty()) return false
        return try {
            db.query(
                "SELECT id FROM msg WHERE cid=? AND role=? AND content=? LIMIT 1",
                listOf(cid(cid), role ?: "user", content),
            ) { 1 }.isNotEmpty()
        } catch (t: Throwable) {
            false
        }
    }

    /** 追加一条消息（旧接口，seg 归到最近一段）。 */
    fun append(cid: String?, role: String?, content: String?, ts: Long): Long =
        append(cid, role, content, ts, latestSeg(cid(cid)))

    /** 追加一条消息；同 (cid,role,content,ts) 已存在返回 -1（幂等，防重放）。 */
    fun append(cid: String?, role: String?, content: String?, ts: Long, seg: Long): Long =
        append(cid, role, content, ts, seg, 0L)

    /** vc221：带分支指针的追加（重生成/编辑重发时 branch_of = 被替换消息 id）。 */
    fun append(cid: String?, role: String?, content: String?, ts: Long, seg: Long, branchOf: Long): Long {
        if (content == null || content.jtrim().isEmpty()) return -1
        val c = cid(cid)
        val r = role ?: "user"
        val g = if (seg > 0) seg else latestSeg(c)
        val dup = db.query(
            "SELECT id FROM msg WHERE cid=? AND role=? AND content=? AND ts=? LIMIT 1",
            listOf(c, r, content, ts.toString()),
        ) { 1 }.isNotEmpty()
        if (dup) return -1
        val cols = ArrayList<String>(6)
        val vals = ArrayList<Any?>(6)
        cols.add("cid"); vals.add(c)
        cols.add("role"); vals.add(r)
        cols.add("content"); vals.add(content)
        cols.add("ts"); vals.add(ts)
        cols.add("seg"); vals.add(g)
        if (branchOf > 0) { cols.add("branch_of"); vals.add(branchOf) }
        val id = db.insert("msg", cols, vals)

        // 段行缺失（旧数据/异常）时补一条空快照，保证 UI 有分隔可对。
        if (id > 0 && g > 0 && !segExists(g)) ensureSeg(c, g, "", "", 0, 0, "")
        return id
    }

    /** vc221：改一条消息正文（编辑重发 / 分支覆盖）。返回是否命中。 */
    fun updateContent(id: Long, content: String?): Boolean {
        if (id <= 0 || content == null || content.jtrim().isEmpty()) return false
        return try {
            db.exec("UPDATE msg SET content=? WHERE id=?", listOf(content, id)) > 0
        } catch (t: Throwable) {
            false
        }
    }

    /** vc221：把 seg 内 id > afterId 的消息标记「已过期」。返回条数。 */
    fun markStale(cid: String?, seg: Long, afterId: Long): Int {
        if (afterId <= 0) return 0
        return try {
            db.exec(
                "UPDATE msg SET stale=1 WHERE cid=? AND seg=? AND id>?",
                listOf(cid(cid), seg.toString(), afterId.toString()),
            )
        } catch (t: Throwable) {
            0
        }
    }

    /** vc221：只标记一条消息「已覆盖」。 */
    fun markStaleOne(id: Long): Boolean {
        if (id <= 0) return false
        return try {
            db.exec("UPDATE msg SET stale=1 WHERE id=?", listOf(id)) > 0
        } catch (t: Throwable) {
            false
        }
    }

    /** 全部消息（按 id 升序），供窗口切分。 */
    fun all(): List<MemoryWindows.Turn> =
        db.query("SELECT id,cid,role,content,ts FROM msg ORDER BY id") { c ->
            MemoryWindows.Turn(c.long(0), c.str(1), c.str(2), c.str(3), c.long(4))
        }

    /** 最近 limit 条（升序），供页面回填历史。 */
    fun recent(cid: String?, limit: Int): List<MemoryWindows.Turn> {
        var lim = limit
        if (lim <= 0 || lim > 500) lim = 200
        val c = cid(cid)
        return db.query(
            "SELECT id,cid,role,content,ts FROM (SELECT id,cid,role,content,ts FROM msg" +
                " WHERE cid=? ORDER BY id DESC LIMIT ?) ORDER BY id",
            listOf(c, lim.toString()),
        ) { cur ->
            MemoryWindows.Turn(cur.long(0), cur.str(1), cur.str(2), cur.str(3), cur.long(4))
        }
    }

    /** 页面回填用 JSON：[{role,content,ts}] */
    fun historyJson(cid: String?, limit: Int): String {
        val arr = JArr()
        for (t in recent(cid, limit)) {
            arr.put(JObj().put("role", t.role).put("content", t.content).put("ts", t.ts))
        }
        return arr.toString()
    }

    /** 向上翻页：id < beforeId 的最近 limit 条（升序）。beforeId<=0 = 最新一页。返回 [{id,role,content,ts,seg,...}] */
    fun page(cid: String?, beforeId: Long, limit: Int): String {
        val c = cid(cid)
        val lim = if (limit <= 0) 50 else minOf(limit, 200)
        val before = if (beforeId <= 0) Long.MAX_VALUE else beforeId
        val out = JArr()
        try {
            val rows = db.query(
                "SELECT $COLS FROM msg WHERE cid=? AND id<? " +
                    "ORDER BY id DESC LIMIT $lim",
                listOf(c, before.toString()),
            ) { cur -> row(cur) }
            for (i in rows.indices.reversed()) out.put(rows[i])
        } catch (t: Throwable) {
        }
        return out.toString()
    }

    /** 搜索命中附近的消息窗口（升序）：anchor±before/after。 */
    fun windowAround(cid: String?, anchor: Long, before: Int, after: Int): String {
        val c = cid(cid)
        val out = JArr()
        if (anchor <= 0) return out.toString()
        val lo = anchor - maxOf(0, before)
        val hi = anchor + maxOf(0, after)
        try {
            for (o in db.query(
                "SELECT $COLS FROM msg WHERE cid=? AND id>=? AND id<=? ORDER BY id",
                listOf(c, lo.toString(), hi.toString()),
            ) { cur -> row(cur) }) out.put(o)
        } catch (t: Throwable) {
        }
        return out.toString()
    }

    /** LIKE 全文检索（转义 % _ \），最新在前。 */
    fun search(q: String?, limit: Int): String {
        val out = JArr()
        val kw = q?.jtrim() ?: ""
        if (kw.isEmpty()) return out.toString()
        val lim = if (limit <= 0) 50 else minOf(limit, 200)
        val esc = kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        try {
            for (o in db.query(
                "SELECT $COLS FROM msg WHERE content LIKE ? ESCAPE '\\' " +
                    "ORDER BY id DESC LIMIT $lim",
                listOf("%" + esc + "%"),
            ) { cur -> row(cur) }) out.put(o)
        } catch (t: Throwable) {
        }
        return out.toString()
    }

    /* ---------------- M3：指针检索与邻域原文（新 API，不动旧 JSON 形态） ---------------- */

    /** 检索命中（带 id/cid，供 chat/<cid>#<id> 指针与 read_chat 回读）。 */
    class MsgHit {
        var id: Long = 0L
        var cid: String = ""
        var role: String = ""
        var content: String = ""
        var ts: Long = 0L
    }

    /** LIKE 检索（同 [search] 语义，最新在前），返回带 cid 的命中列表。 */
    fun searchHits(q: String?, limit: Int): List<MsgHit> {
        val kw = q?.jtrim() ?: ""
        if (kw.isEmpty()) return emptyList()
        val lim = if (limit <= 0) 50 else minOf(limit, 200)
        val esc = kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return try {
            db.query(
                "SELECT id,cid,role,content,ts FROM msg WHERE content LIKE ? ESCAPE '\\' " +
                    "ORDER BY id DESC LIMIT $lim",
                listOf("%" + esc + "%"),
            ) { cur ->
                MsgHit().apply {
                    id = cur.long(0)
                    cid = cur.str(1)
                    role = cur.str(2)
                    content = cur.str(3)
                    ts = cur.long(4)
                }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /** 按 id 取一条消息（不在该会话则 null）。 */
    fun hitById(id: Long, cid: String? = null): MsgHit? = try {
        val c = cid?.trim().orEmpty()
        if (c.isEmpty()) {
            db.query("SELECT id,cid,role,content,ts FROM msg WHERE id=? LIMIT 1", listOf(id)) { cur ->
                MsgHit().apply {
                    this.id = cur.long(0)
                    this.cid = cur.str(1)
                    role = cur.str(2)
                    content = cur.str(3)
                    ts = cur.long(4)
                }
            }.firstOrNull()
        } else {
            db.query(
                "SELECT id,cid,role,content,ts FROM msg WHERE id=? AND cid=? LIMIT 1",
                listOf(id, c),
            ) { cur ->
                MsgHit().apply {
                    this.id = cur.long(0)
                    this.cid = cur.str(1)
                    role = cur.str(2)
                    content = cur.str(3)
                    ts = cur.long(4)
                }
            }.firstOrNull()
        }
    } catch (t: Throwable) {
        null
    }

    /**
     * 按 id 邻域（升序）：anchor 之前 before 条 + anchor + 之后 after 条。
     * 用「同 cid 内 id 顺序」取邻域（不假设 id 连续——跨会话 id 交错）。
     */
    fun neighborhood(cid: String?, anchorId: Long, before: Int, after: Int): List<MemoryWindows.Turn> {
        val c = cid(cid)
        val out = ArrayList<MemoryWindows.Turn>()
        try {
            val head = db.query(
                "SELECT id,cid,role,content,ts FROM msg WHERE cid=? AND id<=? ORDER BY id DESC LIMIT ?",
                listOf(c, anchorId.toString(), (maxOf(0, before) + 1).toString()),
            ) { cur -> MemoryWindows.Turn(cur.long(0), cur.str(1), cur.str(2), cur.str(3), cur.long(4)) }
            for (i in head.indices.reversed()) out.add(head[i])
            if (after > 0) {
                val tail = db.query(
                    "SELECT id,cid,role,content,ts FROM msg WHERE cid=? AND id>? ORDER BY id ASC LIMIT ?",
                    listOf(c, anchorId.toString(), after.toString()),
                ) { cur -> MemoryWindows.Turn(cur.long(0), cur.str(1), cur.str(2), cur.str(3), cur.long(4)) }
                out.addAll(tail)
            }
        } catch (t: Throwable) {
        }
        return out
    }
    /** org.json JSONObject：列缺失时兜底 0（旧库列默认 0）。 */
    private fun row(cur: com.pocketorca.bot.core.db.Row): JObj = JObj()
        .put("id", cur.long(0))
        .put("role", cur.str(1))
        .put("content", cur.str(2))
        .put("ts", cur.long(3))
        .put("seg", cur.long(4))
        .put("branch_of", cur.long(5))
        .put("stale", cur.long(6))
        .put("n_tok", cur.long(7))
        .put("n_ms", cur.long(8))
        .put("f_ms", cur.long(9))

    /** 最近一段的 id（没有则 0）。 */
    fun latestSeg(cid: String?): Long {
        val c = cid(cid)
        return try {
            db.query("SELECT COALESCE(MAX(id),0) FROM seg WHERE cid=?", listOf(c)) { it.long(0) }
                .firstOrNull() ?: 0
        } catch (t: Throwable) {
            0
        }
    }

    private fun segExists(id: Long): Boolean = try {
        db.query("SELECT 1 FROM seg WHERE id=?", listOf(id.toString())) { 1 }.isNotEmpty()
    } catch (t: Throwable) {
        true
    }

    private fun ensureSeg(c: String, id: Long, model: String?, engine: String?, ctx: Int, maxtok: Int, caps: String?) {
        try {
            db.insert(
                "seg",
                listOf("id", "cid", "started_ts", "model", "engine", "ctx", "maxtok", "caps"),
                listOf(id, c, now(), model ?: "", engine ?: "", ctx, maxtok, caps ?: ""),
                Conflict.IGNORE,
            )
        } catch (t: Throwable) {
        }
    }

    /** 删掉没有任何消息的空段（开新对话前调用）。 */
    private fun pruneEmptySegs(c: String) {
        try {
            db.exec(
                "DELETE FROM seg WHERE cid=? AND id NOT IN (SELECT DISTINCT seg FROM msg WHERE cid=?)",
                listOf(c, c),
            )
        } catch (t: Throwable) {
        }
    }

    /** 开启新的一段对话，返回 seg id。会顺手清掉没有消息的空段。 */
    fun segStart(cid: String?, infoJson: String?): Long {
        val c = cid(cid)
        pruneEmptySegs(c)
        var o = JObj()
        try {
            if (infoJson != null && infoJson.isNotEmpty()) {
                o = parseJson(infoJson) as JObj
            }
        } catch (t: Throwable) {
        }
        val id = latestSeg(c) + 1
        ensureSeg(
            c, id,
            o.optString("model", ""), o.optString("engine", ""),
            o.optInt("ctx", 0), o.optInt("maxtok", 0), o.optString("caps", ""),
        )
        return id
    }

    /** 每段开始时的模型快照：[{id,ts,model,engine,ctx,maxtok,caps}] 升序。 */
    fun segList(cid: String?): String {
        val c = cid(cid)
        val out = JArr()
        try {
            for (s in db.query(
                "SELECT id,started_ts,model,engine,ctx,maxtok,caps FROM seg WHERE cid=? ORDER BY id",
                listOf(c),
            ) { cur ->
                JObj()
                    .put("id", cur.long(0))
                    .put("ts", cur.long(1))
                    .put("model", nz(cur.strOrNull(2)))
                    .put("engine", nz(cur.strOrNull(3)))
                    .put("ctx", cur.int(4))
                    .put("maxtok", cur.int(5))
                    .put("caps", nz(cur.strOrNull(6)))
            }) out.put(s)
        } catch (t: Throwable) {
        }
        return out.toString()
    }

    fun count(): Long = db.query("SELECT COUNT(*) FROM msg") { it.long(0) }.firstOrNull() ?: 0

    /** 清空聊天历史。 */
    fun clearAll(): Int {
        val n = count().toInt()
        db.exec("DELETE FROM msg")
        try {
            db.exec("DELETE FROM seg")
        } catch (t: Throwable) {
        }
        return n
    }

    private fun nz(s: String?): String = s ?: ""
}
