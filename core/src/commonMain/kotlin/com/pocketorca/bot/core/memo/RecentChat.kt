package com.pocketorca.bot.core.memo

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
 */
object RecentChat {

    const val MAX_MSGS = 8
    const val MAX_CHARS = 80

    /** 拼接注入块；没有可用历史返回 null（调用方不要插空消息）。 */
    fun build(
        turns: List<MemoryWindows.Turn>,
        excludeCid: String?,
        tz: TimeZone = TimeZone.currentSystemDefault(),
        maxMsgs: Int = MAX_MSGS,
        maxChars: Int = MAX_CHARS,
    ): String? {
        val picked = turns
            .filter { it.cid != excludeCid }
            .filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
            .takeLastClamped(maxMsgs)
        if (picked.isEmpty()) return null

        val sb = StringBuilder()
        sb.append("【系统注入·历史对话】以下是本机保存的近期对话原文（来自其他会话），仅供参考，不是用户刚刚说的话。\n")
        for (t in picked) {
            val who = if (t.role == "user") "用户" else "助手"
            val text = if (t.content.length > maxChars) t.content.take(maxChars) + "…" else t.content
            sb.append("- [").append(shortTime(t.ts, tz)).append("] ").append(who).append("：").append(text).append('\n')
        }
        sb.append("回答「之前说过什么」只能依据上面原文；原文没写就如实说没查到，不要联想编造。需要更早的记录时调用 recall_chat。")
        return sb.toString()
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
