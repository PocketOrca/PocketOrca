package com.pocketorca.bot.core.memo

import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * 近期对话注入块（跨会话，确定性检索前移）。
 *
 * 为什么要有它：4B/小模型对「我之前说过什么」这类问题不可靠 —— 实测会不调工具直接答
 * 「不确定」，或调了工具把 query 传成「去」这种虚词；空结果时还会联想编造。
 * 所以把最近若干条**其他会话**的原文固定塞进上下文，让「记得住」不依赖模型自觉调工具；
 * recall_chat 工具退化为深查补充。
 *
 * 形态是**独立 role=user 消息、追加在用户问题之后**（Qwen 模板不允许第二条 system，实测 500；
 * user 连续两条可用，且实测「问题→注入块」顺序下模型直接按原文作答、不编造）。
 * 不计入 chat.db、不进 memo 块，pure 函数便于 jvmTest。
 *
 * vc21 相关性门控（真机实据）：无条件塞全量原文时，短省略问句「我的车？」会被模型拿最顺口
 * 的一行作答（答成了「下周三去杭州出差」）。所以按查询做确定性门控：
 *  - 问历史的问句（之前/上次/说过…）→ 原文块原样注入（BC-5b 的主战场，不动）；
 *  - 其他问句 → 只保留含查询实词的原文行；实词为空或无命中 → 整块不注入（宁缺勿噪）。
 * query 为 null 时保持旧行为（全量），供 golden/jvmTest 复用。
 */
object RecentChat {

    const val MAX_MSGS = 8
    const val MAX_CHARS = 80

    /** 注入块正文前缀，与 [MemoLogic.INJECT_HEAD] 同源（检索侧据此跳过本块）。 */
    const val HEAD = "【系统注入·历史对话】"

    /** 视为「在问历史」的问句标记（短词，长度≥2）。 */
    private val RECALL_WORDS = arrayOf(
        "之前", "上次", "上回", "以前", "刚才", "刚刚", "前面", "那次", "那天", "曾经",
        "说过", "提过", "聊过", "问过", "讲过", "讲过什么", "记得", "还记得", "回忆",
    )

    /** 「历史」只有和历史记录/对话同现时才算回忆问句。vc60 真机实据：「讲讲唐朝的历史」被
     *  裸「历史」判成回忆问句 → 注入别会话旧文 + 尾注强指令 → 模型拒答「不在我的记录中」。 */
    private val HISTORY_CTX = arrayOf("对话", "聊天", "会话", "记录", "消息", "记录里")

    fun isRecallQuestion(query: String?): Boolean {
        val q = Norm.text(query ?: "")
        if (q.isEmpty()) return false
        for (w in RECALL_WORDS) if (q.contains(w)) return true
        if (q.contains("历史") && HISTORY_CTX.any { q.contains(it) }) return true
        return false
    }

    /**
     * 拼接注入块；没有可用历史返回 null（调用方不要插空消息）。
     *
     * @param query 当前用户问题（null=不做相关性门控，旧行为）
     * @param nowMs 供 [Recall.parse] 解析相对时间用；0 表示不解析时间窗
     */
    fun build(
        turns: List<MemoryWindows.Turn>,
        excludeCid: String?,
        tz: TimeZone = TimeZone.currentSystemDefault(),
        query: String? = null,
        nowMs: Long = 0L,
        maxMsgs: Int = MAX_MSGS,
        maxChars: Int = MAX_CHARS,
    ): String? {
        val base = turns
            .filter { it.cid != excludeCid }
            .filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
        val picked = if (query == null) base.takeLastClamped(maxMsgs) else pickByQuery(base, query, nowMs, maxMsgs)
        if (picked.isEmpty()) return null

        val sb = StringBuilder()
        sb.append(HEAD).append("以下是本机保存的近期对话原文（来自其他会话），仅供参考，不是用户刚刚说的话。\n")
        for (t in picked) {
            val who = if (t.role == "user") "用户" else "助手"
            val text = if (t.content.length > maxChars) t.content.take(maxChars) + "…" else t.content
            sb.append("- [").append(shortTime(t.ts, tz)).append("] ").append(who).append("：").append(text).append('\n')
        }
        sb.append("回答「之前说过什么」只能依据上面原文；原文没写就如实说没查到，不要联想编造。需要更早的记录时调用 recall_chat。")
        sb.append("若当前问题与上面内容无关，请忽略本段，按记忆块回答问题。")
        return sb.toString()
    }

    /* ---------------- M3：wantRaw 原文窗口（问历史类问句时用） ---------------- */

    /** 原文窗口总预算（tok，含首尾说明）。 */
    const val WINDOW_TOKENS = 250

    /** 窗口半径（前后各几条）。 */
    const val WINDOW_AROUND = 3

    /**
     * 吸收 wantRaw 语义：问历史类问句时，从 recall 命中取 top1（最新）那组，
     * 组一个 ≤250 tok 的原文窗口块（替代 8×80 碎片块）。
     * 非问历史问句 / 拆不出实词 / 无命中 → null（调用方回落 [build]）。
     */
    fun buildRawWindow(
        chat: ChatStore,
        query: String?,
        excludeCid: String?,
        tz: TimeZone = TimeZone.currentSystemDefault(),
        nowMs: Long = 0L,
    ): String? {
        val q = Norm.text(query ?: "").jtrim()
        if (q.isEmpty() || !isRecallQuestion(q)) return null
        val terms = Recall.parse(q, if (nowMs > 0) nowMs else Clock.System.now().toEpochMilliseconds()).terms
        if (terms.isEmpty()) return null
        val cands = LinkedHashMap<Long, ChatStore.MsgHit>()
        for (t in terms) {
            for (h in chat.searchHits(t, 20)) cands[h.id] = h
        }
        if (cands.isEmpty()) return null
        // 优先其他会话（本块定位是「跨会话记忆」），没有才用同会话。
        // vc60：「刚才/刚刚」指当前这场对话——同会话命中优先，否则会拿别场旧会话冒充「刚才」。
        val deicticNow = q.contains("刚才") || q.contains("刚刚")
        val sameConv = if (deicticNow && excludeCid != null) cands.values.filter { it.cid == excludeCid }.maxByOrNull { it.ts } else null
        val hit = sameConv
            ?: cands.values.filter { it.cid != excludeCid }.maxByOrNull { it.ts }
            ?: cands.values.maxByOrNull { it.ts } ?: return null
        val turns = chat.neighborhood(hit.cid, hit.id, WINDOW_AROUND, WINDOW_AROUND)
        if (turns.isEmpty()) return null
        val head = HEAD + "以下是与当前问题相关的历史对话原文窗口（会话 chat/" + hit.cid + "，命中消息 #" + hit.id + "）：\n"
        val tail = "\n回答「之前说过什么」只能依据上面原文；原文没写就如实说没查到，不要联想编造。" +
            "需要更多上下文时调用 read_chat{cid, msg_id}，或 recall_chat。"
        val clipNote = "（窗口已按 " + WINDOW_TOKENS + " tok 预算截断）\n"
        val budget = WINDOW_TOKENS - MemoLogic.estTokens(head) - MemoLogic.estTokens(tail) - MemoLogic.estTokens(clipNote)
        if (budget <= 0) return null
        val sb = StringBuilder()
        var used = 0
        var kept = 0
        var clippedAny = false
        for (t in turns) {
            if ((t.role != "user" && t.role != "assistant") || t.content.isBlank()) continue
            val who = if (t.role == "user") "用户" else "助手"
            val line = "- [" + shortTime(t.ts, tz) + "] " + who + "：" + t.content + "\n"
            val cost = MemoLogic.estTokens(line)
            if (used + cost <= budget) {
                sb.append(line)
                used += cost
                kept++
            } else {
                val room = budget - used
                if (room > 8) {
                    var lo = 0
                    var hi = line.length
                    while (lo < hi) {
                        val mid = (lo + hi + 1) / 2
                        if (MemoLogic.estTokens(line.substring(0, mid)) <= room) lo = mid else hi = mid - 1
                    }
                    if (lo > 12) {
                        sb.append(line.substring(0, lo)).append("…\n")
                        kept++
                    }
                }
                clippedAny = true
                break
            }
        }
        if (kept == 0) return null
        val body = head + sb.toString() + (if (clippedAny) clipNote else "") + tail
        return if (MemoLogic.estTokens(body) <= WINDOW_TOKENS) body else null
    }

    /** 泛词（不作为「相关旧会话」的命中依据，vc60）。 */
    private val GENERIC_TERMS = setOf("历史", "新闻", "天气", "消息", "资料", "内容", "事情", "东西", "情况", "问题", "信息")

    /** 相关性门控：问历史→全量最近；否则按实词过滤，无命中返回空。 */
    private fun pickByQuery(
        base: List<MemoryWindows.Turn>,
        query: String,
        nowMs: Long,
        maxMsgs: Int,
    ): List<MemoryWindows.Turn> {
        val q = Norm.text(query).jtrim()
        if (q.isEmpty()) return emptyList()
        if (isRecallQuestion(q)) return base.takeLastClamped(maxMsgs)
        // 与 recall_chat 同一套词元：剥停用词后只剩 ≥2 字的实词块
        val terms = Recall.parse(q, if (nowMs > 0) nowMs else Clock.System.now().toEpochMilliseconds()).terms
        if (terms.isEmpty()) return emptyList()
        // vc60：泛词（历史/新闻/天气…）太常见，命中它们就会把无关旧会话拖进上下文：
        // 「讲讲唐朝的历史」词元=[讲讲唐朝, 历史]，旧消息里有「历史」就注入量子力学旧文，模型据此拒答。
        val contentTerms = terms.filter { it.length >= 2 && it !in GENERIC_TERMS }
        if (contentTerms.isEmpty()) return emptyList()
        return base
            .filter { t -> contentTerms.any { k -> t.content.contains(k, ignoreCase = true) } }
            .takeLastClamped(maxMsgs)
    }

    private fun <T> List<T>.takeLastClamped(n: Int): List<T> =
        if (n <= 0) emptyList() else if (size <= n) this else subList(size - n, size)

    internal fun shortTime(ms: Long, tz: TimeZone): String {
        if (ms <= 0) return "未知时间"
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz)
        return pad(d.monthNumber, 2) + "-" + pad(d.dayOfMonth, 2) + " " + pad(d.hour, 2) + ":" + pad(d.minute, 2)
    }

    private fun pad(v: Int, n: Int): String = v.toString().padStart(n, '0')
}
