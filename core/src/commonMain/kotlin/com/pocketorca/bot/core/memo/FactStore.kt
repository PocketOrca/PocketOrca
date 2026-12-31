package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.Conflict
import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.port.MemoNames
import kotlinx.datetime.Clock

/**
 * 事实层（旧 `memo/FactStore.java` 769 行，vc231→vc242）—— 行为等价平移。
 *
 * 写入语义（顺序不能反）：
 *  - 同 (ent,pred) 已有 active 行：值相同只刷 updated/trust；值不同 → 先 UPDATE 旧行 superseded=1，
 *    再 INSERT 新行（反序必撞 uq_facts_live）。
 *  - 导入冲突（src=import）：新行 pending=1（不注入），旧行保持 active，两行共存，等用户裁决。
 *  - 删除 = 墓碑（deleted=1 + deleted_at），随导出走，防导入复活。
 *
 * 双写：每次写库后把 active + note 行渲染回 记忆.md（原子写见 MemoStore）。
 *
 * 偏差（已记账）：旧实现的 `Log.i/Log.w` 观测点不搬（无日志端口；`lastError` 仍保留）；
 * SQL 文本、参数顺序、事务边界、JSON 字段与插入顺序逐字节照搬。
 */
class FactStore(
    private val db: Db,
    private val files: MemoSink?,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {

    /** 只有「把 记忆.md 写回去」需要文件层，故用最小接口（MemoStore 实现它）。 */
    interface MemoSink {
        fun writeAtomic(name: String, content: String): Boolean
    }

    private var lastError: String = ""

    /** P1-3(1214)：任何成功写库后回调（MemoStore 注入自己以刷 writeStamp，防注入缓存不失效）。 */
    var onWritten: (() -> Unit)? = null

    fun lastError(): String = lastError

    /* ---------------- 写入 ---------------- */

    /**
     * 写一条事实。alias = 用户原话，ts = 事实所指时间（0=未知）。返回写入的 fact id（失败 ""）。
     */
    fun put(
        entRaw: String?,
        predRaw: String?,
        valRaw: String?,
        alias: String?,
        kind: String?,
        src: String?,
        srcRef: String?,
        trust: Double,
        ts: Long,
        nowMs: Long,
        until: Long = 0L,
    ): String {
        val ent = Norm.entity(entRaw)
        val pred = Norm.predicate(predRaw)
        val value = Norm.text(valRaw)
        // P0-1/1b：note 是无结构事实容器，ent/pred 恒空串，查重按 val（撞 uq_facts_note）
        if ((kind ?: "") == "note") {
            if (value.isEmpty()) {
                lastError = "值为空"
                return ""
            }
            val n = if (nowMs > 0) nowMs else now()
            val old = noteRow(value)
            if (old != null) {
                touch(old.id, trust, n)
                onWritten?.invoke()
                return old.id
            }
            val id = FactLogic.uuidV7(n, n * 31 + 7, value.hashCode().toLong() * 131 + 17)
            try {
                db.tx {
                    val rid = db.insert(
                        "facts",
                        listOf(
                            "id", "ent", "pred", "val", "ts", "alias", "kind", "tags", "src", "src_ref",
                            "trust", "superseded", "pending", "conflict_of", "created", "updated", "until",
                        ),
                        listOf(
                            id, "", "", value, ts, alias ?: "", "note", "",
                            if (src == null || src.isEmpty()) "user" else src,
                            srcRef ?: "",
                            trust, 0L, 0L, "", n, n, until,
                        ),
                        Conflict.IGNORE,
                    )
                    if (rid < 0) lastError = ""
                }
            } catch (t: Throwable) {
                lastError = "写入失败: " + msg(t)
                return ""
            }
            // IGNORE 命中（并发同内容已插入）→ 返回已有行 id，不许报失败
            val real = noteRow(value) ?: return id
            touch(real.id, trust, n)
            syncMd()
            onWritten?.invoke()
            return real.id
        }
        // M1(1215)：episode＝情景层——带时间戳、追加后不可改：纯 INSERT，永不 supersede，
        // ent/pred 恒空串（不占 (ent,pred) 唯一键），去重键 (ts,val) 撞 uq_facts_episode。
        if ((kind ?: "") == "episode") {
            if (value.isEmpty()) {
                lastError = "值为空"
                return ""
            }
            val n = if (nowMs > 0) nowMs else now()
            val ets = if (ts > 0) ts else n
            val old = episodeRow(ets, value)
            if (old != null) {
                touch(old.id, trust, n)
                onWritten?.invoke()
                return old.id
            }
            val id = FactLogic.uuidV7(n, n * 31 + 11, value.hashCode().toLong() * 131 + ets)
            try {
                db.tx {
                    db.insert(
                        "facts",
                        listOf(
                            "id", "ent", "pred", "val", "ts", "alias", "kind", "tags", "src", "src_ref",
                            "trust", "superseded", "pending", "conflict_of", "created", "updated",
                        ),
                        listOf(
                            id, "", "", value, ets, alias ?: "", "episode", "",
                            if (src == null || src.isEmpty()) "user" else src,
                            srcRef ?: "",
                            trust, 0L, 0L, "", n, n,
                        ),
                        Conflict.IGNORE,
                    )
                }
            } catch (t: Throwable) {
                lastError = "写入失败: " + msg(t)
                return ""
            }
            val real = episodeRow(ets, value) ?: return id
            touch(real.id, trust, n)
            onWritten?.invoke()
            return real.id
        }
        if (ent.isEmpty() || pred.isEmpty() || value.isEmpty()) {
            lastError = "实体/谓词/值为空"
            return ""
        }
        val old = active(ent, pred)
        val how = if (old == null) "insert" else FactLogic.decide(old.value, value, src)
        val n = if (nowMs > 0) nowMs else now()
        if ("same" == how) {
            touch(old!!.id, trust, n)
            onWritten?.invoke()
            return old!!.id
        }
        val conflict = "conflict" == how
        val id = FactLogic.uuidV7(n, n * 31 + ent.hashCode(), value.hashCode().toLong() * 131 + pred.hashCode())
        try {
            db.tx {
                if (old != null && !conflict) {
                    // 顺序铁律：先让旧行失效，再插新行
                    db.exec("UPDATE facts SET superseded=1, updated=? WHERE id=?", listOf(n, old.id))
                }
                db.insert(
                    "facts",
                    listOf(
                        "id", "ent", "pred", "val", "ts", "alias", "kind", "tags", "src", "src_ref",
                        "trust", "superseded", "pending", "conflict_of", "created", "updated",
                    ),
                    listOf(
                        id, ent, pred, value, ts,
                        alias ?: "",
                        if (kind == null || kind.isEmpty()) "fact" else kind,
                        "",
                        if (src == null || src.isEmpty()) "user" else src,
                        srcRef ?: "",
                        trust, 0L, if (conflict) 1L else 0L,
                        old?.id ?: "",
                        n, n,
                    ),
                    Conflict.NONE,
                )
            }
        } catch (t: Throwable) {
            lastError = "写入失败: " + msg(t)
            return ""
        }
        syncMd() // 双写：记忆.md 永远与库一致
        onWritten?.invoke()
        return id
    }

    /** 同键同值：只刷 trust/updated（不改 created，不动 superseded）。 */
    private fun touch(id: String, trust: Double, n: Long) {
        try {
            if (trust > 0) {
                db.exec("UPDATE facts SET updated=?, trust=? WHERE id=?", listOf(n, maxOf(trust, 0.5), id))
            } else {
                db.exec("UPDATE facts SET updated=? WHERE id=?", listOf(n, id))
            }
        } catch (t: Throwable) {
            lastError = "更新失败: " + msg(t)
        }
    }

    /** 墓碑（用户删除）：deleted=1 + deleted_at，随包导出防复活。 */
    fun tombstone(id: String?): Boolean {
        if (id == null || id.isEmpty()) return false
        return try {
            val ok = db.exec(
                "UPDATE facts SET deleted=1, deleted_at=? WHERE id=? AND deleted=0",
                listOf(now(), id),
            ) > 0
            if (ok) syncMd()
            ok
        } catch (t: Throwable) {
            lastError = "删除失败: " + msg(t)
            false
        }
    }

    /** vc61：把一条 active 行标 superseded（近义键多轨行随新值一起退场）。 */
    fun supersedeById(id: String?, nowMs: Long): Boolean {
        if (id.isNullOrEmpty()) return false
        val n = if (nowMs > 0) nowMs else now()
        return try {
            db.exec("UPDATE facts SET superseded=1, updated=? WHERE id=? AND superseded=0", listOf(n, id)) > 0
        } catch (t: Throwable) {
            lastError = "覆盖失败: " + msg(t)
            false
        }
    }

    /** memo.purge 开时清 N 天前的墓碑（硬删）。 */
    fun purge(days: Int): Int {
        val cut = now() - (if (days <= 0) 7 else days) * 24L * 3600 * 1000
        return try {
            db.exec("DELETE FROM facts WHERE deleted=1 AND deleted_at>0 AND deleted_at<?", listOf(cut))
        } catch (t: Throwable) {
            lastError = "清理失败: " + msg(t)
            0
        }
    }

    /* ---------------- 查询 ---------------- */

    /** 同键 active 行（不存在返回 null）。 */
    fun active(ent: String, pred: String): FactLogic.Row? = try {
        db.query(
            "SELECT $COLS FROM facts WHERE ent=? AND pred=? AND superseded=0" +
                " AND deleted=0 AND pending=0 LIMIT 1",
            listOf(ent, pred),
        ) { row(it) }.firstOrNull()
    } catch (t: Throwable) {
        lastError = "查询失败: " + msg(t)
        null
    }

    fun byId(id: String?): FactLogic.Row? = try {
        db.query("SELECT $COLS FROM facts WHERE id=? LIMIT 1", listOf(id)) { row(it) }.firstOrNull()
    } catch (t: Throwable) {
        null
    }

    /** P0-1/1b：active note 行，按 updated DESC。 */
    fun noteRows(max: Int): List<FactLogic.Row> = try {
        val lim = if (max <= 0) 4 else max
        query(
            "SELECT $COLS FROM facts WHERE kind='note' AND superseded=0 AND deleted=0 AND pending=0" +
                " ORDER BY updated DESC, id DESC LIMIT $lim",
            emptyList(),
        )
    } catch (t: Throwable) {
        lastError = "备忘行查询失败: " + msg(t)
        emptyList()
    }

    /** v0.1.1 #1：到期便签行（kind='note' 且 0<until<=今天末），按 until 升序（最先到期的在前）。 */
    fun dueNotes(max: Int, nowMs: Long = 0L): List<FactLogic.Row> = try {
        val now = if (nowMs > 0) nowMs else now()
        // vc90：口径=「到期含今天」——until<=今天末（次日零点）。untilMs 把「所指日结束」
        // 编码为次日零点，故今天到期的便签 until=今天末；按 until<=now 会在白天漏掉当天到期。
        val tz = kotlinx.datetime.TimeZone.currentSystemDefault()
        val dayEnd = Norm.isoToMs(Norm.msToIso(now, tz), tz) + 86_400_000L
        val lim = if (max <= 0) 8 else max
        query(
            "SELECT $COLS FROM facts WHERE kind='note' AND superseded=0 AND deleted=0 AND pending=0" +
                " AND until>0 AND until<=$dayEnd ORDER BY until ASC, id DESC LIMIT $lim",
            emptyList(),
        )
    } catch (t: Throwable) {
        lastError = "到期便签查询失败: " + msg(t)
        emptyList()
    }

    /** M1：active 情景行（注入用），按 ts DESC（无 ts 回退 updated）。 */
    fun episodeRows(max: Int): List<FactLogic.Row> = try {
        val lim = if (max <= 0) 4 else max
        query(
            "SELECT $COLS FROM facts WHERE kind='episode' AND superseded=0 AND deleted=0 AND pending=0" +
                " ORDER BY CASE WHEN ts>0 THEN ts ELSE updated END DESC, id DESC LIMIT $lim",
            emptyList(),
        )
    } catch (t: Throwable) {
        lastError = "情景行查询失败: " + msg(t)
        emptyList()
    }

    /** 全部 active（注入候选 + 渲染用），按 created 升序。 */
    fun activeRows(): List<FactLogic.Row> = query(
        "SELECT $COLS FROM facts WHERE superseded=0 AND deleted=0 AND pending=0" +
            " ORDER BY created, id",
        emptyList(),
    )

    /** 当前注入候选行（渲染用）。 */
    fun activeLines(): List<String> = activeRows().map { FactLogic.line(it) }

    /**
     * 常驻事实候选（不依赖查询）：候选 active 且 trust>=0.6 按 updated 倒序前 100，
     * 内存打分（FactLogic.residentScore）插入排序取前 lim。失败返回空表并记 lastError，不抛。
     */
    fun resident(nowMs: Long, max: Int): List<FactLogic.Row> {
        val lim = if (max <= 0) 6 else minOf(max, 20)
        return try {
            val cands = query(
                "SELECT $COLS FROM facts WHERE superseded=0 AND deleted=0 AND pending=0" +
                    " AND trust>=0.6 AND kind<>'note' AND kind<>'episode' ORDER BY updated DESC, id DESC LIMIT 100",
                emptyList(),
            )
            if (cands.isEmpty()) return cands
            val out = ArrayList(cands)
            // 插入排序（行数 ≤100，稳定）
            for (i in 1 until out.size) {
                val key = out[i]
                val ks = FactLogic.residentScore(key.trust, key.hits, key.updated, key.created, nowMs)
                var j = i - 1
                while (j >= 0 && FactLogic.residentScore(
                        out[j].trust, out[j].hits, out[j].updated, out[j].created, nowMs,
                    ) < ks
                ) {
                    out[j + 1] = out[j]
                    j--
                }
                out[j + 1] = key
            }
            while (out.size > lim) out.removeAt(out.size - 1)
            out
        } catch (t: Throwable) {
            lastError = "常驻查询失败: " + msg(t)
            ArrayList()
        }
    }

    /* ---------------- vc242（生命周期）：命中反馈 + 衰减 + 恢复 ---------------- */

    /** 召回命中反馈：hits+1、last_hit=now。只对 active 行生效。返回实际更新行数。 */
    fun markHits(ids: List<String>?, nowMs: Long): Int {
        if (ids == null || ids.isEmpty()) return 0
        var n = 0
        try {
            for (id in ids) {
                if (id == null || id.isEmpty()) continue
                db.exec(
                    "UPDATE facts SET hits=hits+1, last_hit=?" +
                        " WHERE id=? AND superseded=0 AND deleted=0 AND pending=0",
                    listOf(nowMs, id),
                )
                n++
            }
        } catch (t: Throwable) {
            lastError = "命中反馈失败: " + msg(t)
        }
        return n
    }

    /** 自动衰减归档（判据 FactLogic.decayDue）。返回本次归档条数。 */
    fun decay(nowMs: Long): Int = try {
        val cands = query(
            "SELECT $COLS FROM facts WHERE superseded=0 AND deleted=0 AND pending=0" +
                " AND trust<=0.65 AND hits=0 AND updated>0 AND updated<=?" +
                " ORDER BY updated ASC LIMIT 200",
            listOf(nowMs - 60L * 86400000L),
        )
        var n = 0
        for (r in cands) {
            if (!FactLogic.decayDue(r.trust, r.hits, r.updated, nowMs)) continue
            n += if (db.exec(
                    "UPDATE facts SET superseded=1, updated=? WHERE id=? AND superseded=0",
                    listOf(nowMs, r.id),
                ) > 0
            ) 1 else 0
        }
        n
    } catch (t: Throwable) {
        lastError = "衰减归档失败: " + msg(t)
        0
    }

    /**
     * 从归档恢复：取该 (ent,pred) 最新一条 superseded 行（未删除），按原值 put 重写。
     * trust 提到 max(原值, 0.85)。返回新 fact id（失败 ""）。
     */
    fun restore(entRaw: String?, predRaw: String?, nowMs: Long): String {
        val ent = Norm.entity(entRaw)
        val pred = Norm.predicate(predRaw)
        if (ent.isEmpty() || pred.isEmpty()) {
            lastError = "恢复失败: 实体/谓词为空"
            return ""
        }
        return try {
            val old = db.query(
                "SELECT $COLS FROM facts WHERE ent=? AND pred=?" +
                    " AND superseded=1 AND deleted=0 AND pending=0 ORDER BY updated DESC, id DESC LIMIT 1",
                listOf(ent, pred),
            ) { row(it) }.firstOrNull()
            if (old == null) {
                lastError = "恢复失败: 归档中无可恢复行"
                return ""
            }
            val n = if (nowMs > 0) nowMs else now()
            put(
                ent, pred, old.value, old.alias, old.kind,
                if (old.src.isEmpty()) "user" else old.src,
                "restore:" + old.id, maxOf(old.trust, 0.85), old.ts, n,
            )
        } catch (t: Throwable) {
            lastError = "恢复失败: " + msg(t)
            ""
        }
    }

    /** 当天（本地零点起）有更新的 active 行——today 派生视图数据源。 */
    fun updatedSince(startMs: Long): List<FactLogic.Row> = try {
        query(
            "SELECT $COLS FROM facts WHERE superseded=0 AND deleted=0 AND pending=0" +
                " AND updated>=? ORDER BY updated DESC, id DESC LIMIT 100",
            listOf(startMs),
        )
    } catch (t: Throwable) {
        lastError = "today 查询失败: " + msg(t)
        ArrayList()
    }

    /** 被新值取代的历史行（deleted 不收）——archival 派生视图数据源。 */
    fun supersededRows(max: Int): List<FactLogic.Row> {
        val lim = if (max <= 0) 100 else minOf(max, 500)
        return try {
            query(
                "SELECT $COLS FROM facts WHERE superseded=1 AND deleted=0" +
                    " ORDER BY updated DESC, id DESC LIMIT $lim",
                emptyList(),
            )
        } catch (t: Throwable) {
            lastError = "archival 查询失败: " + msg(t)
            ArrayList()
        }
    }

    /** L2 多路 LIKE。 */
    fun like(q: String?, limit: Int): List<FactLogic.Row> {
        val kw = Norm.text(q)
        if (kw.isEmpty()) return ArrayList()
        val esc = kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val w = "%$esc%"
        val lim = if (limit <= 0) 8 else minOf(limit, 50)
        return query(
            "SELECT $COLS FROM facts WHERE superseded=0 AND deleted=0 AND pending=0" +
                " AND (ent LIKE ? ESCAPE '\\' OR pred LIKE ? ESCAPE '\\' OR val LIKE ? ESCAPE '\\'" +
                " OR alias LIKE ? ESCAPE '\\') ORDER BY trust DESC, updated DESC LIMIT $lim",
            listOf(w, w, w, w),
        )
    }

    /* ---------------- vc233（WP2）：召回管线 ---------------- */

    /** L1–L4 召回主入口。exact=true 精确命中 → [确]，false 兜底 → [可能]。 */
    fun search(query: String?, nowMs: Long, limit: Int): List<Recall.Hit> {
        val q = Recall.parse(query, nowMs)
        if (q.isEmpty()) return ArrayList()
        var hits = Recall.rank(coarse(q.terms), q, nowMs, limit)
        if (hits.isEmpty()) hits = Recall.fallback(activeRows(), nowMs, 2)
        return hits
    }

    /** L5 留口：工具二次检索（≤3 条）。 */
    fun searchTool(query: String?, nowMs: Long): List<Recall.Hit> = search(query, nowMs, 3)

    /** 粗糙候选：任一词块命中 ent/pred/val/alias/tags 五路之一即入选，上限 200 行。 */
    private fun coarse(terms: List<String>?): List<FactLogic.Row> {
        if (terms == null || terms.isEmpty()) return ArrayList()
        val where = StringBuilder()
        val args = ArrayList<Any?>()
        for (t in terms) {
            if (t == null || t.isEmpty()) continue
            val esc = t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            val w = "%$esc%"
            if (where.isNotEmpty()) where.append(" OR ")
            where.append("(ent LIKE ? ESCAPE '\\' OR pred LIKE ? ESCAPE '\\' OR val LIKE ? ESCAPE '\\'")
                .append(" OR alias LIKE ? ESCAPE '\\' OR tags LIKE ? ESCAPE '\\')")
            for (k in 0 until 5) args.add(w)
        }
        if (where.isEmpty()) return ArrayList()
        return query(
            "SELECT $COLS FROM facts WHERE superseded=0 AND deleted=0 AND pending=0" +
                " AND ($where) LIMIT 200",
            args,
        )
    }

    /** 按 md 文本渲染（只渲染 active + note）。 */
    fun renderMd(): String {
        val rows = query(
        "SELECT $COLS FROM facts WHERE deleted=0 AND superseded=0 AND pending=0" +
            " AND kind<>'episode'" +
            " ORDER BY created, id",
        emptyList(),
        )
        return FactLogic.render(rows)
    }

    fun stats(): JObj {
        val o = JObj()
        try {
            o.put("active", count("deleted=0 AND superseded=0 AND pending=0 AND kind<>'note' AND kind<>'episode'"))
            o.put("superseded", count("superseded=1 AND deleted=0"))
            o.put("pending", count("pending=1 AND deleted=0"))
            o.put("notes", count("deleted=0 AND kind='note'"))
            o.put("deleted", count("deleted=1"))
        } catch (t: Throwable) {
            try {
                o.put("error", msg(t))
            } catch (_: Throwable) {
            }
        }
        return o
    }

    private fun count(where: String): Long = try {
        db.longOrZero("SELECT COUNT(*) FROM facts WHERE $where")
    } catch (t: Throwable) {
        0L
    }

    private fun query(sql: String, args: List<Any?>): List<FactLogic.Row> {
        val out = ArrayList<FactLogic.Row>()
        return try {
            out.addAll(db.query(sql, args) { row(it) })
            out
        } catch (t: Throwable) {
            lastError = "查询失败: " + msg(t)
            out
        }
    }

    /* ---------------- 记忆.md 保存（按行 diff 回写） ---------------- */

    /**
     * 用户编辑 记忆.md 后保存：按行 diff 落库，手改行 trust=1.0、旧值 superseded，
     * 解析失败的行保留原文 kind=note（不注入），绝不静默丢。
     */
    fun saveFromMd(newMd: String?, nowMs: Long): JObj {
        val o = JObj()
        val n = if (nowMs > 0) nowMs else now()
        val current = query(
            "SELECT $COLS FROM facts WHERE deleted=0 AND superseded=0 AND pending=0" +
                " AND kind<>'episode'" +
                " ORDER BY created, id",
            emptyList(),
        )
        val ops = FactLogic.plan(current, newMd, n)
        var inserted = 0
        var replaced = 0
        var deleted = 0
        var notes = 0
        try {
            db.tx {
                for ((i, op) in ops.withIndex()) {
                    when (op.kind) {
                        FactLogic.Op.NOTE -> {
                            var raw = op.entry?.raw?.jtrim() ?: ""
                            if (raw.isEmpty()) continue
                            // P0-1(1214)：note 行现渲染为 `- [备忘] MM-dd 原句`，回存时剥前缀拿原句（否则前缀会滚雪球）
                            raw = raw.replace(Regex("^- \\[备忘\\]\\s*(\\d{2}-\\d{2}\\s+)?"), "")
                            if (raw.isEmpty()) continue
                            if (noteExists(raw)) continue
                            db.insert(
                                "facts", FACT_COLS,
                                baseVals(FactLogic.uuidV7(n, raw.hashCode().toLong(), i.toLong()),
                                    "", "", raw, "note", "user", n),
                                Conflict.IGNORE,
                            )
                            notes++
                        }
                        FactLogic.Op.INSERT -> {
                            db.insert("facts", FACT_COLS, entryVals(op.entry!!, null, n, i), Conflict.NONE)
                            inserted++
                        }
                        FactLogic.Op.REPLACE -> {
                            db.exec("UPDATE facts SET superseded=1, updated=? WHERE id=?", listOf(n, op.old!!.id))
                            db.insert("facts", FACT_COLS, entryVals(op.entry!!, op.old, n, i), Conflict.NONE)
                            replaced++
                        }
                        FactLogic.Op.TOUCH -> {
                            db.exec("UPDATE facts SET updated=?, trust=? WHERE id=?", listOf(n, 1.0, op.old!!.id))
                        }
                        FactLogic.Op.TOMBSTONE -> {
                            db.exec("UPDATE facts SET deleted=1, deleted_at=? WHERE id=?", listOf(n, op.old!!.id))
                            deleted++
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            lastError = "保存失败: " + msg(t)
            try {
                o.put("ok", false)
                o.put("error", msg(t))
            } catch (_: Throwable) {
            }
            return o
        }
        // 规范化回写：保存后文件内容 = 库的渲染结果（手的脏格式一次性清掉）
        val canon = renderMd()
        if (files != null) files.writeAtomic(MemoNames.MEMORY, canon)
        onWritten?.invoke()
        try {
            o.put("ok", true)
            o.put("inserted", inserted)
            o.put("replaced", replaced)
            o.put("deleted", deleted)
            o.put("notes", notes)
            o.put("text", canon)
            o.put("summary", FactLogic.planSummary(ops))
            o.put("error", lastError)
        } catch (_: Throwable) {
        }
        return o
    }

    private fun noteExists(raw: String): Boolean = try {
        db.query(
            "SELECT 1 FROM facts WHERE kind='note' AND deleted=0 AND val=? LIMIT 1",
            listOf(raw),
        ) { 1 }.isNotEmpty()
    } catch (t: Throwable) {
        false
    }

    /** P0-1/1b：按 val 取 active note 行（无则 null）。 */
    private fun noteRow(value: String): FactLogic.Row? = try {
        db.query(
            "SELECT $COLS FROM facts WHERE kind='note' AND deleted=0 AND superseded=0 AND pending=0 AND val=? LIMIT 1",
            listOf(value),
        ) { row(it) }.firstOrNull()
    } catch (t: Throwable) {
        null
    }

    /** M1：按 (ts,val) 取 active episode 行（无则 null）。 */
    private fun episodeRow(ts: Long, value: String): FactLogic.Row? = try {
        db.query(
            "SELECT $COLS FROM facts WHERE kind='episode' AND deleted=0 AND superseded=0 AND pending=0 AND ts=? AND val=? LIMIT 1",
            listOf(ts, value),
        ) { row(it) }.firstOrNull()
    } catch (t: Throwable) {
        null
    }

    private fun baseVals(id: String, ent: String, pred: String, value: String, kind: String, src: String, n: Long): List<Any?> =
        listOf(
            id, ent, pred, value, 0L, "", kind, "", src, "",
            1.0, 0L, 0L, "", n, n,
        )

    private fun entryVals(e: FactLogic.Entry, old: FactLogic.Row?, n: Long, i: Int): List<Any?> {
        var ts = 0L
        if (e.mmdd.length == 5) {
            // MM-dd 用当年补全成 ISO（年份取写入当时的年份）
            val iso = Norm.msToIso(n)
            ts = Norm.isoToMs(iso.substring(0, 5) + e.mmdd)
        }
        return listOf(
            FactLogic.uuidV7(n, e.ent.hashCode() * 131L + i, e.value.hashCode().toLong()),
            e.ent, e.pred, e.value, ts,
            e.value,
            FactLogic.kindOf(e.cat),
            "",
            if (e.src.isEmpty()) "user" else e.src,
            "",
            1.0, 0L, 0L,
            old?.id ?: "",
            n, n,
        )
    }

    /** 写库后同步渲染 记忆.md（双写，关闭开关后可立即回退 md 行为）。 */
    fun syncMd(): Boolean {
        if (files == null) return false
        return files.writeAtomic(MemoNames.MEMORY, renderMd())
    }

    /**
     * 清空事实层（记忆页「清空」按钮）：删除 facts 全表并同步 记忆.md 为空。
     * 返回删除的行数；异常记 lastError 并返回 0。
     */
    fun clearAll(): Int {
        val before = try {
            db.longOrZero("SELECT COUNT(*) FROM facts").toInt()
        } catch (t: Throwable) {
            0
        }
        return try {
            db.exec("DELETE FROM facts")
            lastError = ""
            syncMd()
            before
        } catch (t: Throwable) {
            lastError = "清空事实层失败：" + msg(t)
            0
        }
    }

    /* ---------------- 迁移（仅 memory.md 条目行） ---------------- */

    /** 同 (ent,pred,val) 是否已有待裁决行（迁移幂等用）。 */
    private fun pendingSame(ent: String, pred: String, value: String): Boolean = try {
        db.query(
            "SELECT 1 FROM facts WHERE pending=1 AND deleted=0 AND ent=? AND pred=? AND val=? LIMIT 1",
            listOf(ent, pred, value),
        ) { 1 }.isNotEmpty()
    } catch (t: Throwable) {
        false
    }

    /** 清理重复的待裁决行（同 ent/pred/val 只留最新一条）。返回本次删掉的条数。 */
    fun dedupePending(): Int {
        val before = try {
            db.longOrZero("SELECT COUNT(*) FROM facts WHERE pending=1").toInt()
        } catch (t: Throwable) {
            0
        }
        if (before <= 0) return 0
        try {
            // id 是 UUIDv7（按时间递增），MAX(id) = 最新一条
            db.exec(
                "DELETE FROM facts WHERE pending=1 AND id NOT IN " +
                    "(SELECT MAX(id) FROM facts WHERE pending=1 GROUP BY ent,pred,val)",
            )
        } catch (t: Throwable) {
            return 0
        }
        val after = try {
            db.longOrZero("SELECT COUNT(*) FROM facts WHERE pending=1").toInt()
        } catch (t: Throwable) {
            0
        }
        return before - after
    }

    fun migrateLegacy(legacyMd: String?, nowMs: Long): JObj {
        val o = JObj()
        val n = if (nowMs > 0) nowMs else now()
        val lines = MemoLogic.entryLines(legacyMd)
        var inserted = 0
        var same = 0
        var replaced = 0
        var failed = 0
        for (l in lines) {
            val body = MemoLogic.bodyOf(l)
            if (body.isEmpty()) {
                failed++
                continue
            }
            val cat = FactLogic.catOfLine(l)
            // 优先按行格式取字段；解析失败才回退猜实体/谓词
            val f = InjectLogic.fieldsFromLine(l, body)
            val ent = f[0]
            val pred = f[1]
            val value = f[2]
            val old = active(ent, pred)
            if (old != null && Norm.text(old.value) == Norm.text(value)) {
                same++
                continue
            }
            // 迁移必须幂等：已有同 (ent,pred,val) 的 pending 就不再插
            if (old != null && pendingSame(ent, pred, value)) {
                same++
                continue
            }
            val id = put(ent, pred, value, body, FactLogic.kindOf(cat), "import", "import:memory.md", 0.9, 0, n)
            if (id.isEmpty()) {
                failed++
                continue
            }
            if (old == null) inserted++ else replaced++
        }
        try {
            o.put("ok", true)
            o.put("lines", lines.size)
            o.put("inserted", inserted)
            o.put("same", same)
            o.put("replaced", replaced)
            o.put("failed", failed)
            if (files != null) files.writeAtomic(MemoNames.FLAG_MIGRATED, n.toString())
        } catch (_: Throwable) {
        }
        return o
    }

    /**
     * 修「整行正文当 val」的旧行：只对可按行格式解析、且 active 行 val 恰好等于整行正文的行，
     * 就地改 val 并把原话留进 alias。不动 trust/created/superseded；幂等。
     */
    fun reparseLegacy(legacyMd: String?, nowMs: Long): JObj {
        val o = JObj()
        var scanned = 0
        var fixed = 0
        try {
            val lines = MemoLogic.entryLines(legacyMd)
            val n = if (nowMs > 0) nowMs else now()
            for (l in lines) {
                val body = MemoLogic.bodyOf(l)
                if (body.isEmpty()) continue
                scanned++
                val e = FactLogic.parse(l)
                if (!e.ok) continue // 非规范行：本来就是「整句当值」，不动
                val ent = Norm.entity(e.ent)
                val pred = Norm.predicate(e.pred)
                val value = Norm.text(e.value)
                if (ent.isEmpty() || pred.isEmpty() || value.isEmpty()) continue
                val old = active(ent, pred) ?: continue
                if (Norm.text(old.value) != Norm.text(body)) continue // 已是规范 val → 跳过
                val n1 = db.exec(
                    "UPDATE facts SET val=?, alias=?, updated=?" +
                        " WHERE id=? AND superseded=0 AND deleted=0 AND pending=0",
                    listOf(value, body, n, old.id),
                )
                if (n1 > 0) fixed++
            }
            o.put("ok", true)
            o.put("scanned", scanned)
            o.put("fixed", fixed)
        } catch (t: Throwable) {
            lastError = "重解析失败: " + msg(t)
            try {
                o.put("ok", false)
                o.put("error", msg(t))
            } catch (_: Throwable) {
            }
        }
        return o
    }

    /* ---------------- 页面数据 ---------------- */

    /** 文件视图用：事实行（JSON 数组字符串）。 */
    fun rowsJson(limit: Int): String {
        val arr = com.pocketorca.bot.core.json.JArr()
        val rows = query(
            "SELECT $COLS FROM facts WHERE deleted=0 AND superseded=0 AND pending=0" +
                " ORDER BY created DESC LIMIT " + maxOf(1, minOf(limit, 500)),
            emptyList(),
        )
        for (r in rows) {
            try {
                arr.put(FactLogic.line(r))
            } catch (_: Throwable) {
            }
        }
        return arr.toString()
    }

    companion object {
        /** 列序与旧 ContentValues 写入序一致（INSERT 的列集合与顺序逐字节同源）。 */
        val FACT_COLS = listOf(
            "id", "ent", "pred", "val", "ts", "alias", "kind", "tags", "src", "src_ref",
            "trust", "superseded", "pending", "conflict_of", "created", "updated",
        )

        private const val COLS = "id,ent,pred,val,ts,alias,kind,tags,src,src_ref,trust," +
            "superseded,pending,conflict_of,created,updated,last_hit,hits,deleted,deleted_at,until,sensitivity"

        private fun nz(s: String?): String = s ?: ""

        private fun row(c: com.pocketorca.bot.core.db.Row): FactLogic.Row {
            val r = FactLogic.Row()
            r.id = nz(c.str(0))
            r.ent = nz(c.str(1))
            r.pred = nz(c.str(2))
            r.value = nz(c.str(3))
            r.ts = c.long(4)
            r.alias = nz(c.str(5))
            r.kind = nz(c.str(6))
            r.tags = nz(c.str(7))
            r.src = nz(c.str(8))
            r.srcRef = nz(c.str(9))
            r.trust = c.dbl(10)
            r.superseded = c.int(11)
            r.pending = c.int(12)
            r.conflictOf = nz(c.str(13))
            r.created = c.long(14)
            r.updated = c.long(15)
            r.lastHit = c.long(16)
            r.hits = c.long(17)
            r.deleted = c.int(18)
            r.deletedAt = c.long(19)
            r.until = c.long(20)
            r.sensitivity = nz(c.str(21)).ifEmpty { "local-only" }
            return r
        }

        /** 内部用：测试构造行。 */
        fun newRow(ent: String, pred: String, value: String): FactLogic.Row {
            val r = FactLogic.Row()
            r.ent = ent
            r.pred = pred
            r.value = value
            return r
        }
    }
}

private fun msg(t: Throwable): String = t.message ?: t.toString()
