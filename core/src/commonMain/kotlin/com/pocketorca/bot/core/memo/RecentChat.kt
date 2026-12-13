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
        "说过", "提过", "聊过", "问过", "讲过", "讲过什么", "记得", "还记得", "回忆", "历史",
    )

    fun isRecallQuestion(query: String?): Boolean {
        val q = Norm.text(query ?: "")
        if (q.isEmpty()) return false
        for (w in RECALL_WORDS) if (q.contains(w)) return true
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
        return base
            .filter { t -> terms.any { k -> t.content.contains(k, ignoreCase = true) } }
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
