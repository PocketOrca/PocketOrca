package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * D 组：工具循环（旧 AgentLoop.java 255 行）的常量与纯函数部分。
 *
 * 形态：请求(stream:true, tools) → 拼装 delta.tool_calls → finish_reason=tool_calls
 * 时逐个 ToolPort.call → 追加 assistant(tool_calls) + tool(tool_call_id, content) → 下一轮。
 * 护栏：MAX_ROUNDS=16；StuckDetector 卡死检测（D1-T2，同参重复第 4 次停 / 失败 3 次停 / 交替判停）；停止在轮间与逐个工具间都检查。
 */
object AgentLoop {

    /**
     * 轮数上限。BRIEF-v0.1.0 定 3 轮，用户 1213 决定**保持 16**（记偏差，后续测试再优化）：
     * 4B 模型常在一轮里吐多个工具调用，3 轮在多工具串联（记账+算账）场景会顶到上限；
     * 真正防死循环靠同工具同参熔断。测试可用 [com.pocketorca.bot.core.agent.AgentLoopRunner] 的 maxRounds 注入。
     */
    const val MAX_ROUNDS = 16
    const val MAX_TOOL_RESULT_CHARS = 1500

    /** 工具结果「没内容」时的回读兜底：不许模型把空结果编成答案。 */
    const val EMPTY_RESULT = "（工具没有返回内容。不要编造结果，直接告诉用户没查到。）"

    /**
     * 工具失败判定（BRIEF 模块 D「失败自动重试 1 次」的触发口径）：
     * 与 ToolRegistry 的人话文案共用前缀——「工具「x」执行出错：」「工具不可用: 」「工具执行失败」。
     * 只认这三种固定前缀，避免把正常业务文案（如「没有找到便签」）误判成失败。
     */
    fun isToolFailure(text: String?): Boolean {
        val s = (text ?: "").trim()
        return s.startsWith("工具「") || s.startsWith("工具不可用:") || s.startsWith("工具执行失败")
    }

    /** 证据回读：瘦身后空串不可进上下文（空串=静默失败），落 [EMPTY_RESULT]。 */
    fun evidence(raw: String?, tool: String?): String {
        val s = slimResult(raw, tool)
        return if (s.trim().isEmpty()) EMPTY_RESULT else s
    }

    /**
     * P2-1：失败自动重试的资格（只有幂等、无副作用的工具）。
     * note/remember 是写操作：失败重试会翻倍写入（审计 P2 实据），一律不重试，直接如实报错。
     */
    private val RETRYABLE = setOf("now", "calc", "recall_chat")

    fun isRetryable(tool: String?): Boolean = tool != null && tool in RETRYABLE


    /** 历史瘦身：只保留最近 TOOL_KEEP 条工具结果原文，更早的替换占位（防 16 轮爆 ctx）。 */
    const val TOOL_KEEP = 6
    const val TOOL_OMITTED = "[早期工具结果已省略，助手调用记录保留]"

    /** vc48：搜索/抓取类工具结果单独放宽——通用 1500 字闸会把搜索材料削薄（≈1050 tok，
     *  也是 M5 注入预算当年被顶破的量级来源）。WebLookupTool 自身 BLOCK_BUDGET=10000 字，
     *  到模型只剩 1500 等于白做。本地窗口压力由 ContextBudget.trim 按轮次兜底。 */
    const val WEB_TOOL_RESULT_CHARS = 6000
    val WEB_RESULT_TOOLS = setOf("web_search", "web_research", "open_url")

    /** 工具循环的读超时（vc78g：60s→300s=5min，总超时 330s；纯聊是 960s，见 PlainChatRunner）。 */
    const val READ_MS = 300000

    /** 多轮工具历史瘦身（就地改写 messages 里的 tool 消息）。 */
    fun compactToolHistory(messages: JArr?) {
        try {
            if (messages == null) return
            var count = 0
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i)
                if (m != null && m.optString("role", "") == "tool") count++
            }
            var toOmit = count - TOOL_KEEP
            if (toOmit <= 0) return
            var i = 0
            while (i < messages.length() && toOmit > 0) {
                val m = messages.optJSONObject(i)
                i++
                if (m != null && m.optString("role", "") == "tool") {
                    m.put("content", TOOL_OMITTED)
                    toOmit--
                }
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * 工具结果瘦身：>1.5K 字符截断并提示；{"ok":false,"error":...} 转成人话；
     * MCP 风格 {"isError":true,"content":[...]} 也转人话。
     */
    fun slimResult(raw: String?, tool: String?): String {
        var s = (raw ?: "").trim()
        var hint = ""
        try {
            val o = parseJson(s) as? JObj
            if (o != null) {
                if (o.optBoolean("ok", true) && o.has("isError")) {
                    if (o.optBoolean("isError", false)) {
                        val ct = o.optJSONArray("content")
                        val msg = if (ct != null && ct.length() > 0)
                            ct.optJSONObject(0)?.optString("text", "") ?: "" else "工具执行失败"
                        s = "工具执行失败: " + msg
                    } else {
                        val ct = o.optJSONArray("content")
                        val sb = StringBuilder()
                        if (ct != null) {
                            for (i in 0 until ct.length()) {
                                val item = ct.optJSONObject(i) ?: continue
                                if (item.has("text")) sb.append(item.optString("text", ""))
                                else if (item.has("type") && item.optString("type") == "image")
                                    sb.append("[图片结果已略]")
                            }
                        }
                        s = if (sb.isNotEmpty()) sb.toString() else "{\"ok\":true}"
                    }
                } else if (!o.optBoolean("ok", true)) {
                    s = "工具不可用: " + o.optString("error", "未知原因") + "（MCP 服务可能未运行或工具未开通）"
                }
            }
        } catch (_: Throwable) {
            // 原样透传
        }
        val cap = if (tool != null && tool in WEB_RESULT_TOOLS) WEB_TOOL_RESULT_CHARS else MAX_TOOL_RESULT_CHARS
        if (s.length > cap) {
            hint = if (tool != null && tool.startsWith("ui_"))
                " …[结果过长已截断，请改用 ui_tap 序号或缩小查询范围]"
            else " …[结果过长已截断]"
            s = s.substring(0, cap)
        }
        return s + hint
    }
}
