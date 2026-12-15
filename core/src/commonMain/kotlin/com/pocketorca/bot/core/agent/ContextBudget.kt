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
 *  - 只在估算超过「窗口 − 输出预留」时动手（阈值式/迟滞：未超预算不动任何消息，保 prompt cache 前缀）；
 *  - 输出预留随窗口按比例缩放（D1-T4：min(max(1024, window/5), 16384)——小窗不被预留吃光，
 *    大窗不再固定 1024）；
 *  - 超线时一次裁到 TARGET = budget × 75%（不贴线裁，避免每轮反复触发）；
 *  - 按「真实用户发言」为界整轮丢弃最早的轮次（tool/assistant 跟随其轮一起走）；
 *    轮次边界排除「【系统注入·」前缀与 InjectLogic.isBlockText 块（<memo v= 不是用户轮；
 *    vc234 实测 S0 正文含 <memo v=N>，必须严格判块不能只看前缀）；
 *  - 切头时保留前导 system 与切点前的非 user 轮消息（D1-T4：旧实现重建时把 index 0 的
 *    system 一起丢掉；注入块/系统回执类 user 消息也不当轮次边界、不丢）；
 *  - 头部加一条 `【系统注入·压缩】` 的 user 消息说明省略了多少轮（前缀保证 MemoLogic 不当查询）。
 *
 * 裁剪后仍超窗（单轮本身就超）→ 保留最后一轮，交给模型侧的服务端截断兜底（总比静默消失早）。
 */
object ContextBudget {

    /** 旧固定输出预留（D1-T4 起为比例预留的下限，常量保留防外部引用断裂）。 */
    const val RESERVE_OUTPUT = 1024

    /** 最小可用预算：小窗口（4K）也要至少能放下一问一答。 */
    const val MIN_BUDGET = 512

    /** D1-T4：迟滞裁剪目标比例——超线时一次裁到 budget 的 75%。 */
    const val TARGET_RATIO = 0.75

    /** D1-T4：比例预留上下限。 */
    const val RESERVE_MIN = 1024
    const val RESERVE_MAX = 16384

    const val PREFIX = "【系统注入·压缩】"

    /** 注入块统一前缀（与 Skills.INJECT_PREFIX / RecentChat 的口径一致）。 */
    private const val INJECT = "【系统注入·"

    fun placeholder(omittedTurns: Int): String =
        PREFIX + "早期对话已省略 " + omittedTurns + " 轮（超出上下文窗口），请基于最近的对话继续。"

    /* ---------------- M3：工具回执的预算检查（原文回读走这里） ---------------- */

    /** 工具原文回执单次预算（tok）。超了尾部截断并说明。 */
    const val TOOL_TEXT_TOKENS = 900

    fun estTokens(s: String?): Int = com.pocketorca.bot.core.memo.MemoLogic.estTokens(s)

    /** 按 tok 预算截断（保留前缀）；返回 (文本, 是否截断)。 */
    fun clipToTokens(text: String, budget: Int): Pair<String, Boolean> {
        if (budget <= 0) return "" to text.isNotEmpty()
        if (estTokens(text) <= budget) return text to false
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (estTokens(text.substring(0, mid)) <= budget) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo) to true
    }

    /** D1-T4：输出预留随窗口缩放。 */
    fun reserveFor(windowTokens: Int): Int =
        minOf(maxOf(RESERVE_MIN, windowTokens / 5), RESERVE_MAX)

    /** 是否「真实用户发言」轮次边界。 */
    private fun isRealUserTurn(m: JObj): Boolean {
        if (m.optString("role", "") != "user") return false
        val c = m.optString("content", "")
        if (c.startsWith(INJECT)) return false
        if (com.pocketorca.bot.core.memo.InjectLogic.isBlockText(c)) return false
        return true
    }

    /** 切头时保留：system、非 user 消息、注入块/回执类 user 消息。 */
    private fun keepWhenCutting(m: JObj): Boolean {
        val role = m.optString("role", "")
        val c = m.optString("content", "")
        return role == "system" || role != "user" || c.startsWith(INJECT) ||
            com.pocketorca.bot.core.memo.InjectLogic.isBlockText(c)
    }

    /**
     * 就地裁剪 [messages]，返回省略的轮数（0 = 未改）。
     * [reserveOutput] >= 0 时用固定预留（旧测试/调用方口径），否则按窗口比例（D1-T4）。
     */
    fun trim(messages: JArr, windowTokens: Int, reserveOutput: Int = -1): Int {
        if (windowTokens <= 0) return 0
        val reserve = if (reserveOutput >= 0) reserveOutput else reserveFor(windowTokens)
        val budget = maxOf(MIN_BUDGET, windowTokens - reserve)
        // 迟滞：未超预算不动任何消息（保 prompt cache 前缀）
        if (CompactLogic.estTokens(messages) <= budget) return 0
        val target = maxOf(MIN_BUDGET, (budget * TARGET_RATIO).toInt())

        // 真实用户发言下标（注入块/<memo v= 块不是轮次边界）
        val turnStarts = ArrayList<Int>()
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            if (isRealUserTurn(m)) turnStarts.add(i)
        }
        if (turnStarts.size <= 1) return 0

        var omitted = 0
        var chosen = -1
        for (k in 1 until turnStarts.size) {
            val start = turnStarts[k]
            val candidate = tailWithPlaceholder(messages, start, k)
            if (CompactLogic.estTokens(candidate) <= target) {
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
        // D1-T4：切头保留「首个真实用户轮之前」的 system/非 user 轮/注入块（保序收集）；
        // 被裁轮内的 assistant/tool/块跟随其轮一起走（孤儿保留会把预算撑爆），块被裁后由
        // 下轮 inject 幂等重建（见 ContextBudgetTest.memoBlockInCutRegionIsRebuiltExactlyOnce）
        val keptHead = ArrayList<JObj>()
        val headEnd = turnStarts.first()
        for (i in 0 until headEnd) {
            val m = messages.optJSONObject(i) ?: continue
            if (keepWhenCutting(m)) keptHead.add(m)
        }
        while (messages.length() > 0) messages.remove(messages.length() - 1)
        // system 消息保持在最前（OpenAI 口径），然后压缩占位，再接其余保留消息与尾部
        for (m in keptHead) {
            if (m.optString("role") == "system") messages.put(m)
        }
        messages.put(JObj().put("role", "user").put("content", placeholder(omitted)))
        for (m in keptHead) {
            if (m.optString("role") != "system") messages.put(m)
        }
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
