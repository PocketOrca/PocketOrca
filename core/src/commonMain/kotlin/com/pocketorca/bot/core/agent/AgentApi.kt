package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * D 组：Agent 模块的进程内入口（旧 AgentApi.java 107 + AgentLoop 255 + PlainChatRunner 73）。
 *
 * 形态：请求(stream:true, tools) → 拼装 delta.tool_calls → finish_reason=tool_calls 时
 * 逐个 [ToolPort.call] → 追加 assistant(tool_calls) + tool(tool_call_id, content) → 下一轮；
 * 无 tool_calls 则结束。护栏：MAX_ROUNDS=16 / 同工具同参连续 2 次熔断 / 停止在轮间与逐个工具间检查。
 *
 * 偏差（记 docs/BC-4-NOTE.md）：
 *  - 旧实现 new Thread(job).start()；新实现由调用方给 scope（Android 侧 Dispatchers.IO），
 *    「一次请求一个会话」的语义不变；
 *  - 旧 PlainChatRunner 异常时线程静默死亡（listener 不回调）；新实现兜底回调 -1，
 *    失败必须报失败（红线），这是唯一有意加强的行为。
 */
class AgentApi(
    private val llm: LlmPort,
    private val tools: ToolPort? = null,
    private val memory: MemoryPort? = null,
) {

    /** 对外统一回调：纯聊只用 onChunk/onReasoning/onDone，工具循环额外用 onTool。 */
    interface Listener {
        fun onChunk(text: String)
        fun onReasoning(text: String)
        fun onTool(line: String)
        fun onDone(status: String, statsJson: String)
    }

    class Request(
        val url: String,
        val body: String,
        val bearer: String? = null,
        val tools: Boolean = false,
        val threadName: String? = null,
    )

    /** 把 LLM 增量转发到 Listener。 */
    class SinkBridge(private val listener: Listener?) : Sink {
        override fun onDelta(text: String) {
            listener?.onChunk(text)
        }

        override fun onReasoning(text: String) {
            listener?.onReasoning(text)
        }
    }

    /** 起一次请求，返回会话句柄供 abort（abort 立即断开在途连接）。 */
    fun start(scope: CoroutineScope, req: Request, listener: Listener?): AgentSession {
        val session = AgentSession()
        session.beginAttempt()
        scope.launch {
            try {
                if (req.tools) {
                    AgentLoopRunner(req.url, req.body, req.bearer, session, llm, tools, memory, listener).execute()
                } else {
                    PlainChatRunner(req.url, req.body, req.bearer, session, llm, memory, listener).run()
                }
            } catch (t: Throwable) {
                listener?.onDone("-1", "{\"error\":\"" + jesc(t::class.simpleName + ": " + t.message) + "\"}")
            }
        }
        return session
    }

    fun abort(session: AgentSession?) {
        session?.abort()
    }
}

/** 工具循环（旧 AgentLoop.execute 逐条对齐）。 */
class AgentLoopRunner(
    private val url: String,
    private val bodyJson: String,
    private val bearer: String?,
    private val session: AgentSession?,
    private val llm: LlmPort,
    private val tools: ToolPort?,
    private val memory: MemoryPort?,
    private val listener: AgentApi.Listener?,
    /** 模块 D：工具失败自动重试 1 次（BRIEF 要求）。golden 对拍旧实现语义时传 false。 */
    private val retryOnFailure: Boolean = true,
    /** 轮数上限；默认 [AgentLoop.MAX_ROUNDS]，仅测试注入小值。 */
    private val maxRounds: Int = AgentLoop.MAX_ROUNDS,
) {

    private var lastCallSig: String? = null
    private var sameCallStreak = 0

    suspend fun execute() {
        val t0 = nowMs()
        var tok = 0
        var lastPrompt = 0
        try {
            val root = parseJson(bodyJson) as? JObj
            val messages = root?.optJSONArray("messages") ?: JArr()
            for (round in 0 until maxRounds) {
                if (session?.aborted == true) {
                    done(200, "{\"aborted\":true}")
                    return
                }
                AgentLoop.compactToolHistory(messages)
                memory?.inject(messages)

                val body: String = try {
                    val j = parseJson(bodyJson) as? JObj ?: JObj()
                    j.put("messages", messages)
                    j.toString()
                } catch (t: Throwable) {
                    done(400, "{\"error\":\"" + jesc("body 重建失败: " + t.message) + "\"}")
                    return
                }

                val r = llm.stream(
                    LlmCall(url, body, bearer, AgentLoop.READ_MS, 1200, "chatAgent", false, true),
                    session, AgentApi.SinkBridge(listener),
                )
                tok += r.tokens
                if (r.promptTokens > 0) lastPrompt = r.promptTokens
                if (session?.aborted == true) {
                    done(200, "{\"aborted\":true}")
                    return
                }
                if (r.reasoning.isNotEmpty()) emitReasoning(r.reasoning.toString())
                if (r.error != null) {
                    done(r.status, "{\"error\":\"" + jesc(r.error) + "\"}")
                    return
                }
                if (r.toolCalls.isEmpty()) {
                    done(200, stats(tok, t0, lastPrompt))
                    return
                }

                val asst = JObj()
                asst.put("role", "assistant")
                if (r.content.isNotEmpty()) asst.put("content", r.content.toString())
                val tcs = JArr()
                for (c in r.toolCalls) tcs.put(c)
                asst.put("tool_calls", tcs)
                messages.put(asst)

                for (i in r.toolCalls.indices) {
                    if (session?.aborted == true) {
                        done(200, "{\"aborted\":true}")
                        return
                    }
                    val tc = r.toolCalls[i]
                    val fn = tc.optJSONObject("function")
                    val name = fn?.optString("name", "") ?: ""
                    val argsRaw = fn?.optString("arguments", "{}") ?: "{}"
                    val args = try {
                        parseJson(if (argsRaw.isEmpty()) "{}" else argsRaw) as? JObj ?: JObj()
                    } catch (_: Throwable) {
                        JObj()
                    }

                    emitTool("⟡ " + name + "(" + clip(args.toString(), 80) + ")")

                    // 熔断：同工具同参连续 2 次
                    if (sameCall(name, args)) {
                        val msg = "工具调用重复熔断：同一工具同一参数连续第二次，停止执行。请直接用已有信息回答，或换一种做法。"
                        messages.put(toolMsg(tc.optString("id", ""), msg))
                        emitTool("⟡ " + name + " — " + msg)
                        continue
                    }

                    var slim: String
                    if (tools == null) {
                        slim = AgentLoop.evidence("{\"ok\":false,\"error\":\"工具端口未配置\"}", name)
                    } else {
                        slim = AgentLoop.evidence(tools.call(name, args.toString()), name)
                        // 模块 D：失败自动重试 1 次（同工具同参，只重试一次）
                        if (retryOnFailure && AgentLoop.isToolFailure(slim)) {
                            emitTool("⟡ " + name + " 失败，自动重试一次")
                            slim = AgentLoop.evidence(tools.call(name, args.toString()), name)
                            if (AgentLoop.isToolFailure(slim)) {
                                slim += "（已自动重试 1 次仍失败，不要重复调用，直接用现有信息回答或如实告诉用户。）"
                            }
                        }
                    }
                    messages.put(toolMsg(tc.optString("id", ""), slim))
                }
            }
            emit("工具循环已达上限 " + maxRounds + " 轮，停止。请基于已有信息回答。")
            done(200, stats(tok, t0, lastPrompt))
        } catch (e: Throwable) {
            done(-1, "{\"error\":\"" + jesc(if (e.message != null) e::class.simpleName + ": " + e.message else e::class.simpleName) + "\"}")
        }
    }

    private fun sameCall(name: String, args: JObj): Boolean {
        val sig = name + "?" + args.toString()
        if (sig == lastCallSig) sameCallStreak++ else {
            lastCallSig = sig
            sameCallStreak = 0
        }
        return sameCallStreak >= 1
    }

    private fun toolMsg(id: String?, content: String): JObj {
        val m = JObj()
        m.put("role", "tool")
        m.put("tool_call_id", id ?: "")
        m.put("content", content)
        return m
    }

    private fun stats(tok: Int, t0: Long, promptTok: Int): String {
        val sb = StringBuilder()
        sb.append("{\"completion_tokens\":").append(tok)
            .append(",\"total_ms\":").append(nowMs() - t0)
        if (promptTok > 0) sb.append(",\"prompt_tokens\":").append(promptTok)
        return sb.append('}').toString()
    }

    private fun emit(js: String) {
        listener?.onChunk(js)
    }

    private fun emitReasoning(js: String) {
        listener?.onReasoning(js)
    }

    private fun emitTool(line: String) {
        listener?.onTool(line)
    }

    private fun done(status: Int, statsJson: String) {
        listener?.onDone(status.toString(), statsJson)
    }
}

/** 纯聊路径（tools 关闭时的一次流式请求，旧 PlainChatRunner 口径）。 */
class PlainChatRunner(
    private val url: String,
    private val body: String,
    private val bearer: String?,
    private val session: AgentSession?,
    private val llm: LlmPort,
    private val memory: MemoryPort?,
    private val listener: AgentApi.Listener?,
) {

    suspend fun run() {
        val t0 = nowMs()
        var sendBody = body
        if (memory != null) {
            sendBody = try {
                memory.injectBody(body)
            } catch (_: Throwable) {
                body
            }
        }
        val r = llm.stream(
            LlmCall(url, sendBody, bearer, READ_MS, ERR_CLIP, "chatSSE", true, false),
            session, AgentApi.SinkBridge(listener),
        )
        if (r.error != null) {
            done(r.status, "{\"error\":\"" + jesc(r.error) + "\"}")
            return
        }
        var stats = r.statsJson ?: ""
        if (stats.length <= 2 && r.pieces > 0) {
            stats = "{\"completion_tokens\":" + r.pieces +
                ",\"total_ms\":" + (nowMs() - t0) +
                ",\"first_token_ms\":" + maxOf(0L, r.firstTokMs) + '}'
        }
        done(200, SseParse.withAborted(stats, session?.aborted == true) ?: stats)
    }

    private fun done(status: Int, statsJson: String) {
        listener?.onDone(status.toString(), statsJson)
    }

    private companion object {
        const val READ_MS = 960000
        const val ERR_CLIP = 400
    }
}

private fun jesc(s: String?): String =
    if (s == null) "" else s.replace("\\", "\\\\").replace("\"", "\\\"")

private fun clip(s: String?, max: Int): String {
    if (s == null) return ""
    return if (s.length <= max) s else s.substring(0, max) + "…"
}
