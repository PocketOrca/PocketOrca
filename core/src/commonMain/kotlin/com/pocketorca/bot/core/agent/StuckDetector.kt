package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * D1-T2：工具循环卡死检测（替换旧的「连续同参熔断」）。
 *
 * 语义参照 OpenHands `software-agent-sdk` stuck_detector.py（照搬语义不照抄代码）：
 * 只看本次 run（构造即新实例，天然等价「最后一条用户消息之后」）、窗口 20 事件、
 * 同 (tool,args,observation) 重复阈值 4 / 失败重复阈值 3 / A,B 交替另判。
 *
 * 关键判定规则（FIX-DISCIPLINE-1215 T2 + 8T 复核定案）：
 *  - 签名 = tool + "?" + argsKey，argsKey 对 JSON 键排序后序列化（修掉键序敏感）。
 *  - 「卡住」必须同时含 observation：同调用但 observation 变了（有进展）→ 旧计数不再增长。
 *  - 重复第 3 次起不再真的执行工具，由调用方回放上次 observation 并标注
 *    「（重复调用，复用上次结果）」；**回放路径必须照常调 [record] 计数**，
 *    否则计数永远到不了阈值，Stuck 永不触发（第 2 次仍真执行，用于探测进展）。
 *  - 失败（[AgentLoop.isToolFailure]）的重复走更紧的 errorRepeatLimit=3。
 *  - 交替：最近 4 个 (sig,obs) 呈 A,B,A,B 且 A、B 各重复 ≥ alternatingLimit/2 → Stuck。
 */
class StuckDetector(
    val window: Int = 20,
    val repeatLimit: Int = 4,
    val errorRepeatLimit: Int = 3,
    val alternatingLimit: Int = 4,
) {

    /** Ok = 正常执行；RepeatBlocked = 回放 replayText（调用方仍须回调 [record] 计数）；Stuck = 停止工具循环。 */
    sealed class Verdict {
        object Ok : Verdict()
        data class RepeatBlocked(val replayText: String) : Verdict()
        data class Stuck(val reason: String) : Verdict()
    }

    /** (sig, obs) → 出现次数。 */
    private val counts = HashMap<String, Int>()

    /** sig → 最近一次 observation 原文（回放用）。 */
    private val lastObs = HashMap<String, String>()

    /** 事件序列 (sig, obs)，环形窗口。 */
    private val events = ArrayList<Pair<String, String>>()

    /** afterResult 判出 Stuck 后置位，下一次 beforeCall 直接返回。 */
    private var pendingStuck: String? = null

    /** 工具调用前询问：是否执行 / 回放 / 停止。 */
    fun beforeCall(tool: String, argsJson: String): Verdict {
        pendingStuck?.let { return Verdict.Stuck(it) }
        val sig = sig(tool, argsJson)
        val prev = lastObs[sig] ?: return Verdict.Ok
        val cnt = counts[key(sig, prev)] ?: 0
        if (cnt <= 0) return Verdict.Ok
        // 失败重复走 errorRepeatLimit（3 次失败即停）；普通重复第 4 次停
        val limit = if (AgentLoop.isToolFailure(prev)) errorRepeatLimit else repeatLimit - 1
        if (cnt >= limit) {
            return Verdict.Stuck(stuckReason(sig, cnt))
        }
        if (cnt >= 2) {
            // 第 3 次起回放（第 2 次仍真执行：observation 可能有进展，必须探测）
            return Verdict.RepeatBlocked(prev)
        }
        return Verdict.Ok
    }

    /**
     * 每次工具返回后（真执行或回放）必须调用：计数 + 交替判定。
     * 返回非 null 表示应立即停止工具循环。
     */
    fun record(tool: String, argsJson: String, observation: String): Verdict.Stuck? {
        val sig = sig(tool, argsJson)
        val obs = observation
        counts[key(sig, obs)] = (counts[key(sig, obs)] ?: 0) + 1
        lastObs[sig] = obs
        events.add(sig to obs)
        while (events.size > window) events.removeAt(0)
        // 交替判定：最近 4 个 (sig,obs) 呈 A,B,A,B 且 A、B 各自重复 ≥ alternatingLimit/2
        if (events.size >= 4) {
            val n = events.size
            val a = events[n - 4]
            val b = events[n - 3]
            val a2 = events[n - 2]
            val b2 = events[n - 1]
            if (a == a2 && b == b2 && a != b) {
                val ca = counts[key(a.first, a.second)] ?: 0
                val cb = counts[key(b.first, b.second)] ?: 0
                if (ca >= alternatingLimit / 2 && cb >= alternatingLimit / 2) {
                    val r = "交替重复循环：" + clip(a.first) + " ↔ " + clip(b.first) + " 已交替 " + (ca + cb) + " 次"
                    pendingStuck = r
                    return Verdict.Stuck(r)
                }
            }
        }
        return null
    }

    /** 当前是否已判卡死（不推进状态）。 */
    fun isStuck(): Boolean = pendingStuck != null

    private fun stuckReason(sig: String, cnt: Int): String =
        "同一调用「" + clip(sig) + "」已重复 " + (cnt + 1) + " 次且结果不变"

    private fun key(sig: String, obs: String): String = sig + "#" + obs

    private fun sig(tool: String, argsJson: String): String = tool + "?" + argsKey(argsJson)

    /** JSON 键排序后序列化；解析失败退回原串（保持可判定，不做静默成功）。 */
    private fun argsKey(argsJson: String): String {
        return try {
            val o = parseJson(argsJson) as? JObj ?: return argsJson.trim()
            o.keySet().sorted().joinToString(",") { k -> k + "=" + o.optString(k, "") }
        } catch (_: Throwable) {
            argsJson.trim()
        }
    }

    private fun clip(s: String, n: Int = 60): String = if (s.length > n) s.take(n) + "…" else s
}
