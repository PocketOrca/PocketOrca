package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.ContextBudget
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileArtifactFiles
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.tools.BuiltinTools
import com.pocketorca.bot.core.tools.ToolRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MEMORY-v2-1215 M3：recall 指针 + read_chat 邻域原文 + wantRaw 窗口 + 产物联动。
 */
class MemoryM3Test {

    private val NOW = 1_797_700_000_000L
    private val tz = TimeZone.of("Asia/Shanghai")

    private fun reg(chat: ChatStore, artifacts: ArtifactStore? = null, tmp: File): ToolRegistry =
        ToolRegistry(BuiltinTools.all(FileMemoFiles(tmp), null, chat, { NOW }, tz, artifacts = artifacts))

    @Test
    fun recallPointerResolvesViaReadChat() = runBlocking<Unit> {
        val db = createJvmDb()
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val registry = reg(chat, tmp = tmp)
        val long = "下周三去杭州出差，" + "细节".repeat(150) // >160 字，recall 会截断
        val id = chat.append("c9", "user", long, NOW)
        val out = registry.call("recall_chat", """{"query":"出差"}""")
        assertTrue(out.contains("chat/c9#$id"), "命中要带指针 chat/<cid>#<msgId>：$out")
        assertTrue(out.contains("read_chat"), "要提示可用 read_chat 取原文")
        assertTrue(out.contains("…"), "文本仍截断到 160 字")
        val read = registry.call("read_chat", """{"cid":"c9","msg_id":$id}""")
        assertTrue(read.contains(long), "read_chat 要能按指针取回完整原文")
        assertTrue(read.contains("▶"), "锚点消息要标出")
        // 指针会话不匹配 → 结构化失败并告知真实 cid
        val wrong = registry.call("read_chat", """{"cid":"main","msg_id":$id}""")
        assertTrue(wrong.startsWith("工具执行失败") && wrong.contains("chat/c9"), wrong)
        tmp.deleteRecursively()
    }

    @Test
    fun readChatNeighborhoodCoversBeforeAndAfterBothRoles() = runBlocking<Unit> {
        val db = createJvmDb()
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val registry = reg(chat, tmp = tmp)
        val ids = ArrayList<Long>()
        for (i in 1..7) {
            ids.add(chat.append("main", if (i % 2 == 1) "user" else "assistant", "第${i}条消息", NOW + i * 1000L))
        }
        val anchor = ids[3] // 第4条
        val around2 = registry.call("read_chat", """{"msg_id":$anchor,"around":2}""")
        assertTrue(around2.contains("第2条消息") && around2.contains("第6条消息"), "±2 邻域：$around2")
        assertTrue(!around2.contains("第1条消息") && !around2.contains("第7条消息"), "邻域外不含")
        assertTrue(around2.contains("▶ ") && around2.contains("用户：") && around2.contains("助手："), "含双向角色")
        // 默认 around=4 → 全 7 条
        val d4 = registry.call("read_chat", """{"msg_id":$anchor}""")
        assertTrue(d4.contains("第1条消息") && d4.contains("第7条消息"), "默认 ±4")
        // 上限 12：造 30 条，around=99 被夹到 12
        val db2 = createJvmDb()
        val chat2 = ChatStore(db2) { NOW }
        val ids2 = ArrayList<Long>()
        for (i in 1..30) ids2.add(chat2.append("main", "user", "m$i", NOW + i))
        val registry2 = ToolRegistry(BuiltinTools.all(FileMemoFiles(tmp), null, chat2, { NOW }, tz))
        val huge = registry2.call("read_chat", """{"msg_id":${ids2[14]},"around":99}""")
        val lines = huge.lines().filter { it.startsWith("- ") || it.startsWith("▶ ") }
        assertEquals(25, lines.size, "around 上限 12 → 12+1+12=25 条：$huge")
        // 不存在的 id → ToolFailure
        assertTrue(registry.call("read_chat", """{"msg_id":999999}""").startsWith("工具执行失败"))
        tmp.deleteRecursively()
    }

    @Test
    fun readChatTruncatesOverBudgetWithExplanation() = runBlocking<Unit> {
        val db = createJvmDb()
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val registry = reg(chat, tmp = tmp)
        val anchor = chat.append("main", "user", "锚点" + "长".repeat(2000), NOW)
        chat.append("main", "assistant", "回复" + "答".repeat(2000), NOW + 1000)
        val out = registry.call("read_chat", """{"msg_id":$anchor,"around":3}""")
        assertTrue(out.contains("已截断") && out.contains("上下文预算"), "超预算要尾部截断并说明：${out.takeLast(120)}")
        assertTrue(ContextBudget.estTokens(out) <= ContextBudget.TOOL_TEXT_TOKENS + 60,
            "截断后应贴近预算：${ContextBudget.estTokens(out)}")
        tmp.deleteRecursively()
    }

    @Test
    fun wantRawWindowIsCappedAt250TokensAndGated() {
        val db = createJvmDb()
        val chat = ChatStore(db) { NOW }
        // 其他会话里一段关于杭州的长对话
        chat.append("old", "user", "我下周三去杭州出差，要待三天", NOW)
        chat.append("old", "assistant", "好的，杭州三天行程我记下了。" + "补充".repeat(300), NOW + 1000)
        chat.append("old", "user", "别忘带伞", NOW + 2000)
        val block = RecentChat.buildRawWindow(chat, "我之前说过杭州吗", excludeCid = "cur", tz = tz, nowMs = NOW)
        assertNotNull(block, "问历史类问句应出 wantRaw 窗口")
        assertTrue(block.contains(RecentChat.HEAD) && block.contains("杭州出差"), "窗口含原文：${block.take(120)}")
        assertTrue(ContextBudget.estTokens(block) <= RecentChat.WINDOW_TOKENS,
            "wantRaw 窗口 ≤250 tok：${ContextBudget.estTokens(block)}")
        assertTrue(block.contains("截断"), "长原文在窗口内被截断要说明：${block.takeLast(120)}")
        // 非问历史问句 → 不注入（维持旧门控）
        assertNull(RecentChat.buildRawWindow(chat, "杭州天气怎么样", "cur", tz, NOW))
        // 问历史但无命中 → null（回落旧碎片块）
        assertNull(RecentChat.buildRawWindow(chat, "我之前说过成都吗", "cur", tz, NOW))
        // 纯虚词问句拆不出实词 → null
        assertNull(RecentChat.buildRawWindow(chat, "我之前说过什么", "cur", tz, NOW))
    }

    @Test
    fun artifactPointerLinkageInReadChatAndReadArtifact() = runBlocking<Unit> {
        val db = createJvmDb()
        val chat = ChatStore(db) { NOW }
        val tmp = createTempDir()
        val facts = FactStore(db, null) { NOW }
        val files = FileArtifactFiles(File(tmp, "artifacts"))
        val store = ArtifactStore(db, files, facts) { NOW }
        val registry = ToolRegistry(
            BuiltinTools.all(FileMemoFiles(tmp), facts, chat, { NOW }, tz, artifacts = store),
        )
        val a1 = store.save("杭州游记", "article", "第一天西湖")!!
        // 对话里留下了 artifact 指针
        val mid = chat.append("main", "assistant", "已保存：杭州游记（artifact:${a1.id} #abcd1234）", NOW)
        val readChat = registry.call("read_chat", """{"msg_id":$mid}""")
        assertTrue(readChat.contains("该轮有产物「杭州游记」（artifact:${a1.id}），可 read_artifact"),
            "read_chat 要联动产物：$readChat")
        // 产物正文引用另一个产物 → read_artifact 附提示
        val a2 = store.save("旅行合集", "doc", "包含杭州游记 参见 artifact:${a1.id}")!!
        val readArt = registry.call("read_artifact", """{"id":${a2.id}}""")
        assertTrue(readArt.contains("该轮有产物「杭州游记」（artifact:${a1.id}），可 read_artifact"),
            "read_artifact 也要联动：$readArt")
        // 自引用不重复提示
        val a3 = store.save("自引", "doc", "我是 artifact:${a2.id} 的副本，原件 artifact:${a2.id}")!!
        val read3 = registry.call("read_artifact", """{"id":${a3.id}}""")
        assertTrue(read3.contains("artifact:${a2.id}"), read3)
        assertTrue(!read3.contains("artifact:${a3.id}"), "不提示自身：$read3")
        tmp.deleteRecursively()
    }
}