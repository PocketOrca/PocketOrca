package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.BotDdl
import com.pocketorca.bot.core.db.JdbcSqliteDb
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.pocketorca.bot.core.tools.BuiltinTools
import com.pocketorca.bot.core.tools.ToolRegistry
import java.io.File
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MEMORY-v2-1215 M1：DDL v3（episode/until/sensitivity）＋ kind 探测 ＋ 过期过滤 ＋ 写入者门禁。
 * jvm 真跑：真 SQLite + 真文件层。
 */
class MemoryV3Test {

    private val tz = TimeZone.of("Asia/Shanghai")
    private val NOW = 1_797_000_000_000L // 2026-12-11 前后，固定基准

    /* ---------------- DDL v3 ---------------- */

    @Test
    fun freshDbIsV3WithSplitIndexesAndNewColumns() {
        val db = createJvmDb()
        assertEquals(3L, db.query("PRAGMA user_version", emptyList()) { it.long(0) }.first(), "新建库应是 v3")
        val cols = db.query("PRAGMA table_info(facts)", emptyList()) { it.str(1) }
        assertTrue(cols.contains("until"), "facts 应有 until 列：$cols")
        assertTrue(cols.contains("sensitivity"), "facts 应有 sensitivity 列：$cols")
        val idx = db.query(
            "SELECT name, sql FROM sqlite_master WHERE type='index' AND tbl_name='facts'", emptyList(),
        ) { it.str(0) + "|" + it.str(1) }.joinToString("\n")
        assertTrue(idx.contains("uq_facts_live"), idx)
        assertTrue(idx.contains("kind<>'note' AND kind<>'episode'"), "事实唯一键要排除 note 与 episode：$idx")
        assertTrue(idx.contains("ON facts(ts,val)") && idx.contains("kind='episode'"), "应有 episode 唯一键：$idx")
    }

    @Test
    fun migrateFromV1KeepsOldRowsAndAddsDefaults() {
        // 手工造 v1 库：只跑 MIGRATIONS 九条，user_version=1，塞两行
        val db = JdbcSqliteDb(DriverManager.getConnection("jdbc:sqlite::memory:"))
        db.exec("PRAGMA foreign_keys=ON")
        db.execAll(BotDdl.MIGRATIONS)
        db.exec(
            "INSERT INTO facts(id,ent,pred,val,kind,src,trust,created,updated) " +
                "VALUES('f1','我','车','黑色途观','fact','tool',0.9,1,1)",
        )
        db.exec(
            "INSERT INTO facts(id,ent,pred,val,kind,src,trust,created,updated) " +
                "VALUES('n1','','','我对花生过敏','note','tool',0.8,2,2)",
        )
        db.exec("PRAGMA user_version=1")
        assertTrue(BotDdl.needsMigrate(db))
        assertTrue(BotDdl.migrate(db) > 0)
        assertEquals(3L, db.query("PRAGMA user_version", emptyList()) { it.long(0) }.first(), "迁到 v3")
        val fs = FactStore(db, null) { NOW }
        assertEquals("黑色途观", fs.byId("f1")?.value, "旧事实行不丢")
        val n = fs.byId("n1")
        assertNotNull(n, "旧备忘行不丢")
        assertEquals(0L, n.until, "旧行 until 默认 0（不过期）")
        assertEquals("local-only", n.sensitivity, "旧行 sensitivity 默认 local-only")
        assertEquals(0, BotDdl.migrate(db), "已 v3 再迁幂等返回 0")
    }

    @Test
    fun v3StatementsPinned() {
        assertEquals(8, BotDdl.V3.size)
        assertTrue(BotDdl.V3[0].contains("ADD COLUMN until"))
        assertTrue(BotDdl.V3[1].contains("ADD COLUMN sensitivity") && BotDdl.V3[1].contains("local-only"))
        assertTrue(BotDdl.V3[3].contains("kind<>'note' AND kind<>'episode'"))
        assertTrue(BotDdl.V3[4].contains("ON facts(ts,val)") && BotDdl.V3[4].contains("kind='episode'"))
        assertTrue(BotDdl.V3[5].contains("CREATE TABLE IF NOT EXISTS artifact("))
        assertTrue(BotDdl.V3[6].contains("idx_artifact_ts") && BotDdl.V3[6].contains("artifact(ts)"))
        assertEquals("PRAGMA user_version=3", BotDdl.V3[7])
    }

    /* ---------------- episode 追加语义 ---------------- */

    @Test
    fun episodeAppendsNeverSupersedesAndDedupesByTsVal() {
        val db = createJvmDb()
        val fs = FactStore(db, null) { NOW }
        val a = fs.put("", "", "今天去体检了", "今天去体检了", "episode", "tool", "", 0.8, 100L, NOW)
        val a2 = fs.put("", "", "今天去体检了", "今天去体检了", "episode", "tool", "", 0.8, 100L, NOW)
        assertEquals(a, a2, "同 (ts,val) 去重返回旧 id")
        val b = fs.put("", "", "明天去杭州出差", "明天去杭州出差", "episode", "tool", "", 0.8, 200L, NOW)
        assertTrue(a.isNotEmpty() && b.isNotEmpty() && a != b)
        val rows = fs.episodeRows(10)
        assertEquals(2, rows.size, "两条情景都在（互不 supersede）")
        assertTrue(rows.all { it.kind == "episode" && it.ent.isEmpty() && it.pred.isEmpty() })
        assertEquals("今天去体检了", fs.byId(a)?.value)
        // 同文本不同时刻 → 两条（不是同一条）
        fs.put("", "", "今天去体检了", "今天去体检了", "episode", "tool", "", 0.8, 300L, NOW)
        assertEquals(3, fs.episodeRows(10).size, "异刻同文可重")
        assertTrue(FactLogic.line(fs.byId(a)).startsWith("- [经历] "), "经历行前缀")
    }

    @Test
    fun rememberToolRoutesKindByTimeWordAndPred() = runBlocking {
        val db = createJvmDb()
        val facts = FactStore(db, null) { NOW }
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val registry = ToolRegistry(BuiltinTools.all(FileMemoFiles(tmp), facts, chat, { NOW }, tz))
        registry.call("remember", """{"content":"我下周三去杭州出差"}""")
        registry.call("remember", """{"content":"我对花生过敏"}""")
        registry.call("remember", """{"content":"我的生日是3月5日"}""")
        val rows = facts.activeRows()
        val ep = rows.firstOrNull { it.value == "我下周三去杭州出差" }
        assertNotNull(ep, "时间词陈述句应入库")
        assertEquals("episode", ep.kind, "带时间词 → episode")
        assertEquals("note", rows.firstOrNull { it.value == "我对花生过敏" }?.kind, "无谓词无时间 → note")
        assertEquals("fact", rows.firstOrNull { it.kind == "fact" && it.pred == "生日" }?.kind, "显式/可认谓词 → fact")
    }

    /* ---------------- note until ---------------- */

    @Test
    fun rememberUntilParsesAndReportsUnparsable() = runBlocking {
        val db = createJvmDb()
        val facts = FactStore(db, null) { NOW }
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val registry = ToolRegistry(BuiltinTools.all(FileMemoFiles(tmp), facts, chat, { NOW }, tz))
        val out = registry.call("remember", """{"content":"这张券记得用","until":"周五"}""")
        assertTrue(out.contains("有效期至"), "回执应带有效期：$out")
        val row = facts.noteRows(10).firstOrNull { it.value == "这张券记得用" }
        assertNotNull(row)
        assertTrue(row.until > NOW && row.until <= NOW + 8 * 86_400_000L, "until 落在未来一周内：${row.until}")
        val iso = Norm.msToIso(row.until - 86_400_000L, tz)
        assertEquals(5, kotlinx.datetime.LocalDate.parse(iso).dayOfWeek.isoDayNumber, "until 应落在周五：$iso")
        // 认不出的有效期 → 0，并在回执里如实说明
        val out2 = registry.call("remember", """{"content":"随便记一条","until":"等我有空"}""")
        assertTrue(out2.contains("未设过期"), "认不出的有效期要如实说明：$out2")
        assertEquals(0L, facts.noteRows(10).firstOrNull { it.value == "随便记一条" }?.until)
    }

    @Test
    fun expiredNoteIsFilteredOutOfInjection() {
        val db = createJvmDb()
        val tmp = createTempDir()
        val files = FileMemoFiles(tmp)
        val store = MemoStore(files, MapFlagStore(), db) { NOW }
        val fs = store.facts()
        fs.put("", "", "过期的便签", "", "note", "tool", "", 0.8, 0L, NOW, until = NOW - 1000L)
        fs.put("", "", "明天的便签", "", "note", "tool", "", 0.8, 0L, NOW, until = NOW + 86_400_000L)
        fs.put("", "", "长期便签一条", "", "note", "tool", "", 0.8, 0L, NOW)
        val lines = store.noteLines()
        assertTrue(lines.none { it.contains("过期的便签") }, "过期便签默认不注入：$lines")
        assertTrue(lines.any { it.contains("明天的便签") }, "未过期便签要注入：$lines")
        assertTrue(lines.any { it.contains("长期便签一条") }, "until=0 永不过期：$lines")
        val block = store.buildFor("")?.text ?: ""
        assertTrue(!block.contains("过期的便签") && block.contains("长期便签一条"), "块内也过滤过期项")
        tmp.deleteRecursively()
    }

    @Test
    fun episodeAppearsInMemoBlockWithDate() {
        val db = createJvmDb()
        val tmp = createTempDir()
        val store = MemoStore(FileMemoFiles(tmp), MapFlagStore(), db) { NOW }
        store.facts().put("", "", "下周三去杭州出差", "", "episode", "tool", "", 0.8, NOW, NOW)
        val block = store.buildFor("")?.text ?: ""
        assertTrue(block.contains("[经历]"), "注入块应有 [经历] 段：$block")
        assertTrue(block.contains("下周三去杭州出差"), "情景内容应出现：$block")
        tmp.deleteRecursively()
    }

    /* ---------------- sensitivity ---------------- */

    @Test
    fun sensitivityDefaultsLocalOnlyAndToolSchemaDoesNotExposeIt() = runBlocking {
        val db = createJvmDb()
        val facts = FactStore(db, null) { NOW }
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val all = BuiltinTools.all(FileMemoFiles(tmp), facts, chat, { NOW }, tz)
        val registry = ToolRegistry(all)
        registry.call("remember", """{"content":"我的手机号是13800000000"}""")
        val row = facts.activeRows().first { (it.value ?: "").contains("13800000000") }
        assertEquals("local-only", row.sensitivity, "sensitivity 恒为 local-only")
        val schema = registry.toolsJson().toString()
        assertTrue(!schema.contains("sensitivity"), "工具 schema 不得暴露 sensitivity（模型不可能写 cloud-ok）")
        assertTrue(!schema.contains("cloud-ok"), "schema 里不得出现 cloud-ok")
    }

    /* ---------------- 情景层不进 记忆.md ---------------- */

    @Test
    fun episodeStaysOutOfMemoryMdAndSurvivesSaveFromMd() {
        val db = createJvmDb()
        val tmp = createTempDir()
        val store = MemoStore(FileMemoFiles(tmp), MapFlagStore(), db) { NOW }
        val fs = store.facts()
        fs.put("我", "车", "黑色途观", "我的车是黑色途观", "fact", "tool", "", 0.9, 0L, NOW)
        fs.put("", "", "今天去体检了", "", "episode", "tool", "", 0.8, NOW, NOW)
        val md = fs.renderMd()
        assertTrue(!md.contains("[经历]") && !md.contains("体检"), "情景行不落 记忆.md：$md")
        assertTrue(md.contains("黑色途观"), "事实行照常落 md")
        // saveFromMd 对账不得把情景行当孤儿 tombstone
        fs.saveFromMd(md, NOW)
        val eps = fs.episodeRows(10)
        assertEquals(1, eps.size, "saveFromMd 后情景行仍 active")
        assertEquals(0, fs.byId(eps[0].id)?.deleted ?: 1, "未被墓碑")
        tmp.deleteRecursively()
    }

    /* ---------------- 写入者门禁（反向测试） ---------------- */

    @Test
    fun onlyToolLayerAndDeterministicChannelsWriteFacts() {
        // 白名单：ToolRegistry 注册的 remember（工具层）、FactExtractor（llm 抽取→proposals 通道）、
        // MemoStore 两条确定性通道（保存/迁移导入）。
        val root = File(System.getProperty("user.dir")).absoluteFile.let { d ->
            var cur: File? = d
            while (cur != null && File(cur, "core/src/commonMain").listFiles() == null) cur = cur.parentFile
            cur ?: error("找不到 core/src/commonMain（cwd=${d}）")
        }
        val re = Regex("""facts\??(\(\))?\??\.put\(""")
        val hits = HashMap<String, Int>()
        File(root, "core/src/commonMain").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.forEach { f ->
            var n = 0
            f.readLines().forEach { if (re.containsMatchIn(it)) n++ }
            if (n > 0) hits[f.relativeTo(root).invariantSeparatorsPath] = n
        }
        assertEquals(
            mapOf(
                "core/src/commonMain/kotlin/com/pocketorca/bot/core/tools/BuiltinTools.kt" to 1,
                "core/src/commonMain/kotlin/com/pocketorca/bot/core/memo/FactExtractor.kt" to 1,
                "core/src/commonMain/kotlin/com/pocketorca/bot/core/memo/MemoStore.kt" to 2,
                "core/src/commonMain/kotlin/com/pocketorca/bot/core/memo/ArtifactStore.kt" to 1,
            ),
            hits,
            "FactStore.put 的新调用方必须走白名单评审（模型不得直写记忆；确定性通道=WriteIntent→remember 工具）",
        )
    }
}
