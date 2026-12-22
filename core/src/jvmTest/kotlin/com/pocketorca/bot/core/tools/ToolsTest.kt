package com.pocketorca.bot.core.tools

import com.pocketorca.bot.core.agent.AgentLoop
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.memo.ChatStore
import com.pocketorca.bot.core.memo.FactStore
import com.pocketorca.bot.core.port.FileMemoFiles
import java.io.File
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * BC-5：ToolRegistry + 五工具行为测试（jvm 真跑：真 SQLite + 真文件层）。
 * 不手写“假实现”：注册表接真实 ToolPort 路径，工具接真实 FactStore/ChatStore。
 */
class ToolsTest {

    private val tz = TimeZone.of("Asia/Shanghai")
    private val tmp: File = createTempDir()
    private val files = FileMemoFiles(tmp)
    private val db = createJvmDb()
    private val facts = FactStore(db, null) { NOW }
    private val chat = ChatStore(db) { NOW }
    private val registry = ToolRegistry(BuiltinTools.all(files, facts, chat, { NOW }, tz))

    @AfterTest
    fun cleanup() {
        tmp.deleteRecursively()
    }

    @Test
    fun registryExposesFiveToolsInOrder() = runBlocking {
        assertEquals(listOf("now", "calc", "note", "remember", "recall_chat", "read_chat"), registry.names())
        val tools = registry.toolsJson()
        assertEquals(6, tools.length())
        val first = tools.optJSONObject(0)!!
        assertEquals("function", first.optString("type"))
        assertEquals("now", first.optJSONObject("function")!!.optString("name"))
        assertTrue(first.optJSONObject("function")!!.optJSONObject("parameters")!!.has("properties"))
    }

    @Test
    fun existsMsgIgnoresTimestamp() {
        // vc21 回填去重：同 cid/role/content、ts 不同也必须判为已存在（真机曾出现两条 ts 差 67s 的重复行）
        assertTrue(chat.append("c1", "user", "帮我记住：我的车是黑色途观", 1797132769145L) > 0)
        assertTrue(chat.existsMsg("c1", "user", "帮我记住：我的车是黑色途观"))
        assertTrue(!chat.existsMsg("c1", "user", "别的内容"))
        assertTrue(!chat.existsMsg("c1", "assistant", "帮我记住：我的车是黑色途观"))
    }

    @Test
    fun stripTitleLineRemovesDuplicatedHeading() {
        // vc61：模型把标题写进正文首行（真机「题目：冬之韵\n\n冬日…」）
        assertEquals("冬日阳光", BuiltinTools.stripTitleLine("题目：冬之韵\n\n冬日阳光", "冬之韵"))
        assertEquals("冬日阳光", BuiltinTools.stripTitleLine("标题：冬之韵\n冬日阳光", "冬之韵"))
        assertEquals("冬日阳光", BuiltinTools.stripTitleLine("冬之韵\n冬日阳光", "冬之韵"))
        assertEquals("冬日阳光", BuiltinTools.stripTitleLine("# 冬之韵\n冬日阳光", "冬之韵"))
        // 标题不一致 → 原样保留（不猜）
        val c = "题目：秋天\n\n冬日阳光"
        assertEquals(c, BuiltinTools.stripTitleLine(c, "冬之韵"))
    }

    @Test
    fun unknownToolReturnsHumanText() = runBlocking {
        val out = registry.call("mcp_whatever", "{}")
        assertTrue(out.contains("没有名为"), out)
        assertTrue(out.contains("now"), out)
    }

    @Test
    fun calcBasics() {
        assertEquals("7", Calc.evalText("1+2*3"))
        assertEquals("1312", Calc.evalText("(1280+360)*0.8"))
        assertEquals("0.3", Calc.evalText("0.1+0.2"))
        assertEquals("30", Calc.evalText("15%*200"))
        assertEquals("-5", Calc.evalText("-(2+3)"))
        assertEquals("1", Calc.evalText("10%3"))
        assertEquals("8", Calc.evalText("２^３"))
        assertEquals("1234", Calc.evalText("1,234"))
    }

    @Test
    fun calcRejectsDates() = runBlocking {
        // 真机事故：模型拿日期调 calc → 2026-12-13+2 被算成 2003
        assertTrue(registry.call("calc", "{\"expr\":\"2026-12-13 + 2\"}").contains("这是日期"))
        assertTrue(registry.call("calc", "{\"expr\":\"2026/12/13+2\"}").contains("这是日期"))
        assertTrue(registry.call("calc", "{\"expr\":\"2026年12月13日+2\"}").contains("这是日期"))
        // 普通算式不受影响
        assertEquals("= 6776", registry.call("calc", "{\"expr\":\"88*77\"}"))
    }

    @Test
    fun calcErrorsAreHuman() = runBlocking {
        assertEquals("算式有误：结果无效（除零或溢出）", registry.call("calc", "{\"expr\":\"1/0\"}"))
        assertTrue(registry.call("calc", "{\"expr\":\"1+\"}").startsWith("算式有误"))
        // D1-T1：缺参走 ToolFailure → 「工具执行失败」前缀（失败判定可识别）
        val out = registry.call("calc", "{}")
        assertTrue(out.startsWith("工具执行失败:"), out)
        assertTrue(out.contains("需要提供 expr 参数"), out)
    }

    // ---------- D1-T1：工具失败语义结构化 ----------

    @Test
    fun unknownToolIsToolFailure() = runBlocking {
        val out = registry.call("no_such_tool", "{}")
        assertTrue(AgentLoop.isToolFailure(out), out)
        assertTrue(out.contains("没有名为"), out)
    }

    @Test
    fun disabledToolIsToolFailure() = runBlocking {
        val r = ToolRegistry(BuiltinTools.all(files, facts, chat, { NOW }, tz), disabled = setOf("web_search", "now"))
        val out = r.call("now", "{}")
        assertTrue(AgentLoop.isToolFailure(out), out)
    }

    @Test
    fun badJsonArgsIsToolFailureAndHandlerNotCalled() = runBlocking {
        var called = 0
        val spy = ToolSpec("spy", "spy", schema(mapOf("x" to ("string" to "x")), listOf("x"))) {
            called++
            "ok"
        }
        val r = ToolRegistry(listOf(spy))
        val out = r.call("spy", "{bad json")
        assertTrue(AgentLoop.isToolFailure(out), out)
        assertTrue(out.contains("参数不是合法 JSON 对象"), out)
        assertEquals(0, called)
        // 解析成功但不是对象同样失败
        val out2 = r.call("spy", "[1,2]")
        assertTrue(AgentLoop.isToolFailure(out2), out2)
        assertEquals(0, called)
    }

    @Test
    fun successPathNeverCarriesFailurePrefix() = runBlocking {
        val out = registry.call("calc", "{\"expr\":\"1+1\"}")
        assertTrue(!AgentLoop.isToolFailure(out), out)
        assertEquals("= 2", out)
    }

    @Test
    fun nowIsDeterministic() = runBlocking {
        val out = registry.call("now", "{}")
        assertEquals("现在是 2026-12-13 14:23:05 星期日", out)
    }

    @Test
    fun noteAppendAndList() = runBlocking {
        assertTrue(registry.call("note", "{\"text\":\"买牛奶\"}").startsWith("已记到便签"))
        assertTrue(registry.call("note", "{\"action\":\"add\",\"text\":\"周五取快递\"}").startsWith("已记到便签"))
        val list = registry.call("note", "{\"action\":\"list\"}")
        assertTrue(list.contains("买牛奶"), list)
        assertTrue(list.contains("周五取快递"), list)
        // 文件真实落盘
        assertEquals(2, files.read(BuiltinTools.NOTES_FILE).text.trim().lines().size)
    }

    @Test
    fun rememberWritesFactAndShowsUpInRecall() = runBlocking {
        val out = registry.call("remember", "{\"content\":\"我对花生过敏\",\"ent\":\"我\",\"pred\":\"过敏\"}")
        assertTrue(out.startsWith("已记住"), out)
        val row = facts.active("我", "过敏")
        assertTrue(row?.value?.contains("花生") == true, "FactStore 未写入")
    }

    @Test
    fun rememberSplitsSentenceIntoEntPredVal() = runBlocking {
        // vc74：无显式 ent/pred 时整句剥值 —— 旧行为落 (我,生日,我女儿的生日是三月十八)
        val out = registry.call("remember", "{\"content\":\"我女儿的生日是三月十八\"}")
        assertTrue(out.contains("女儿 · 生日 = 三月十八"), out)
        val row = facts.active("女儿", "生日")
        assertEquals("三月十八", row?.value, "val 未剥值")
    }

    @Test
    fun rememberExplicitPredKeepsRawContent() = runBlocking {
        // 显式 pred 时沿用旧行为：content 原样入值，不拆句
        val out = registry.call("remember", "{\"content\":\"黑色途观\",\"ent\":\"车\",\"pred\":\"颜色\"}")
        assertTrue(out.contains("车 · 颜色 = 黑色途观"), out)
        assertEquals("黑色途观", facts.active("车", "颜色")?.value)
    }

    @Test
    fun recallChatSearchesHistory() = runBlocking {
        chat.append("c1", "user", "下周三去杭州出差", NOW)
        chat.append("c1", "assistant", "好的，要帮你查天气吗", NOW + 1000)
        val out = registry.call("recall_chat", "{\"query\":\"出差\"}")
        assertTrue(out.contains("下周三去杭州出差"), out)
        assertTrue(out.contains("用户"), out)
    }

    @Test
    fun recallChatMultiKeywordSplitsAndRanks() = runBlocking {
        chat.append("c1", "user", "我下周三去杭州出差", NOW)
        chat.append("c1", "user", "杭州天气怎么样", NOW + 1000)
        // 4B 实测会传「出差 杭州」这种空格串：必须拆词 OR，且同时命中的排前面
        val out = registry.call("recall_chat", "{\"query\":\"出差 杭州\"}")
        assertTrue(out.contains("杭州出差"), out)
        assertTrue(out.contains("杭州天气"), out)
        assertTrue(out.indexOf("杭州出差") < out.indexOf("杭州天气"), "双词命中应排前：$out")
        val both = registry.call("recall_chat", "{\"query\":\"出差、杭州\"}")
        assertTrue(both.contains("杭州出差"), both)
    }

    @Test
    fun recallChatVagueQueryFallsBackToRecent() = runBlocking {
        chat.append("c1", "user", "我下周三去杭州出差", NOW)
        val out = registry.call("recall_chat", "{\"query\":\"之前\"}")
        assertTrue(out.contains("太笼统"), out)
        assertTrue(out.contains("下周三去杭州出差"), "全虚词应回退最近对话：$out")
    }

    @Test
    fun recallChatEmptyIsClear() = runBlocking {
        val out = registry.call("recall_chat", "{\"query\":\"不存在的词\"}")
        assertTrue(out.startsWith("没有找到含「不存在的词」的历史消息"), out)
        assertTrue(out.contains("不要编造"), out)
    }

    private companion object {
        /** 2026-12-13 14:23:05 Asia/Shanghai。 */
        val NOW: Long = LocalDateTime(2026, 12, 13, 14, 23, 5).toInstant(TimeZone.of("Asia/Shanghai")).toEpochMilliseconds()
    }
}
