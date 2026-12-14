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
 * BC-3：FactStore 平移等价（对拍）。
 *
 * 场景脚本 `tools/golden/scenarios/factstore.json` 由旧 Java 实现（`probe-factstore.sh`）跑出
 * `tools/golden/out/factstore.json`；本测试读同一份脚本，用 Kotlin 实现逐步重放，
 * 逐步比对 lastError / 输出行 / extra(JSON 串) / 整表全列 dump。
 *
 * 禁止手写期望值：唯一基准是旧实现跑出来的文件。
 */
class FactStoreGoldenTest {

    private fun root(): File {
        var d = File(System.getProperty("user.dir")).absoluteFile
        while (true) {
            val c = File(d, "tools/golden/scenarios/factstore.json")
            if (c.exists()) return d
            d = d.parentFile ?: error("找不到 tools/golden（cwd=${System.getProperty("user.dir")}）")
        }
    }

    private val cols = "id,ent,pred,val,ts,alias,kind,tags,src,src_ref,trust," +
        "superseded,pending,conflict_of,created,updated,last_hit,hits,deleted,deleted_at"

    @Test
    fun replayScenarioMatchesLegacyJava() {
        val root = root()
        val scenario = parseJson(File(root, "tools/golden/scenarios/factstore.json").readText()) as JObj
        val goldenRaw = File(root, "tools/golden/out/factstore.json")
        if (!goldenRaw.exists()) return // 没录 golden 时跳过（录制：tools/golden/probe-factstore.sh）
        val golden = parseJson(goldenRaw.readText()) as JObj

        val now = golden.opt("now").let { (it as Number).toLong() }
        assertEquals(
            (scenario.opt("now") as Number).toLong(), now,
            "场景与 golden 的时间基准必须一致（golden 过期要重录）",
        )

        val steps = scenario.opt("steps") as JArr
        val goldenSteps = golden.opt("steps") as JArr
        assertEquals(goldenSteps.length(), steps.length(), "步数不一致：golden 过期，请重跑 probe-factstore.sh")

        val db = createJvmDb()
        // 每步新建 FactStore（旧探针同形态：每次 new，无内存态累积）
        for (i in 0 until steps.length()) {
            val st = steps.get(i) as JObj
            // 探针把每步写成 JSON 字符串（避免 org.json 嵌套序列化差异），这里解析回来
            val g = parseJson(goldenSteps.optString(i)) as JObj
            val op = st.optString("op")
            val fs = FactStore(db, null) { now }
            val rows = JArr()
            val extra = StringBuilder()
            var lastError = ""
            try {
                when (op) {
                    "put" -> fs.put(
                        st.optString("ent"), st.optString("pred"), st.optString("val"),
                        st.optString("alias"), st.optString("kind", "fact"),
                        st.optString("src", "chat"), st.optString("srcRef"),
                        optDbl(st, "trust", 0.9), optLong(st, "ts", 0), now,
                    )
                    "resident" -> for (r in fs.resident(now, st.optInt("max", 6))) rows.put(GoldenSupport.normNoteRender(FactLogic.line(r)))
                    "search" -> for (h in fs.search(st.optString("q"), now, st.optInt("limit", 4))) {
                        rows.put(GoldenSupport.normNoteRender(FactLogic.line(h.row, if (h.exact) "确" else "可能")))
                    }
                    "like" -> for (r in fs.like(st.optString("q"), st.optInt("limit", 8))) rows.put(GoldenSupport.normNoteRender(FactLogic.line(r)))
                    "markHitsActive" -> extra.append("marked=").append(fs.markHits(fs.activeRows().map { it.id }, now))
                    "decay" -> extra.append("decayed=").append(fs.decay(optLong(st, "nowMs", now)))
                    "restore" -> extra.append("id=").append(fs.restore(st.optString("ent"), st.optString("pred"), now))
                    "saveFromMd" -> extra.append(GoldenSupport.normNoteRender(sanitize(fs.saveFromMd(st.optString("text"), now).toString())))
                    "migrateLegacy" -> extra.append(GoldenSupport.normNoteRender(sanitize(fs.migrateLegacy(st.optString("text"), now).toString())))
                    "reparseLegacy" -> extra.append(GoldenSupport.normNoteRender(sanitize(fs.reparseLegacy(st.optString("text"), now).toString())))
                    "dedupePending" -> extra.append("removed=").append(fs.dedupePending())
                    "tombstoneActive" -> {
                        val act = fs.activeRows()
                        val k = st.optInt("index", 0)
                        extra.append("ok=").append(k < act.size && fs.tombstone(act[k].id))
                    }
                    "purge" -> extra.append("purged=").append(fs.purge(st.optInt("days", 7)))
                    "updatedSince" -> for (r in fs.updatedSince(optLong(st, "startMs", 0))) rows.put(GoldenSupport.normNoteRender(FactLogic.line(r)))
                    "supersededRows" -> for (r in fs.supersededRows(st.optInt("max", 100))) rows.put(GoldenSupport.normNoteRender(FactLogic.line(r)))
                    "rowsJson" -> extra.append(GoldenSupport.normNoteRender(sanitize(fs.rowsJson(st.optInt("limit", 50)))))
                    "stats" -> extra.append(sanitize(fs.stats().toString()))
                    "dump" -> {}
                    else -> error("unknown op $op")
                }
                lastError = fs.lastError()
            } catch (t: Throwable) {
                lastError = "THROW:" + t::class.simpleName + ":" + t.message
            }

            val table = JArr()
            for (tuple in dumpTable(db)) table.put(tuple)

            val label = "step $i ($op)"
            assertEquals(g.optString("op"), op, "$label: op 不一致")
            // shim 的 "insert facts :: " 前缀是 JVM 替身产物（真机 Android 抛 UNIQUE constraint failed），
            // 不属于应用行为：比对前两侧都去掉
            assertEquals(normErr(g.optString("lastError")), normErr(lastError), "$label: lastError")
            assertEquals(true, extraEquals(g.optString("extra"), extra.toString()), "$label: extra\nG=${g.optString("extra")}\nO=$extra")
            assertEquals(strList(g.optJSONArray("rows")), strList(rows), "$label: rows")
            assertEquals(
                strList(g.optJSONArray("table")).map { normTs(it) },
                strList(table).map { normTs(it) },
                "$label: 整表 dump",
            )
        }
        db.close()
    }

    @Test
    fun goldenCoversCorePaths() {
        // 反向自检：场景必须真的覆盖到写/查/衰减/迁移，防止场景被清空后空跑通过
        val root = root()
        val scenario = parseJson(File(root, "tools/golden/scenarios/factstore.json").readText()) as JObj
        val ops = (scenario.opt("steps") as JArr).let { a -> (0 until a.length()).map { (a.get(it) as JObj).optString("op") } }
        for (need in listOf("put", "resident", "search", "saveFromMd", "migrateLegacy", "decay", "dump")) {
            assertTrue(ops.contains(need), "场景缺 $need")
        }
        assertTrue(ops.size >= 20, "场景步数过少：${ops.size}")
    }

    private fun dumpTable(db: Db): List<String> {
        val out = ArrayList<String>()
        val raw = db.query("SELECT $cols FROM facts ORDER BY id") { c ->
            val sb = StringBuilder()
            for (k in 0 until 20) {
                if (k > 0) sb.append('|')
                val v = if (c.isNull(k)) "\u0000NULL" else c.str(k)
                sb.append(v.replace("|", "\\|").replace("\n", "\\n"))
            }
            sb.toString()
        }
        out.addAll(raw)
        return out
    }

    private fun strList(a: JArr?): List<String> {
        assertNotNull(a)
        return (0 until a.length()).map { a.optString(it) }
    }

    private fun optLong(o: JObj, key: String, def: Long): Long =
        (o.opt(key) as? Number)?.toLong() ?: def

    private fun optDbl(o: JObj, key: String, def: Double): Double =
        (o.opt(key) as? Number)?.toDouble() ?: def

    private fun sanitize(s: String?): String = (s ?: "").replace("\r", " ").replace("\n", " ")

    /**
     * deleted_at（第 20 列，index 19）在旧实现里取 System.currentTimeMillis()，不可注入；
     * 新实现走注入时钟（生产等价）。golden 的绝对值必然不同，只钉「是否置位」。
     */
    private fun normTs(tuple: String): String {
        val parts = tuple.split('|').toMutableList()
        if (parts.size < 20) return tuple
        if (parts[19] != "0" && parts[19] != "\u0000NULL") parts[19] = "<ts>"
        return parts.joinToString("|")
    }

    /** org-json.jar 是 HashMap 键序，Android org.json 是插入序（我们的 JObj 同它）：对象只比语义。 */
    private fun extraEquals(a: String, b: String): Boolean {
        if (a == b) return true
        return try {
            val ja = parseJson(a) as? JObj ?: return false
            val jb = parseJson(b) as? JObj ?: return false
            if (ja.keySet().toSet() != jb.keySet().toSet()) return false
            ja.keySet().all { ja.opt(it).toString() == jb.opt(it).toString() }
        } catch (t: Throwable) {
            false
        }
    }

    private fun normErr(s: String?): String = sanitize(s).replace(" :: ", " ").replace("insert facts ", "")
}
