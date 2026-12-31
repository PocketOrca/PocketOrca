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
 * 无 tool_calls 则结束。护栏：MAX_ROUNDS=16 / StuckDetector 卡死检测（D1-T2）/ 停止在轮间与逐个工具间检查。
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
        /** P0-1：App 侧确定性算出的算式结果（没有则为 null）。 */
        val calcHit: com.pocketorca.bot.core.memo.ActionIntent.CalcHit? = null,
        /** P1-4：上下文窗口 token；<=0 不裁剪。 */
        val ctxTokens: Int = 0,
        /** P0-2(1214)：记忆注入作用域（会话 cid）；冻结块按 cid 分管。 */
        val scopeKey: String = "main",
        /** D1-T5：循环开始前已确定性完成的工具（如 WriteIntent 直写 remember）→ 动作断言可见，不误判谎报。 */
        val preSatisfied: Set<String> = emptySet(),
        /** vc60：write_article 兜底——4B 常只输出正文不调 save_artifact；本轮回调把正文存成产物，
         *  返回工具回执串（已保存：标题（artifact:N #hash））；未命中该技能时传 null。 */
        val articleFallback: (suspend (String) -> String?)? = null,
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
                    AgentLoopRunner(
                        req.url, req.body, req.bearer, session, llm, tools, memory, listener,
                        preCalc = req.calcHit, ctxTokens = req.ctxTokens, scopeKey = req.scopeKey,
                        preSatisfied = req.preSatisfied, articleFallback = req.articleFallback,
                    ).execute()
                } else {
                    PlainChatRunner(req.url, req.body, req.bearer, session, llm, memory, listener, scopeKey = req.scopeKey).run()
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
    /** P0-1：App 侧确定性算出的结果（用户提问里有算式时）。模型没调 calc 时用它校验终答。 */
    private val preCalc: com.pocketorca.bot.core.memo.ActionIntent.CalcHit? = null,
    /** P1-4：上下文窗口（token）；<=0 不裁剪。 */
    private val ctxTokens: Int = 0,
    /** P0-2(1214)：记忆注入作用域（会话 cid）。 */
    private val scopeKey: String = "main",
    /** D1-T2：卡死检测器（阈值可注入测试）。 */
    private val stuckDetector: StuckDetector = StuckDetector(),
    /** D1-T5：循环前已确定性完成的工具名 → successTools 初始集合（动作断言可见）。 */
    preSatisfied: Set<String> = emptySet(),
    /** D1-T3：硬预算（工具调用数/时长/token；每项可关）。 */
    private val budget: RunBudget = RunBudget(),
    /** D1-T3：可注入时钟（wall_ms 预算测试用，测试不许 sleep）。 */
    private val clock: () -> Long = { nowMs() },
    /** vc60：write_article 兜底落盘（见 AgentApi.Request.articleFallback）。 */
    private val articleFallback: (suspend (String) -> String?)? = null,
) {

    /** vc60：本轮是否已由系统兜底落盘（防止 auditFinal 与 done 两处重复落盘）。 */
    private var articleAutoSaved = false

    /** D1-T2：卡死检测（替换旧 lastCallSig/sameCallStreak/strikeMap「连续同参」熔断）。 */

    /** 最近一轮模型正文（熔断/上限提前收工时用于动作断言）。 */
    private var lastAnswer = ""

    /** P0-1：本轮（整次 run）成功执行过的工具名，供动作断言校验；D1-T5：以 preSatisfied 初始化。 */
    private val successTools = LinkedHashSet(preSatisfied)

    /** P2-2：本次 run 已发过的 tool_call id（缺失时本地生成，重复时加轮次后缀）。 */
    private val usedCallIds = HashSet<String>()
    private var localIdSeq = 0

    suspend fun execute() {
        val t0 = clock()
        var tok = 0
        var lastPrompt = 0
        var toolCalls = 0
        var roundsUsed = 0
        // vc46：tool_call_id → 工具名（跨轮累积，注入预算豁免判定用）
        val toolNames = HashMap<String, String>()
        try {
            val root = parseJson(bodyJson) as? JObj
            val messages = root?.optJSONArray("messages") ?: JArr()
            val userText = lastUserText(messages)
            // D1-T3：轮数 = 旧 maxRounds 与 budget.maxRounds 取小（测试兼容）
            val rounds = minOf(maxRounds, budget.maxRounds)
            for (round in 0 until rounds) {
                if (session?.aborted == true) {
                    done(200, "{\"aborted\":true}")
                    return
                }
                roundsUsed = round + 1
                // D1-T3：轮开始硬预算检查（时长 / token）；超限走状态行收工，不进正文
                budget.checkWall(clock() - t0)?.let { dim ->
                    emitTool("⟡ 已触发预算上限：" + dim)
                    auditFinal(lastAnswer, userText)
                    done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
                    return
                }
                budget.checkTokens(tok + maxOf(lastPrompt, 0))?.let { dim ->
                    emitTool("⟡ 已触发预算上限：" + dim)
                    auditFinal(lastAnswer, userText)
                    done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
                    return
                }
                // P1-4 + D1-T4：先瘦工具历史，再注入记忆，最后按窗口裁剪——
                // 注入块必须参与预算计算（旧顺序 inject 在 trim 之后，注入块不计入预算）
                AgentLoop.compactToolHistory(messages)
                memory?.inject(messages, scopeKey)
                // M5：注入类（memo 块/历史窗口/产物回读/技能）合计 ≤INJECT_BUDGET(2000) tok，超了按优先级裁
                // vc48 修正：exemptToolIds 语义=不计入预算的 id，须放「非回读」工具（web_search 等）；
                // vc47 曾传反（只放 readback），搜索结果照旧被 950 预算裁毁（真机 GLM PS5 复测实锤）
                val exemptToolIds = ContextBudget.nonReadbackToolIds(toolNames)
                val freed = ContextBudget.fitInjections(messages, exemptToolIds = exemptToolIds)
                if (freed > 0) emitTool("⟡ 注入合计超 " + ContextBudget.INJECT_BUDGET + " tok，已按优先级裁剪（释放 " + freed + " tok）")
                if (ctxTokens > 0) {
                    val omitted = ContextBudget.trim(messages, ctxTokens)
                    if (omitted > 0) emitTool("⟡ 上下文已裁剪：省略 $omitted 轮早期对话")
                }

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
                if (r.content.isNotEmpty()) lastAnswer = r.content.toString()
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
                    auditFinal(r.content.toString(), userText)
                    done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
                    return
                }

                val asst = JObj()
                asst.put("role", "assistant")
                if (r.content.isNotEmpty()) asst.put("content", r.content.toString())
                for (i in r.toolCalls.indices) {
                    val tc = r.toolCalls[i]
                    tc.put("id", normalizeCallId(tc.optString("id", ""), round))
                }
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
                    // vc46：tool_call_id → 工具名映射（注入预算豁免回读类工具结果用）
                    toolNames[tc.optString("id", "")] = name
                    val argsRaw = fn?.optString("arguments", "{}") ?: "{}"
                    val args = try {
                        parseJson(if (argsRaw.isEmpty()) "{}" else argsRaw) as? JObj ?: JObj()
                    } catch (_: Throwable) {
                        JObj()
                    }

                    // D1-T3：每个工具调用前硬预算检查
                    budget.checkToolCalls(toolCalls)?.let { dim ->
                        emitTool("⟡ 已触发预算上限：" + dim)
                        auditFinal(lastAnswer, userText)
                        done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
                        return
                    }
                    // vc51：JsonText.quote 复刻 org.json 会把 / 转义成 \/，显示层还原（工具实际收到的是解析后的干净 URL）
                    emitTool("⟡ " + name + "(" + clip(args.toString().replace("\\/", "/"), 80) + ")")
                    toolCalls++

                    // D1-T2：StuckDetector 卡死判定（替换旧「同参连拦 2 次」熔断；覆盖交替 A/B 绕过）
                    when (val v = stuckDetector.beforeCall(name, argsRaw)) {
                        is StuckDetector.Verdict.Stuck -> {
                            emitTool("⟡ 检测到重复循环：" + v.reason + "，停止工具循环。")
                            auditFinal(lastAnswer, userText)
                            done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
                            return
                        }
                        is StuckDetector.Verdict.RepeatBlocked -> {
                            // 回放上次 observation 并标注；回放仍须 record 计数（8T 复核补钉）
                            emitTool("⟡ " + name + " — 重复调用，复用上次结果")
                            messages.put(toolMsg(tc.optString("id", ""), v.replayText + "（重复调用，复用上次结果）"))
                            stuckDetector.record(name, argsRaw, v.replayText)
                            continue
                        }
                        StuckDetector.Verdict.Ok -> {}
                    }

                    var slim: String
                    if (tools == null) {
                        slim = AgentLoop.evidence("{\"ok\":false,\"error\":\"工具端口未配置\"}", name)
                    } else {
                        slim = AgentLoop.evidence(tools.call(name, args.toString()), name)
                        // 模块 D：失败自动重试 1 次（同工具同参，只重试一次）；P2-1 只重试幂等工具
                        if (retryOnFailure && AgentLoop.isRetryable(name) && AgentLoop.isToolFailure(slim)) {
                            emitTool("⟡ " + name + " 失败，自动重试一次")
                            slim = AgentLoop.evidence(tools.call(name, args.toString()), name)
                            if (AgentLoop.isToolFailure(slim)) {
                                slim += "（已自动重试 1 次仍失败，不要重复调用，直接用现有信息回答或如实告诉用户。）"
                            }
                        }
                    }
                    if (!AgentLoop.isToolFailure(slim)) successTools.add(name)
                    messages.put(toolMsg(tc.optString("id", ""), slim))
                    // D1-T2：真执行后照常计数 + 交替判定（record 返回 Stuck 立即停）
                    stuckDetector.record(name, argsRaw, slim)?.let { v ->
                        emitTool("⟡ 检测到重复循环：" + v.reason + "，停止工具循环。")
                        auditFinal(lastAnswer, userText)
                        done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
                        return
                    }
                }
            }
            emitTool("⟡ 已到工具轮数上限（" + rounds + " 轮），停止调用工具。")
            auditFinal(lastAnswer, userText)
            done(200, stats(tok, t0, lastPrompt, toolCalls, roundsUsed))
        } catch (e: Throwable) {
            done(-1, "{\"error\":\"" + jesc(if (e.message != null) e::class.simpleName + ": " + e.message else e::class.simpleName) + "\"}")
        }
    }

    /**
     * P0-1 终答校验：动作断言（谎报写入）+ 本地计算结果校正。
     * 只在本轮结束时调一次；确认（successTools）在整个 run 内累计。
     */
    private suspend fun auditFinal(content: String, userText: String) {
        if (content.isEmpty()) return
        val lie = try {
            AssertionAudit.audit(content, successTools, userText)
        } catch (_: Throwable) {
            null
        }
        if (lie != null) {
            // vc60：write_article 兜底——宣称已保存但没调 save_artifact 时，先把正文交给系统落盘再说，
            // 落盘失败才走原来的「请重新保存」更正。
            val canFallback = articleFallback != null && "save_artifact" in lie.expectedTools &&
                "save_artifact" !in successTools && !articleAutoSaved
            val ptr = if (canFallback) try {
                articleFallback?.invoke(content)
            } catch (_: Throwable) {
                null
            } else null
            if (ptr != null) {
                articleAutoSaved = true
                successTools.add("save_artifact")
                emitTool("⚠ 模型宣称「" + lie.claim + "」但本轮没有对应的成功调用，已由系统自动落盘")
                emitTool("⟡ save_artifact（自动落盘）-> " + clip(ptr, 90))
                emit("\n\n（更正：刚才说「" + lie.claim + "」时正文还没有落盘，系统现已把正文保存：$ptr）")
            } else {
                correctLie(lie)
            }
        }
        val pc = preCalc
        if (pc != null && "calc" !in successTools && !content.contains(pc.value)) {
            emit("\n\n（本地计算：${pc.expr} = ${pc.value}）")
            emitTool("⟡ 数值由本地计算 ${pc.expr} = ${pc.value}")
        }
    }

    private suspend fun correctLie(lie: AssertionAudit.Lie) {
        emitTool("⚠ 模型宣称「${lie.claim}」但本轮没有对应的成功调用，已更正")
        var ok = false
        val tool = lie.catchUpTool
        val args = lie.catchUpArgs
        if (tool != null && args != null && tools != null) {
            val out = try {
                tools.call(tool, args)
            } catch (t: Throwable) {
                "工具「$tool」执行出错：" + (t.message ?: t::class.simpleName)
            }
            ok = !AgentLoop.isToolFailure(out)
            emitTool("⟡ $tool（补执行）-> " + clip(out, 80))
            if (ok) successTools.add(tool)
        }
        val text = lie.catchUpText
        // M4：产物保存无法确定性补写（正文要模型重出）→ 如实更正并提示重新保存
        val artifactLie = "save_artifact" in lie.expectedTools
        val msg = if (ok && text != null)
            "\n\n（更正：刚才说「${lie.claim}」不准确，实际刚才没有执行保存。现在已经补写成功：$text）"
        else if (artifactLie)
            "\n\n（更正：刚才说「${lie.claim}」不准确，实际没有保存成功：正文没有落成产物。请让我重新保存一次，我再用 save_artifact 存。）"
        else
            "\n\n（更正：刚才说「${lie.claim}」不准确，实际没有保存成功。请再发一次，或到便签里确认。）"
        emit(msg)
    }

    /** 本轮用户原话：最后一条未被注入块占据的 user 消息。 */
    private fun lastUserText(messages: JArr): String {
        for (i in messages.length() - 1 downTo 0) {
            val m = messages.optJSONObject(i) ?: continue
            if (m.optString("role", "") != "user") continue
            val c = m.optString("content", "")
            if (c.startsWith("【系统注入·")) continue
            return c
        }
        return ""
    }

    /** P2-2：id 缺失时本地生成，跨轮/同轮重复时追加后缀（assistant 与 tool 两侧同步）。 */
    private fun normalizeCallId(id: String, round: Int): String {
        var nid = id
        if (nid.isEmpty()) nid = "call_local_" + (++localIdSeq)
        else if (nid in usedCallIds) nid = nid + "_r" + round
        while (nid in usedCallIds) nid = nid + "_"
        usedCallIds.add(nid)
        return nid
    }

    private fun toolMsg(id: String?, content: String): JObj {
        val m = JObj()
        m.put("role", "tool")
        m.put("tool_call_id", id ?: "")
        m.put("content", content)
        return m
    }

    private fun stats(tok: Int, t0: Long, promptTok: Int, toolCalls: Int, rounds: Int): String {
        val sb = StringBuilder()
        sb.append("{\"completion_tokens\":").append(tok)
            .append(",\"total_ms\":").append(clock() - t0)
            .append(",\"tool_calls\":").append(toolCalls)
            .append(",\"rounds\":").append(rounds)
            .append(",\"wall_ms\":").append(clock() - t0)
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

    private suspend fun done(status: Int, statsJson: String) {
        // vc60：write_article 兜底——正文写完但模型一次 save_artifact 都没调（4B 实测 2/2）
        // → 系统把正文落成产物并补回执，不让用户以为写了却没有产物。中断（已停止）不代存。
        val fb = articleFallback
        if (status == 200 && fb != null && !articleAutoSaved && "save_artifact" !in successTools &&
            lastAnswer.isNotEmpty() && !lastAnswer.contains("artifact:") && !statsJson.contains("\"aborted\":true")
        ) {
            val ptr = try {
                fb.invoke(lastAnswer)
            } catch (_: Throwable) {
                null
            }
            if (ptr != null) {
                articleAutoSaved = true
                successTools.add("save_artifact")
                emitTool("⟡ save_artifact（自动落盘）-> " + clip(ptr, 90))
                emit("\n\n" + ptr)
            }
        }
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
    /** P0-2(1214)：记忆注入作用域（会话 cid）。 */
    private val scopeKey: String = "main",
) {

    suspend fun run() {
        val t0 = nowMs()
        var sendBody = body
        if (memory != null) {
            sendBody = try {
                memory.injectBody(body, scopeKey)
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
