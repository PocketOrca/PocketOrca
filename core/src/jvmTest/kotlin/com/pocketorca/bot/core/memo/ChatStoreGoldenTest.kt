package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * BC-3c：ChatStore 平移等价（对拍）。
 *
 * 场景 `tools/golden/scenarios/chatstore.json` 由旧 Java 实现（`probe-chatstore.sh`）跑出
 * `tools/golden/out/chatstore.json`；本测试用 Kotlin 实现逐步重放，逐步比对
 * ret / rows / out(JSON) / msg 整表 / seg 整表。
 *
 * 时间归一：旧 `ensureSeg` 的 started_ts 取真实时钟（不可注入），golden 与新实现必然不同，
 * 两侧把 ≥13 位数字统一成 `<ts>` 再比（场景里的消息 ts 两侧相同，一并归一不影响等价判定）。
 */
class ChatStoreGoldenTest {

    private fun root(): File {
        var d = File(System.getProperty("user.dir")).absoluteFile
        while (true) {
            val c = File(d, "tools/golden/scenarios/chatstore.json")
            if (c.exists()) return d
            d = d.parentFile ?: error("找不到 tools/golden（cwd=${System.getProperty("user.dir")}）")
        }
    }

    private val TS = Regex("\\d{13,}")
    private fun normTs(s: String?): String = (s ?: "").replace(TS, "<ts>")

    @Test
    fun replayScenarioMatchesLegacyJava() {
        val root = root()
        val scenario = parseJson(File(root, "tools/golden/scenarios/chatstore.json").readText()) as JObj
        val goldenRaw = File(root, "tools/golden/out/chatstore.json")
        if (!goldenRaw.exists()) return // 没录 golden 时跳过（录制：tools/golden/probe-chatstore.sh）
        val golden = parseJson(goldenRaw.readText()) as JObj

        val steps = scenario.opt("steps") as JArr
        val goldenSteps = golden.opt("steps") as JArr
        assertEquals(goldenSteps.length(), steps.length(), "步数不一致：golden 过期，请重跑 probe-chatstore.sh")

        val db = createJvmDb()
        val cs = ChatStore(db) { 1797074000000L }

        for (i in 0 until steps.length()) {
            val st = steps.get(i) as JObj
            val g = parseJson(goldenSteps.optString(i)) as JObj
            val op = st.optString("op")
            val rows = JArr()
            var ret = ""
            var out = ""

            try {
                when (op) {
                    "segStart" -> ret = cs.segStart(strOrNull(st, "cid"), strOrNull(st, "info")).toString()
                    "append" -> ret = cs.append(
                        strOrNull(st, "cid"), strOrNull(st, "role"), strOrNull(st, "content"),
                        optLong(st, "ts", 0), optLong(st, "seg", 0), optLong(st, "branchOf", 0),
                    ).toString()
                    "setStats" -> ret = cs.setStats(
                        optLong(st, "id", 0), st.optInt("nTok", 0), st.optInt("nMs", 0), st.optInt("fMs", 0),
                    ).toString()
                    "updateContent" -> ret = cs.updateContent(optLong(st, "id", 0), strOrNull(st, "content")).toString()
                    "markStale" -> ret = cs.markStale(
                        strOrNull(st, "cid"), optLong(st, "seg", 0), optLong(st, "afterId", 0),
                    ).toString()
                    "markStaleOne" -> ret = cs.markStaleOne(optLong(st, "id", 0)).toString()
                    "all" -> for (t in cs.all()) rows.put(turn(t))
                    "recent" -> for (t in cs.recent(strOrNull(st, "cid"), st.optInt("limit", 0))) rows.put(turn(t))
                    "historyJson" -> out = cs.historyJson(strOrNull(st, "cid"), st.optInt("limit", 0))
                    "page" -> out = cs.page(
                        strOrNull(st, "cid"), optLong(st, "beforeId", 0), st.optInt("limit", 0),
                    )
                    "windowAround" -> out = cs.windowAround(
                        strOrNull(st, "cid"), optLong(st, "anchor", 0), st.optInt("before", 0), st.optInt("after", 0),
                    )
                    "search" -> out = cs.search(strOrNull(st, "q"), st.optInt("limit", 0))
                    "latestSeg" -> ret = cs.latestSeg(strOrNull(st, "cid")).toString()
                    "segList" -> out = cs.segList(strOrNull(st, "cid"))
                    "count" -> ret = cs.count().toString()
                    "clearAll" -> ret = cs.clearAll().toString()
                    "dump" -> {}
                    else -> error("unknown op $op")
                }
            } catch (t: Throwable) {
                ret = "THROW:" + t::class.simpleName + ":" + t.message
            }

            val msgDump = dumpTable(db, "msg", "id,cid,role,content,ts,seg,branch_of,stale,n_tok,n_ms,f_ms")
            val segDump = dumpTable(db, "seg", "id,cid,started_ts,model,engine,ctx,maxtok,caps")

            val label = "step $i ($op)"
            assertEquals(g.optString("op"), op, "$label: op 不一致")
            assertEquals(normTs(g.optString("ret")), normTs(ret), "$label: ret")
            assertEquals(
                normTs(strList(g.optJSONArray("rows") ?: JArr()).joinToString("\n")),
                normTs(strList(rows).joinToString("\n")),
                "$label: rows",
            )
            assertEquals(true, jsonEquivalent(normTs(g.optString("out")), normTs(out)), "$label: out 语义")
            assertEquals(
                strList(g.optJSONArray("msg")!!).map { normTs(it) },
                msgDump.map { normTs(it) },
                "$label: msg 整表",
            )
            assertEquals(
                strList(g.optJSONArray("seg")!!).map { normTs(it) },
                segDump.map { normTs(it) },
                "$label: seg 整表",
            )
        }
        db.close()
    }

    @Test
    fun scenarioCoversEveryPublicMethod() {
        val scenario = parseJson(
            File(root(), "tools/golden/scenarios/chatstore.json").readText(),
        ) as JObj
        val ops = (0 until (scenario.opt("steps") as JArr).length())
            .map { ((scenario.opt("steps") as JArr).get(it) as JObj).optString("op") }
            .toSet()
        for (need in listOf(
            "segStart", "append", "setStats", "updateContent", "markStale", "markStaleOne",
            "all", "recent", "historyJson", "page", "windowAround", "search",
            "latestSeg", "segList", "count", "clearAll", "dump",
        )) {
            assertTrue(ops.contains(need), "场景缺 $need")
        }
    }

    private fun turn(t: MemoryWindows.Turn): String =
        "${t.id}|${t.cid}|${t.role}|${t.content}|${t.ts}"

    private fun strOrNull(o: JObj, key: String): String? =
        if (!o.has(key)) null else (o.opt(key) as? String)

    private fun optLong(o: JObj, key: String, def: Long): Long =
        (o.opt(key) as? Number)?.toLong() ?: def

    private fun dumpTable(db: Db, table: String, cols: String): List<String> {
        val n = cols.split(',').size
        return db.query("SELECT $cols FROM $table ORDER BY id") { c ->
            val sb = StringBuilder()
            for (k in 0 until n) {
                if (k > 0) sb.append('|')
                val v = if (c.isNull(k)) "\u0000NULL" else c.str(k)
                sb.append(v.replace("|", "\\|").replace("\n", "\\n"))
            }
            sb.toString()
        }
    }

    private fun strList(a: JArr): List<String> = (0 until a.length()).map { a.optString(it) }

    /** org-json.jar 是 HashMap 键序，Android org.json 是插入序：对象只比语义。 */
    private fun jsonEquivalent(a: String?, b: String?): Boolean =
        GoldenSupport.jsonEquivalent(a, b)
}
