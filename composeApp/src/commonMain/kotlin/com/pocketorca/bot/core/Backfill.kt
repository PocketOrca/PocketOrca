package com.pocketorca.bot.core

/**
 * 旧会话回填（BC-6）：把 SharedPreferences 里的历史会话摊平成 chat.db 原文层的行。
 *
 * BC-5 之前会话只存在 prefs，`recall_chat` 搜不到。这里给出**确定性**摊平规则：
 *  - cid = 会话 id（跨会话检索的隔离边界）；
 *  - ts = 会话时间基准 + 消息序号（毫秒），基准取 createdAt，缺失退 updatedAt、
 *    再缺失退固定基线 + 会话序号——**同一份 prefs 重跑得到同一组 ts**，
 *    配合 `ChatStore.append` 的 (cid,role,content,ts) 幂等，重复导入不会产生重复行；
 *  - 只收 user/assistant 且正文非空的消息。
 *
 * 纯函数，便于单测；落库（append）由平台层做。
 */
object Backfill {

    class Turn(val cid: String, val role: String, val text: String, val ts: Long)

    /** 时间基准缺失时的固定起点（2023-11-14），仅为可回放，无业务含义。 */
    const val FALLBACK_BASE: Long = 1_700_000_000_000L

    fun turns(conversations: List<Conversation>, fallbackBase: Long = FALLBACK_BASE): List<Turn> {
        val out = ArrayList<Turn>()
        conversations.forEachIndexed { ci, c ->
            val base = when {
                c.createdAt > 0L -> c.createdAt
                c.updatedAt > 0L -> c.updatedAt
                else -> fallbackBase + ci.toLong() * 1_000_000L
            }
            var k = 0
            for (m in c.messages) {
                if (m.role != Role.USER && m.role != Role.ASSISTANT) continue
                if (m.text.isBlank()) continue
                val role = if (m.role == Role.USER) "user" else "assistant"
                out += Turn(c.id, role, m.text, base + k.toLong())
                k++
            }
        }
        return out
    }
}
