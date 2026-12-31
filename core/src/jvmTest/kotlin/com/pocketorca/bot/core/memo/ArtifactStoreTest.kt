package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.ArtifactFiles
import com.pocketorca.bot.core.port.FileArtifactFiles
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.ReadOut
import com.pocketorca.bot.core.port.ReadStatus
import com.pocketorca.bot.core.tools.BuiltinTools
import com.pocketorca.bot.core.tools.ToolRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MEMORY-v2-1215 M2：产物层（artifact 表 + ArtifactStore + 三工具）。
 * 验收：save→read 原文一致（内容寻址）/ save 自动 fact 且 srcRef 可反查 / list 时间倒序 /
 * read 大文截断可续读 / 写入失败零残留。
 */
class ArtifactStoreTest {

    private var NOW = 1_797_600_000_000L
    private val tz = TimeZone.of("Asia/Shanghai")

    private fun tmp(): File = createTempDir(prefix = "art")

    @Test
    fun saveReadRoundtripIsContentAddressed() {
        val dir = tmp()
        val db = createJvmDb()
        val files = FileArtifactFiles(File(dir, "artifacts"))
        val store = ArtifactStore(db, files) { NOW }
        val content = "杭州三日游\n第一天：西湖……\n"
        val item = store.save("杭州游记", "article", content)
        assertNotNull(item, "保存应成功：${store.lastError()}")
        val out = store.readFull(item)
        assertEquals(ReadStatus.OK, out.status)
        assertEquals(content, out.text, "回读原文逐字一致")
        assertEquals(Sha256.hex(content), item.hash, "hash=内容 sha256")
        assertEquals(item.hash + ".md", item.path, "路径按内容寻址")
        assertTrue(files.exists(item.path), "原文文件已落盘")
        assertEquals("local-only", item.sensitivity, "产物 sensitivity 默认 local-only")
        assertTrue(item.id > 0)
        dir.deleteRecursively()
    }

    @Test
    fun saveDoesNotPolluteFactLayer() {
        // vc81：save_artifact 不再顺带写「产物=标题」事实（模型生成的标题是废话事实，污染事实层）。
        // 旧断言（save 应自动落产物 fact）已按 v0.1.1 任务书 P0-4 修正：产物可发现性由
        // artifact 表 + list_artifacts/read_chat 指针联动承担，事实层零写入。
        val dir = tmp()
        val db = createJvmDb()
        val files = FileArtifactFiles(File(dir, "artifacts"))
        val facts = FactStore(db, null) { NOW }
        val store = ArtifactStore(db, files, facts) { NOW }
        val item = store.save("杭州游记", "article", "西湖很美")!!
        assertTrue(facts.activeRows().none { it.pred == "产物" }, "save 不得再写产物 fact：${facts.activeRows()}")
        assertTrue(facts.activeRows().isEmpty(), "事实层应保持为空：${facts.activeRows()}")
        assertTrue(item.id > 0, "artifact 正常落库，指针仍可反查")
        dir.deleteRecursively()
    }

    @Test
    fun listIsNewestFirstAndFiltersByTitle() {
        val dir = tmp()
        val db = createJvmDb()
        val files = FileArtifactFiles(File(dir, "artifacts"))
        val store = ArtifactStore(db, files) { NOW }
        val a = store.save("杭州游记", "article", "甲内容")!!
        NOW += 1000
        val b = store.save("成都清单", "", "乙内容")!! // kind 缺省 → doc
        NOW += 1000
        val c = store.save("杭州美食", "list", "丙内容")!!
        assertEquals(listOf(c.id, b.id, a.id), store.list("").map { it.id }, "按时间倒序")
        assertEquals("doc", b.kind, "缺省 kind=doc")
        assertEquals(listOf(c.id, a.id), store.list("杭州").map { it.id }, "按标题关键词过滤")
        assertEquals(0, store.list("不存在的词").size)
        dir.deleteRecursively()
    }

    @Test
    fun writeFailureLeavesZeroResidue() {
        val db1 = createJvmDb()
        // 文件层注入失败
        val badFiles = object : ArtifactFiles {
            override fun exists(name: String): Boolean = false
            override fun write(name: String, text: String): Boolean = false
            override fun read(name: String): ReadOut = ReadOut(ReadStatus.MISSING)
            override fun delete(name: String): Boolean = false
        }
        val s1 = ArtifactStore(db1, badFiles) { NOW }
        assertEquals(null, s1.save("标题", "article", "正文"), "写文件失败必须报失败")
        assertTrue(s1.lastError().isNotEmpty())
        assertEquals(0, db1.query("SELECT COUNT(*) FROM artifact", emptyList()) { it.long(0) }.first(), "DB 无残留行")

        // 文件写成功但 DB insert 失败 → 文件必须回滚删除
        val dir = tmp()
        val db2 = createJvmDb()
        db2.exec("DROP TABLE artifact")
        val files = FileArtifactFiles(File(dir, "artifacts"))
        val s2 = ArtifactStore(db2, files) { NOW }
        val content = "会回滚的正文"
        assertEquals(null, s2.save("标题", "article", content), "DB 失败必须报失败")
        assertTrue(!files.exists(Sha256.hex(content) + ".md"), "文件残留必须清掉")
        dir.deleteRecursively()
    }

    @Test
    fun toolsSaveListReadAndTruncateWithOffset() = runBlocking {
        val dir = tmp()
        val db = createJvmDb()
        val files = FileArtifactFiles(File(dir, "artifacts"))
        val facts = FactStore(db, null) { NOW }
        val chat = ChatStore(db) { NOW }
        val store = ArtifactStore(db, files, facts) { NOW }
        val registry = ToolRegistry(
            BuiltinTools.all(FileMemoFiles(dir), facts, chat, { NOW }, tz, artifacts = store),
        )
        assertTrue(registry.has("save_artifact") && registry.has("list_artifacts") && registry.has("read_artifact"))
        val big = (1..300).joinToString("") { "%03d-".format(it) } // 1200 字
        val big2 = big + "尾".repeat(1200) // 2400 字 > 1600
        val saveOut = registry.call("save_artifact", """{"title":"长文","kind":"article","content":"$big2"}""")
        val id = Regex("artifact:(\\d+)").find(saveOut)!!.groupValues[1].toLong()
        assertTrue(saveOut.contains("#" + Sha256.hex(big2).take(8)), "回执含 hash 前 8：$saveOut")
        val listOut = registry.call("list_artifacts", "{}")
        assertTrue(listOut.contains("1. 长文"), "列表含 id 与标题：$listOut")
        val read1 = registry.call("read_artifact", """{"id":$id}""")
        assertTrue(read1.contains("已截断"), "超长要截断并提示：${read1.take(80)}")
        val body1 = read1.substringBefore("\n（已截断")
        assertEquals(ArtifactStore.MAX_READ_CHARS, body1.length, "一次最多 1600 字")
        val read2 = registry.call("read_artifact", """{"id":$id,"offset":1600}""")
        assertEquals(big2.substring(1600), read2, "offset 续读拿回剩余原文")
        assertEquals(big2, body1 + read2, "两段拼回原文")
        // 缺 id / 不存在 id → 结构化失败
        assertTrue(registry.call("read_artifact", "{}").startsWith("工具执行失败"), "缺参走 ToolFailure")
        assertTrue(registry.call("read_artifact", """{"id":99999}""").startsWith("工具执行失败"))
        // 空标题/空正文拒写
        assertTrue(registry.call("save_artifact", """{"title":"x","content":""}""").startsWith("工具执行失败"))
        dir.deleteRecursively()
        Unit
    }
}
