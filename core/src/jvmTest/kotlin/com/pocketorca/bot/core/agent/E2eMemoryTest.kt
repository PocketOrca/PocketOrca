package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.memo.ChatStore
import com.pocketorca.bot.core.memo.MemoPort
import com.pocketorca.bot.core.memo.MemoStore
import com.pocketorca.bot.core.memo.RecentChat
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.pocketorca.bot.core.tools.BuiltinTools
import com.pocketorca.bot.core.tools.ToolRegistry
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.TimeZone

/**
 * BC-6 端到端：冷启 → 对话 → 调工具 → 重启 → 跨会话问旧事。
 *
 * 这不是 golden 对拍（行为已在 BC-2..BC-5 逐类钉死），而是**装配链**验证：
 * 同样的组装方式（Db + 文件层 + 五个工具 + AgentLoop + MemoPort + RecentChat），
 * 第一次对话用 remember 写事实、说话落原文层；**关库重开**（模拟 App 重启）后，
 * 新会话仅凭「历史注入 / recall_chat / 事实命中」就能答出旧事。
 *
 * 同时现场取证 hits/resident 不再依赖旧 LLM 侧数字：
 *  - 注入块由新 MemoStore.buildFor 现算，块内含「杭州」命中行；
 *  - facts 表 hits 计数由 markHits 现算递增；
 *  - 常驻候选 residentLines 由 FactStore.resident 现算。
 */
class E2eMemoryTest {

    private val tz = TimeZone.of("Asia/Shanghai")

    /** 固定时钟：2026-12-13 10:00 CST（注入块 [今天]、衰减判据都吃它）。 */
    private val nowMs = kotlinx.datetime.Instant.parse("2026-12-13T02:00:00Z").toEpochMilliseconds()

    @org.junit.Before
    fun pinTimeZone() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
    }

    private class Env(dir: File, path: String, now: () -> Long) {
        val db: Db = createJvmDb(path)
        val files = FileMemoFiles(File(dir, "memo"))
        val store = MemoStore(files, MapFlagStore(), db, now)
        val chat = ChatStore(db)
        val registry = ToolRegistry(BuiltinTools.all(files, store.facts(), chat, now, TimeZone.of("Asia/Shanghai")))
        val memo = MemoPort(store)
        fun close() = db.close()
    }

    private fun sse(vararg events: String): String =
        events.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

    private fun toolCallSse(id: String, name: String, args: String): String {
        val esc = args.replace("\\", "\\\\").replace("\"", "\\\"")
        return sse(
            "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"$id\",\"type\":\"function\",\"function\":{\"name\":\"$name\",\"arguments\":\"$esc\"}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"completion_tokens\":9,\"prompt_tokens\":80}}",
        )
    }

    private fun textSse(text: String, finish: String = "stop"): String = sse(
        "{\"choices\":[{\"delta\":{\"content\":\"${text.replace("\"", "\\\"")}\"}}]}",
        "{\"choices\":[{\"delta\":{},\"finish_reason\":\"$finish\"}],\"usage\":{\"completion_tokens\":12,\"prompt_tokens\":90}}",
    )

    private class RunResult(
        val chunks: String,
        val toolLines: List<String>,
        val status: String,
        val requests: List<String>,
        val toolResults: List<String>,
    )

    /**
     * 跑一轮完整会话：body = 历史消息 + 可选 RecentChat 注入块（与 AgentChatService.stream 同形态）。
     */
    private fun runSession(
        env: Env,
        history: List<Pair<String, String>>,
        cid: String?,
        scripted: List<String>,
    ): RunResult {
        val responses = ArrayDeque(scripted)
        val requests = CopyOnWriteArrayList<String>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/chat/completions") { ex ->
            try {
                requests += ex.requestBody.readBytes().toString(Charsets.UTF_8)
                val body = (if (responses.isEmpty()) textSse("…") else responses.removeFirst())
                    .toByteArray(Charsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.write(body)
            } finally {
                ex.close()
            }
        }
        srv.start()

        val sb = StringBuilder()
        val toolLines = mutableListOf<String>()
        val toolResults = mutableListOf<String>()
        var status = "<none>"
        val listener = object : AgentApi.Listener {
            override fun onChunk(text: String) { sb.append(text) }
            override fun onReasoning(text: String) {}
            override fun onTool(line: String) { toolLines += line }
            override fun onDone(s: String, statsJson: String) { status = s }
        }
        val tools = object : ToolPort {
            override suspend fun call(name: String, argsJson: String): String {
                val out = env.registry.call(name, argsJson)
                toolResults += out
                return out
            }
        }

        val msgs = JArr()
        for ((role, text) in history) msgs.put(JObj().put("role", role).put("content", text))
        // 与生产一致：跨会话近期原文作为独立 user 消息追加在问题之后
        RecentChat.build(env.chat.all(), cid, tz)?.let { msgs.put(JObj().put("role", "user").put("content", it)) }
        val body = JObj().put("model", "qwen-test").put("stream", true)
            .put("messages", msgs).put("tools", env.registry.toolsJson()).toString()

        val client = newKtorClient()
        try {
            runBlocking {
                AgentLoopRunner(
                    url = "http://127.0.0.1:${srv.address.port}/v1/chat/completions",
                    bodyJson = body,
                    bearer = null,
                    session = AgentSession(),
                    llm = KtorLlmPort(client),
                    tools = tools,
                    memory = env.memo,
                    listener = listener,
                ).execute()
            }
        } finally {
            client.close()
            srv.stop(0)
        }
        return RunResult(sb.toString(), toolLines, status, requests, toolResults)
    }

    private fun cst(ms: Long) = ms

    @Test
    fun coldStartChatToolCallRestartThenCrossSessionRecall() {
        val dir = Files.createTempDirectory("bot-e2e").toFile()
        val dbPath = File(dir, "bot.db").absolutePath
        val now = { nowMs }

        /* ---------- 第一次会话（冷启）：问一句需要记的事，模型调 remember ---------- */
        val env = Env(dir, dbPath, now)
        val q1 = "帮我记一下：我下周三去杭州出差"
        val r1 = runSession(
            env,
            history = listOf("user" to q1),
            cid = "a1",
            scripted = listOf(
                toolCallSse("call_1", "remember", "{\"content\":\"我下周三去杭州出差\"}"),
                textSse("好的，记住了：你下周三要去杭州出差。"),
            ),
        )
        assertEquals("200", r1.status, "第一次会话 done 状态")
        assertEquals(2, r1.requests.size, "工具循环应发两轮请求")
        assertTrue(r1.toolResults.single().contains("已记住"), "remember 工具结果：${r1.toolResults}")
        assertTrue(r1.chunks.contains("杭州"), "最终回答：${r1.chunks}")

        // 工具确实写了事实层，命中计数现算递增
        val factLine = env.store.facts().activeLines().single { it.contains("杭州") }
        assertTrue(factLine.contains("我下周三去杭州出差"), "事实行：$factLine")
        val row1 = env.store.facts().activeRows().single { it.id.isNotEmpty() && it.value?.contains("杭州") == true }
        assertTrue(row1.hits >= 1, "hits 应现算递增：${row1.hits}")

        // 注入块确实进了请求（[今天] 行由 MemoPort 每轮保证）
        assertTrue(r1.requests[1].contains("今天"), "第二轮请求应带注入块：\n${r1.requests[1]}")
        // M1(1215) 行为变更：带时间词的陈述句归情景层（episode），[经历] 段注入（原 note 容器）
        assertTrue(
            env.store.episodeLines().any { it.contains("杭州") },
            "情景行：${env.store.episodeLines()}",
        )
        assertTrue(
            env.store.buildFor("杭州")?.text?.contains("杭州") == true,
            "注入块应含备忘命中：${env.store.buildFor("杭州")?.text}",
        )
        assertTrue(env.store.injectTokens() > 0, "noteInject 应回填 token 数")

        // 原文层落库（UI 的 onMessage 回调在真机做，这里按同一契约写）
        env.chat.append("a1", "user", q1, cst(nowMs))
        env.chat.append("a1", "assistant", r1.chunks, cst(nowMs + 1000))
        assertEquals(2L, env.chat.count(), "原文层应有两条消息")

        // 同会话换问题：命中集变化 → 块刷新（吹掉旧缓存），新块应含刚记的事实
        val q1b = "杭州那边现在冷不冷？"
        val r1b = runSession(
            env,
            history = listOf("user" to q1, "assistant" to r1.chunks, "user" to q1b),
            cid = "a1",
            scripted = listOf(textSse("杭州最近降温，记得带外套。")),
        )
        assertEquals("200", r1b.status)
        assertTrue(r1b.requests.first().contains("杭州"), "换问题后注入块应含命中行：\n${r1b.requests.first()}")
        val hitsA = runBlocking { env.memo.frozenHits() }
        assertTrue(hitsA.any { it.contains("杭州") }, "命中行：$hitsA")
        env.chat.append("a1", "user", q1b, cst(nowMs + 1500))
        env.chat.append("a1", "assistant", r1b.chunks, cst(nowMs + 2000))
        assertEquals(4L, env.chat.count())
        env.close()

        /* ---------- 重启：关库重开，全部进程内状态清空，只剩磁盘事实 ---------- */
        val env2 = Env(dir, dbPath, now)
        assertEquals(4L, env2.chat.count(), "重启后原文层不丢")
        assertTrue(env2.store.facts().activeLines().any { it.contains("杭州") }, "重启后事实不丢")

        // 「hits/resident 现算」：不依赖任何旧侧数字，直接从新实现算
        val rebuilt = env2.store.buildFor("出差")
        assertTrue(rebuilt != null && rebuilt.text.contains("杭州"), "buildFor 现算块应含杭州：${rebuilt?.text}")
        assertTrue(rebuilt!!.hits >= 1, "buildFor 命中行数：${rebuilt.hits}")

        /* ---------- 第二次会话（新 cid）：问旧事，应答对 ---------- */
        val q2 = "我之前说过去哪出差？"
        val r2 = runSession(
            env2,
            history = listOf("user" to q2),
            cid = "b1",
            scripted = listOf(
                toolCallSse("call_2", "recall_chat", "{\"query\":\"出差 杭州\"}"),
                textSse("你下周三要去杭州出差。"),
            ),
        )
        assertEquals("200", r2.status, "第二次会话 done 状态")

        // 1) 确定性检索前移：请求体里带跨会话原文块（不赌模型自觉调工具）
        val req1 = r2.requests.first()
        assertTrue(req1.contains("【系统注入·历史对话】"), "缺历史注入块：\n$req1")
        assertTrue(req1.contains("杭州"), "历史注入块应含旧消息：\n$req1")

        // 2) recall_chat 深查命中
        assertTrue(r2.toolResults.any { it.contains("杭州") }, "recall_chat 结果：${r2.toolResults}")
        assertTrue(r2.chunks.contains("杭州"), "最终回答：${r2.chunks}")

        // 3) 重启后的新进程同样现算注入与命中计数
        val stats = env2.store.fileListJson()
        assertTrue(stats.optInt0("inject_tok") > 0, "重启后 noteInject 应回填：$stats")
        // P0-1(1214)：常驻与备忘分流——这里整轮记住的是无结构句，验备忘计数（stats 备忘=note 数）
        assertTrue(
            stats.optInt0("resident") >= 1 || env2.store.noteLines().isNotEmpty() || env2.store.episodeLines().isNotEmpty(),
            "常驻/备忘/经历候选应 >=1：$stats 备忘=${env2.store.noteLines()} 经历=${env2.store.episodeLines()}",
        )
        val row2 = env2.store.facts().activeRows().single { it.value?.contains("杭州") == true }
        assertTrue(row2.hits >= 2, "第二次问旧事后 hits 应继续递增：${row2.hits}")

        // 4) 同会话原文落库后可跨会话检索（新消息同样进原文层）
        env2.chat.append("b1", "user", q2, cst(nowMs + 3000))
        env2.chat.append("b1", "assistant", r2.chunks, cst(nowMs + 4000))
        assertEquals(6L, env2.chat.count())
        env2.close()
    }
}

private fun JObj.optInt0(key: String): Int = (opt(key) as? Number)?.toInt() ?: 0
