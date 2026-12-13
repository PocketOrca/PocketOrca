package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj

/**
 * P1-4：上下文预算（BRIEF 明文要求）。
 *
 * 病根（AUDIT-1213 缺陷④）：Settings 没有窗口字段、全仓没有调用 CompactLogic，
 * 真机 13k 字的历史被 llama-server 静默截断（用户看到的是「模型忘了开头」）。
 *
 * 本类只做**确定性裁剪**，不调摘要模型（那小模型自己也要吃窗口，且用户不可见地改写了历史）：
 *  - 只在估算超过「窗口 − 输出预留」时动手；
 *  - 按「真实用户发言」为界整轮丢弃最早的轮次（tool/assistant 跟随其轮一起走）；
 *  - 头部加一条 `【系统注入·压缩】` 的 user 消息说明省略了多少轮（前缀保证 MemoLogic 不当查询）。
 *
 * 裁剪后仍超窗（单轮本身就超）→ 保留最后一轮，交给模型侧的服务端截断兜底（总比静默消失早）。
 */
object ContextBudget {

    /** 给模型输出留的余量（token）。 */
    const val RESERVE_OUTPUT = 1024

    /** 最小可用预算：小窗口（4K）也要至少能放下一问一答。 */
    const val MIN_BUDGET = 512

    const val PREFIX = "【系统注入·压缩】"

    /** 注入块统一前缀（与 Skills.INJECT_PREFIX / RecentChat 的口径一致）。 */
    private const val INJECT = "【系统注入·"

    fun placeholder(omittedTurns: Int): String =
        PREFIX + "早期对话已省略 " + omittedTurns + " 轮（超出上下文窗口），请基于最近的对话继续。"

    /**
     * 就地裁剪 [messages]，返回省略的轮数（0 = 未改）。
     */
    fun trim(messages: JArr, windowTokens: Int, reserveOutput: Int = RESERVE_OUTPUT): Int {
        if (windowTokens <= 0) return 0
        val budget = maxOf(MIN_BUDGET, windowTokens - reserveOutput)
        if (CompactLogic.estTokens(messages) <= budget) return 0

        // 真实用户发言下标（注入块不是轮次边界）
        val turnStarts = ArrayList<Int>()
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            if (m.optString("role", "") != "user") continue
            if (m.optString("content", "").startsWith(INJECT)) continue
            turnStarts.add(i)
        }
        if (turnStarts.size <= 1) return 0

        var omitted = 0
        var chosen = -1
        for (k in 1 until turnStarts.size) {
            val start = turnStarts[k]
            val candidate = tailWithPlaceholder(messages, start, k)
            if (CompactLogic.estTokens(candidate) <= budget) {
                chosen = start
                omitted = k
                break
            }
        }
        if (chosen < 0) {
            // 单轮就超窗：只保留最后一轮（仍放不下就只剩它，服务端会再截）
            chosen = turnStarts.last()
            omitted = turnStarts.size - 1
        }
        val cut = chosen
        val tail = JArr()
        for (i in cut until messages.length()) {
            messages.optJSONObject(i)?.let { tail.put(it) }
        }
        while (messages.length() > 0) messages.remove(messages.length() - 1)
        messages.put(JObj().put("role", "user").put("content", placeholder(omitted)))
        for (i in 0 until tail.length()) tail.optJSONObject(i)?.let { messages.put(it) }
        return omitted
    }

    private fun tailWithPlaceholder(messages: JArr, start: Int, turnIndex: Int): JArr {
        val out = JArr()
        out.put(JObj().put("role", "user").put("content", placeholder(turnIndex)))
        for (i in start until messages.length()) {
            messages.optJSONObject(i)?.let { out.put(it) }
        }
        return out
    }
}
