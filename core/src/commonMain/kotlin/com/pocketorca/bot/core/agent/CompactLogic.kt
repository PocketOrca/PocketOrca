package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * D 组：对话级压缩的纯函数内核（旧 CompactLogic.java 223 行）。
 *
 * 口径：
 * - ctx 使用率 ≥ TRIGGER_PCT 触发，压缩后目标 ≤ TARGET_PCT；
 * - 保留最近 KEEP_TURNS 轮原文（切点必须落在 user 上）；
 * - 更早内容换成一条 system「[上下文摘要]」，摘要文本由调用方生成（本类只排版，不编造）。
 *
 * token 估算：中文 ≈ 0.7 tok/字，ASCII ≈ 1/3.5 tok/字符，每条消息 +4 开销。
 */
object CompactLogic {

    const val TRIGGER_PCT = 70
    const val TARGET_PCT = 45
    const val KEEP_TURNS = 4

    /** 摘要输入上限（字符）：超长会话只取头尾，防压缩请求本身爆 ctx。 */
    const val TRANSCRIPT_MAX = 12000

    /** 摘要请求留给模型的输出 token（与 CompactClient.summaryBody(...,600) 对齐）。 */
    const val SUMMARY_MAX_TOKENS = 600

    /** 窗口里给 chat 模板/采样的固定留白。 */
    const val CTX_MARGIN = 96

    const val SUMMARY_TAG = "[上下文摘要]"

    /** 单段文本的 token 估算。 */
    fun estTokens(s: String?): Int {
        if (s == null || s.isEmpty()) return 0
        var cjk = 0
        var other = 0
        for (i in s.indices) {
            val c = s[i]
            if (c.code <= 127) other++ else cjk++
        }
        return ceil(cjk * 0.7 + other / 3.5).toInt()
    }

    /** 整份 messages 的 token 估算（只算 user/assistant/system 的 content）。 */
    fun estTokens(messages: JArr?): Int {
        if (messages == null) return 0
        var sum = 0
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val role = m.optString("role", "")
            if (role != "user" && role != "assistant" && role != "system") continue
            sum += estTokens(m.optString("content", "")) + 4
        }
        return sum
    }

    /** 使用率百分比（ctx<=0 视为 0，不触发）。 */
    fun pct(usedTokens: Int, ctxTokens: Int): Int {
        if (ctxTokens <= 0) return 0
        return (usedTokens * 100.0 / ctxTokens).roundToInt()
    }

    fun needCompact(usedTokens: Int, ctxTokens: Int): Boolean =
        ctxTokens > 0 && pct(usedTokens, ctxTokens) >= TRIGGER_PCT

    /**
     * 压缩排版：`[上下文摘要]` system + 最近 KEEP_TURNS 轮原文。
     * 压缩后仍可能超 TARGET（最近 4 轮本身很长），此时不继续切——保留原文是硬要求。
     */
    fun compact(messages: JArr?, summary: String?): JArr {
        val out = JArr()
        if (messages == null) return out
        try {
            if (summary != null && summary.trim().isNotEmpty()) {
                val sys = JObj()
                sys.put("role", "system")
                sys.put("content", SUMMARY_TAG + "\n" + summary.trim())
                out.put(sys)
            }
            // 从末尾数第 KEEP_TURNS 个 user 的位置
            var users = 0
            var cut = 0 // 不足 KEEP_TURNS 轮时从头部全保留
            for (i in messages.length() - 1 downTo 0) {
                val m = messages.optJSONObject(i) ?: continue
                if (m.optString("role", "") == "user") {
                    users++
                    if (users >= KEEP_TURNS) {
                        cut = i
                        break
                    }
                }
            }
            for (i in cut until messages.length()) {
                val m = messages.optJSONObject(i) ?: continue
                val role = m.optString("role", "")
                if (role != "user" && role != "assistant") continue
                val one = JObj()
                one.put("role", role)
                one.put("content", m.optString("content", ""))
                out.put(one)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** 摘要请求最多可用的原文 token（窗口 − 输出预留 − 模板留白 − system 提示）。 */
    fun summaryBudget(ctxTokens: Int): Int {
        if (ctxTokens <= 0) return 0
        val b = ctxTokens - SUMMARY_MAX_TOKENS - CTX_MARGIN - estTokens(summarySystem()) - 16
        return if (b > 128) b else 128
    }

    /** 按 token 预算截断原文（头 40% + 尾 60%），保证摘要请求本身不超窗。 */
    fun transcript(messages: JArr?, maxTokens: Int): String {
        val s = transcript(messages)
        if (maxTokens <= 0 || estTokens(s) <= maxTokens) return s
        var lo = 0
        var hi = s.length
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (estTokens(cut(s, mid)) <= maxTokens) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return cut(s, best)
    }

    private fun cut(s: String, len: Int): String {
        if (len >= s.length) return s
        if (len <= 0) return ""
        val head = (len * 0.4).toInt()
        val tail = len - head
        if (tail <= 0) return s.substring(0, len)
        return s.substring(0, head) + "\n…[中间内容略]…\n" + s.substring(s.length - tail)
    }

    /**
     * 压缩排版 + 预算收敛。保留轮次先按 KEEP_TURNS，若仍超 maxTokens
     * （小窗口 4K 场景很常见），从最早一轮开始丢，至少留 1 轮原文。
     */
    fun compact(messages: JArr?, summary: String?, maxTokens: Int): JArr {
        val out = compact(messages, summary)
        if (maxTokens <= 0) return out
        while (estTokens(out) > maxTokens) {
            var firstMsg = -1
            for (i in 0 until out.length()) {
                val m = out.optJSONObject(i)
                if (m != null && m.optString("role", "") != "system") {
                    firstMsg = i
                    break
                }
            }
            if (firstMsg < 0) break
            var users = 0
            for (i in firstMsg until out.length()) {
                val m = out.optJSONObject(i)
                if (m != null && m.optString("role", "") == "user") users++
            }
            if (users <= 1) break
            out.remove(firstMsg)
        }
        return out
    }

    /** 摘要模型的 system 提示（固定话术，禁止编造）。 */
    fun summarySystem(): String =
        "你是上下文压缩器。把用户提供的对话压缩成不超过 400 字的中文摘要。" +
            "摘要必须依次包含：①用户当前目标（一句话）；②已确认的事实与结论；" +
            "③尚未完成的待办（含工具执行到哪一步）。" +
            "只根据原文写，不要编造；不要寒暄，不要输出标题以外的格式。"

    /** 压缩请求的 messages（system + 对话原文）。 */
    fun summaryMessages(transcript: String?): JArr {
        val arr = JArr()
        try {
            val sys = JObj()
            sys.put("role", "system")
            sys.put("content", summarySystem())
            arr.put(sys)
            val u = JObj()
            u.put("role", "user")
            u.put("content", transcript ?: "")
            arr.put(u)
        } catch (_: Throwable) {
        }
        return arr
    }

    /**
     * 对话原文（含角色标记）。超过 TRANSCRIPT_MAX 字符时取头 40% + 尾 60%，
     * 中间留一行省略标记——尾部（接近当前目标）信息密度更高。
     */
    fun transcript(messages: JArr?): String {
        val sb = StringBuilder()
        if (messages == null) return ""
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val role = m.optString("role", "")
            if (role != "user" && role != "assistant") continue
            sb.append(if (role == "user") "用户：" else "助手：")
            sb.append(m.optString("content", ""))
            sb.append('\n')
        }
        val s = sb.toString()
        if (s.length <= TRANSCRIPT_MAX) return s
        val head = (TRANSCRIPT_MAX * 0.4).toInt()
        val tail = TRANSCRIPT_MAX - head
        return s.substring(0, head) + "\n…[中间内容略]…\n" + s.substring(s.length - tail)
    }

    /** 摘要请求体（OpenAI 兼容，非流式）。 */
    fun summaryBody(summaryMessages: JArr, maxTokens: Int): String {
        val j = JObj()
        try {
            j.put("messages", summaryMessages)
            j.put("max_tokens", maxTokens)
            j.put("temperature", 0.2)
            j.put("stream", false)
        } catch (_: Throwable) {
        }
        return j.toString()
    }
}
