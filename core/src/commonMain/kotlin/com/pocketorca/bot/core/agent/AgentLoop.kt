package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * D 组：工具循环（旧 AgentLoop.java 255 行）的常量与纯函数部分。
 *
 * 形态：请求(stream:true, tools) → 拼装 delta.tool_calls → finish_reason=tool_calls
 * 时逐个 ToolPort.call → 追加 assistant(tool_calls) + tool(tool_call_id, content) → 下一轮。
 * 护栏：MAX_ROUNDS=16；同工具同参连续 2 次熔断；停止在轮间与逐个工具间都检查。
 */
object AgentLoop {

    const val MAX_ROUNDS = 16
    const val MAX_TOOL_RESULT_CHARS = 1500

    /** 历史瘦身：只保留最近 TOOL_KEEP 条工具结果原文，更早的替换占位（防 16 轮爆 ctx）。 */
    const val TOOL_KEEP = 6
    const val TOOL_OMITTED = "[早期工具结果已省略，助手调用记录保留]"

    /** 工具循环的读超时（纯聊是 960s，见 PlainChatRunner）。 */
    const val READ_MS = 60000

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
        if (s.length > MAX_TOOL_RESULT_CHARS) {
            hint = if (tool != null && tool.startsWith("ui_"))
                " …[结果过长已截断，请改用 ui_tap 序号或缩小查询范围]"
            else " …[结果过长已截断]"
            s = s.substring(0, MAX_TOOL_RESULT_CHARS)
        }
        return s + hint
    }
}
