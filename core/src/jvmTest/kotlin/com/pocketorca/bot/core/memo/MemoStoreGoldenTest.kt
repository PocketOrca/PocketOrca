package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * BC-3b：MemoStore 平移等价（对拍）。
 *
 * 场景 `tools/golden/scenarios/memostore.json` 由旧 Java（`probe-memostore.sh`）跑出 golden；
 * 这里逐步重放，比对 lastError / 返回值 / **文件树（归一化 sha+长度）** / **facts 全表**。
 * 归一化：13 位毫秒时间戳 → `<ts>`（旧实现墙钟不可注入处）。
 */
class MemoStoreGoldenTest {

    private val ts = Regex("\\b\\d{13}\\b")
    private val cols = "id,ent,pred,val,ts,alias,kind,tags,src,src_ref,trust," +
        "superseded,pending,conflict_of,created,updated,last_hit,hits,deleted,deleted_at"

    private val known = listOf(
        "设定.md", "system.md", "记忆.md", "today.md", "archival.md", "proposals.md", "deleted.md",
        "version", "facts-v5.done.md", "facts-v6b.reparse.done.md",
        "soul.md", "user.md", "memory.md",
        "设定.md.bak", "system.md.bak", "记忆.md.bak", "proposals.md.bak", "deleted.md.bak",
        "soul.md.bak", "user.md.bak", "memory.md.bak", "memory.md.tmp",
    )

    /** 与探针同钉时区：日期类断言（today/mmdd/todayLine/零点）必须同基准。 */
    @org.junit.Before
    fun pinTimeZone() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
    }

    private fun root(): File {
        var d = File(System.getProperty("user.dir")).absoluteFile
        while (true) {
            if (File(d, "tools/golden/scenarios/memostore.json").exists()) return d
            d = d.parentFile ?: error("找不到 tools/golden")
        }
    }

    private val uuidTs = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /**
     * 归一化：13 位毫秒戳 → `<ts>`；UUIDv7 整体 → `<uuid>`（前两段+第二段的后半都吃毫秒/随机源，
     * 旧实现墙钟不可注入 → 只能降到「有 id」这一层；引用关系由行数/字段一致性间接兜住）。
     * 旧实现里 considerRule/deleteEntry 等用 System.currentTimeMillis()，新实现走注入时钟（生产等价）。
     */
    private fun norm(s: String): String = ts.replace(s, "<ts>").replace(uuidTs, "<t>")

    /**
     * 旧代码里 `buildFor` 用 System.currentTimeMillis() 拼 [今天]，不可注入；
     * 新实现走注入时钟（生产等价）。日期只比形态，不比绝对值。
     */
    private val dateRe = Regex("\\d{4}-\\d{2}-\\d{2}")
    private fun normOut(s: String): String = dateRe.replace(norm(s), "<date>")
    private fun sha(s: String): String = Sha256.hex(norm(s))

    @Test
    fun replayScenarioMatchesLegacyJava() {
        val root = root()
        val goldenFile = File(root, "tools/golden/out/memostore.json")
        if (!goldenFile.exists()) return
        val scenario = parseJson(File(root, "tools/golden/scenarios/memostore.json").readText()) as JObj
        val golden = parseJson(goldenFile.readText()) as JObj
        val now = (scenario.opt("now") as Number).toLong()
        assertEquals((golden.opt("now") as Number).toLong(), now, "golden 过期：请重跑 probe-memostore.sh")

        val steps = scenario.opt("steps") as JArr
        val gSteps = golden.opt("steps") as JArr
        assertEquals(gSteps.length(), steps.length(), "步数不一致：golden 过期")

        // 工作目录：每次全新（旧探针也是删目录重来）
        val work = Files.createTempDirectory("memostore-golden").toFile()
        try {
            val memoDir = File(work, "memo")
            val db = createJvmDb()
            val files = FileMemoFiles(memoDir)
            // 旧 Context 的 prefs 是「有表但空」，默认值由调用方给（true）
            val ms = MemoStore(files, MapFlagStore(), db) { now }

            for (i in 0 until steps.length()) {
                val st = steps.get(i) as JObj
                val g = parseJson(gSteps.optString(i)) as JObj
                val op = st.optString("op")
                var out = ""
                try {
                    out = when (op) {
                        "setFlag" -> {
                            // prefs 无 put 需求的场景下不会出现；保留形态以便将来加开关矩阵
                            ""
                        }
                        "write" -> ms.writeAtomic(st.optString("name"), st.optString("content")).toString()
                        "read" -> ms.read(st.optString("name"))
                        "s0Text" -> ms.s0Text()
                        "versionFor" -> ms.versionFor(st.optString("content")).toString()
                        "buildFor" -> ms.buildFor(st.optString("q"))?.toString() ?: "null"
                        "hitLinesFor" -> JArr().also { a -> ms.hitLinesFor(st.optString("q")).forEach { a.put(it) } }.toString()
                        "residentLines" -> JArr().also { a -> ms.residentLines(null).forEach { a.put(it) } }.toString()
                        "noteInject" -> {
                            val b = ms.buildFor("我住哪")
                            ms.noteInject(b, st.optInt("ver"))
                            "tok=${ms.injectTokens()} ver=${ms.injectVersion()} at=${ms.injectAt() > 0}"
                        }
                        "bumpSession" -> ms.bumpSession().toString()
                        "blockVersion" -> ms.blockVersion().toString()
                        "fileListJson" -> ms.fileListJson().toString()
                        "fileGet" -> ms.fileGet(st.optString("name")).toString()
                        "fileSave" -> ms.fileSave(
                            st.optString("name"), st.optString("text"),
                            if (st.has("sha")) st.optString("sha") else null,
                        ).toString()
                        "fileRevert" -> ms.fileRevert(st.optString("name")).toString()
                        "considerRule" -> ms.considerRule(st.optString("text"))?.toString() ?: "null"
                        "addProposals" -> {
                            val a = st.opt("lines") as JArr
                            ms.addProposals((0 until a.length()).map { a.optString(it) }).toString()
                        }
                        "listJson" -> ms.listJson().toString()
                        "acceptProposal" -> ms.acceptProposal(st.optInt("index")).toString()
                        "ignoreProposal" -> ms.ignoreProposal(st.optInt("index")).toString()
                        "deleteEntry" -> ms.deleteEntry(st.optInt("index")).toString()
                        "undoLastDelete" -> ms.undoLastDelete().toString()
                        "purgeDeleted" -> ms.purgeDeleted().toString()
                        "lifecycleDecay" -> ms.lifecycleDecay().toString()
                        "prefixTokens" -> ms.prefixTokens().toString()
                        "rawEntries" -> JArr().also { a -> ms.rawEntries().filter { !it.contains("[备忘]") }.forEach { a.put(it) } }.toString()
                        "saveUserNote" -> ms.saveUserNote(st.optString("text")).toString()
                        "dump" -> ""
                        else -> error("unknown op $op")
                    }
                } catch (t: Throwable) {
                    out = "THROW:" + t::class.simpleName + ":" + t.message
                }

                val label = "step $i ($op)"
                assertEquals(sanitize(g.optString("lastError")), sanitize(ms.lastError()), "$label: lastError")
                // P0-1(1214)：note 行新渲染归一回旧形态再比（偏差记 docs）
                val gOut = GoldenSupport.normNoteRender(sanitize(g.optString("out")))
                val oOut = GoldenSupport.normNoteRender(sanitize(out))
                val diff = jsonDiff(gOut, oOut)
                assertEquals("", diff, "$label: out 差异键=$diff len=${gOut.length}/${oOut.length}")
                assertEquals(strList(g.optJSONArray("files")), dumpFiles(memoDir), "$label: 文件树")
                // id 归一化后「按 id 排序」在两实现间不可比（uuid 内嵌毫秒不同）→ 排序后比集合
                assertEquals(
                    strList(g.optJSONArray("facts")).map { norm(it) }.sorted(),
                    dumpFacts(db).map { norm(it) }.sorted(),
                    "$label: facts 表",
                )
            }
            db.close()
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun goldenCoversFileLayer() {
        val root = root()
        val scenario = parseJson(File(root, "tools/golden/scenarios/memostore.json").readText()) as JObj
        val ops = (scenario.opt("steps") as JArr).let { a -> (0 until a.length()).map { (a.get(it) as JObj).optString("op") } }
        for (need in listOf("versionFor", "fileListJson", "fileSave", "considerRule", "acceptProposal", "deleteEntry", "dump")) {
            assertEquals(true, ops.contains(need), "场景缺 $need")
        }
        assertEquals(true, ops.size >= 30, "场景步数过少：${ops.size}")
    }

    private fun dumpFiles(memoDir: File): List<String> {
        val names = ArrayList(known)
        memoDir.listFiles()?.forEach { f -> if (!names.contains(f.name)) names.add(f.name) }
        names.sort()
        return names.map { n ->
            val f = File(memoDir, n)
            if (!f.exists()) {
                "$n|missing"
            } else {
                val text = GoldenSupport.normNoteRender(f.readText())
                val normed = norm(text)
                "$n|${normed.length}|${sha(text)}"
            }
        }
    }

    private fun dumpFacts(db: Db): List<String> =
        db.query("SELECT $cols FROM facts ORDER BY id") { c ->
            val sb = StringBuilder()
            for (k in 0 until 20) {
                if (k > 0) sb.append('|')
                val v = if (c.isNull(k)) "\u0000NULL" else c.str(k)
                sb.append(norm(v.replace("|", "\\|").replace("\n", "\\n")))
            }
            sb.toString()
        }

    private fun strList(a: JArr?): List<String> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { a.optString(it) }
    }

    /** org-json 键序 vs 插入序：对象只比语义，数组/标量按字符串比。 */
    private fun sameJson(a: String, b: String): Boolean {
        if (a == b) return true
        return try {
            val ja = parseJson(a) as? JObj ?: return false
            val jb = parseJson(b) as? JObj ?: return false
            if (ja.keySet().toSet() != jb.keySet().toSet()) return false
            ja.keySet().all { deepEq(ja.opt(it), jb.opt(it)) }
        } catch (t: Throwable) {
            false
        }
    }

    private fun deepEq(a: Any?, b: Any?): Boolean {
        if (a == null || b == null) return a == b
        if (a is JObj && b is JObj) {
            return a.keySet().toSet() == b.keySet().toSet() && a.keySet().all { deepEq(a.opt(it), b.opt(it)) }
        }
        if (a is JArr && b is JArr) {
            if (a.length() != b.length()) return false
            return (0 until a.length()).all { deepEq(a.get(it), b.get(it)) }
        }
        if (a is Number && b is Number) return a.toDouble() == b.toDouble()
        return a.toString() == b.toString()
    }

    /**
     * 返回不一致的键（空串=等价）。
     * 归一化在**结构层**做，不在文本层：把 ≥1e12 的数字视作时间戳、YYYY-MM-DD 视作日期，
     * 否则正则替换会写坏 JSON 里的数字字面量（第一版踩过：`<ts>` 变成非法数字）。
     */
    private fun jsonDiff(a0: String, b0: String): String {
        // P0-1(1214)：note 渲染归一后再比
        val a = GoldenSupport.normNoteRender(a0)
        val b = GoldenSupport.normNoteRender(b0)
        if (a == b) return ""
        val ja = runCatching { parseJson(a) }.getOrNull()
        val jb = runCatching { parseJson(b) }.getOrNull()
        // 非 JSON（纯文本返回值）：文本层归一化后比
        if (ja !is JObj || jb !is JObj) return if (normOut(a) == normOut(b)) "" else "非对象且文本不等"
        val keys = (ja.keySet() + jb.keySet()).toSortedSet()
        val bad = keys.filter { canon(ja.opt(it)) != canon(jb.opt(it)) }
        return bad.joinToString(",")
    }

    private fun canon(v: Any?): String = when (v) {
        null -> "null"
        is JObj -> v.keySet().sorted().joinToString(",", "{", "}") { it + ":" + canon(v.opt(it)) }
        is JArr -> (0 until v.length()).joinToString(",", "[", "]") { canon(v.get(it)) }
        is Number -> if (kotlin.math.abs(v.toDouble()) >= 1e12) "<ts>" else v.toString()
        is String -> normOut(v) // 文本里内嵌的日期/毫秒戳同样归一化（[今天] 行、日志式正文）
        else -> v.toString()
    }

    private fun firstDiff(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        for (i in 0 until n) if (a[i] != b[i]) return i
        return if (a.length == b.length) -1 else n
    }

    private fun sanitize(s: String?): String = (s ?: "").replace("\r", " ").replace("\n", " ")
}
