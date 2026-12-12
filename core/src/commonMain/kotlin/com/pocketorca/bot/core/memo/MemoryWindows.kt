package com.pocketorca.bot.core.memo

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * BC-2f：`rag/MemoryWindows.java`（102 行）的 Kotlin 平移。纯逻辑、零平台依赖。
 *
 * 语义：把一个会话里连续的消息拼成 <=maxChars 的窗口，块头带 [时间 角色] 前缀。
 * 前缀不是装饰——它让「谁说的 / 什么时候」变成可检索的语义信号。
 *
 * 块身份 = chat/<cid>#<首条消息 id>：追加新消息时只有最后一块正文变化，
 * 前面的块 hash 不变 → 增量索引只重嵌最后一块。
 *
 * 包名偏差：旧实现位于 `rag/`，新工程无 RAG 目录（索引属 E 组作废），
 * 本类归入 `memo/`（记忆窗口是记忆链路的一部分）。
 */
object MemoryWindows {

    const val MAX_CHARS = 700

    /** 与旧 `rag/ChatStore.MAIN_CID` 同值（B 组 ChatStore 平移后改为引用它）。 */
    const val MAIN_CID = "main"

    /** 一条消息（ChatStore 读出来的纯数据）。 */
    class Turn(
        val id: Long,
        cid: String?,
        role: String?,
        content: String?,
        val ts: Long,
    ) {
        val cid: String = if (cid.isNullOrEmpty()) MAIN_CID else cid
        val role: String = role ?: "user"
        val content: String = content ?: ""
    }

    /** 一个记忆窗口。 */
    class Win(val rel: String, val text: String, val ts: Long)

    /** 块头：[2026-11-02 21:13 user] */
    fun header(
        ts: Long,
        role: String?,
        tz: TimeZone = TimeZone.currentSystemDefault(),
        nowMs: Long = currentMillis(),
    ): String {
        val t = if (ts > 0) ts else nowMs
        val dt = Instant.fromEpochMilliseconds(t).toLocalDateTime(tz)
        val sb = StringBuilder(24)
        sb.append('[')
        sb.append(dt.year.toString().padStart(4, '0')).append('-')
        sb.append(dt.monthNumber.toString().padStart(2, '0')).append('-')
        sb.append(dt.dayOfMonth.toString().padStart(2, '0')).append(' ')
        sb.append(dt.hour.toString().padStart(2, '0')).append(':')
        sb.append(dt.minute.toString().padStart(2, '0')).append(' ')
        sb.append(role)
        sb.append("] ")
        return sb.toString()
    }

    fun build(
        turns: List<Turn?>?,
        maxChars0: Int,
        tz: TimeZone = TimeZone.currentSystemDefault(),
        nowMs: Long = currentMillis(),
    ): List<Win> {
        val out = ArrayList<Win>()
        if (turns.isNullOrEmpty()) return out
        val maxChars = if (maxChars0 < 200) MAX_CHARS else maxChars0
        val byCid = LinkedHashMap<String, ArrayList<Turn>>()
        for (t in turns) {
            if (t == null) continue
            if (t.content.jtrim().isEmpty()) continue
            byCid.getOrPut(t.cid) { ArrayList() }.add(t)
        }
        for ((cid, list) in byCid) {
            val buf = StringBuilder()
            var firstId = 0L
            var lastTs = 0L
            for (t in list) {
                val line = header(t.ts, t.role, tz, nowMs) + t.content.jtrim() + "\n"
                if (buf.isNotEmpty() && buf.length + line.length > maxChars) {
                    out.add(Win("chat/" + cid + "#" + firstId, buf.toString(), lastTs))
                    buf.setLength(0)
                }
                if (buf.isEmpty()) firstId = t.id
                buf.append(line)
                lastTs = t.ts
            }
            if (buf.isNotEmpty()) {
                out.add(Win("chat/" + cid + "#" + firstId, buf.toString(), lastTs))
            }
        }
        return out
    }

    private fun currentMillis(): Long = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
}
