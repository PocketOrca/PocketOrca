package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.memo.ActionIntent
import com.pocketorca.bot.core.memo.WriteIntent

/**
 * 动作断言校验（P0-1，AUDIT-1213 缺陷① 的第二道闸）。
 *
 * 确定性通道（ActionIntent/WriteIntent）覆盖不了所有说法：模型可以自己命中便签技能、
 * 也可能换个句式宣称「已经记下了」。凡是**宣称已完成的写入动作**，必须有本轮成功的工具调用兑现，
 * 否则就是谎报——按核心纪律「声明与实情冲突必须主动摊开」，此处直接更正，而且尽量补做。
 *
 * 口径收窄（防误杀）：只认固定句式；「以前记过」「之前已记到便签」这类历史陈述会被前端词
 * （「之前」「上次」）挡掉——历史引用不改写。
 */
object AssertionAudit {

    /**
     * 一条谎报判定：
     * @param claim 命中的宣称短语
     * @param expectedTools 能兑现这条宣称的工具集合
     * @param catchUpTool 可补执行的工具名（无则只能如实道歉）
     * @param catchUpArgs 补执行参数
     * @param catchUpText 补执行的内容（用于生成更正文案）
     */
    data class Lie(
        val claim: String,
        val expectedTools: Set<String>,
        val catchUpTool: String?,
        val catchUpArgs: String?,
        val catchUpText: String?,
    )

    /** 宣称短语 → 可兑现工具集合。顺序即优先级（先长后短，避免「已记住」吃掉「已记住并写入便签」）。 */
    private val CLAIMS: List<Pair<String, Set<String>>> = listOf(
        // M4（MEMORY-v2-1215）：写文章技能落盘是工具行为（save_artifact），宣称已保存必须有这个成功调用
        "已保存" to setOf("save_artifact"),
        "已写好" to setOf("save_artifact"),
        "已记到便签" to setOf("note"),
        "已经记到便签" to setOf("note"),
        "已写入便签" to setOf("note"),
        "已经写入便签" to setOf("note"),
        "记到便签了" to setOf("note"),
        "已经记下" to setOf("note", "remember"),
        "已记下" to setOf("note", "remember"),
        "已经记住" to setOf("note", "remember"),
        "已记住" to setOf("note", "remember"),
        "已经写入" to setOf("note", "remember"),
        "已写入" to setOf("note", "remember"),
    )

    /** 历史陈述前缀：含这些词说明在讲过去，不是本轮宣称，不审计。 */
    private val HISTORY_CUES = arrayOf("之前", "以前", "上次", "刚才", "早前")

    /** 引文线索（vc60）：「助手回复的是“已保存：…”」「消息#512」「用户说：」这类是引用旧消息，
     *  不是本轮宣称。真机实据：引用了 #512 旧助手回复里的「已保存：」被误判谎报并追加更正。 */
    /** vc61：补反引号——真机回复「另一篇保存的文章是 `已保存：西湖的晨昏`」把旧产物标题
     *  用反引号括起来引用，仍被当成宣称并追加更正；反引号内是引文不是宣称。 */
    private val QUOTE_CUES = arrayOf("消息#", "消息 #", "回复的是", "助手说", "助手回复", "用户说", "引用", "原文", "历史对话", "「", "“", "\"", "`")

    /**
     * @param finalText 本轮最终正文（模型输出）
     * @param successTools 本轮成功执行的工具名（大小写敏感，与工具注册表一致）
     * @param userText 本轮的用户的原始消息（补执行时抽取内容用）
     * @return 命中谎报返回 [Lie]，否则 null
     */
    fun audit(finalText: String, successTools: Set<String>, userText: String): Lie? {
        if (finalText.isEmpty()) return null
        for ((phrase, tools) in CLAIMS) {
            val idx = finalText.indexOf(phrase)
            if (idx < 0) continue
            if (tools.any { it in successTools }) continue
            if (isHistoryStatement(finalText, idx)) continue
            val note = ActionIntent.note(userText)
            if (note != null) {
                return Lie(phrase, tools, "note", JObj().put("action", "add").put("text", note.text).toString(), note.text)
            }
            val fact = WriteIntent.content(userText)
            if (fact != null) {
                return Lie(phrase, tools, "remember", JObj().put("content", fact).toString(), fact)
            }
            return Lie(phrase, tools, null, null, null)
        }
        return null
    }

    /** 「之前已记到便签…」这类：短语前 24 字内出现历史线索词或引文线索，判为历史引用。 */
    private fun isHistoryStatement(text: String, idx: Int): Boolean {
        val from = maxOf(0, idx - 24)
        val head = text.substring(from, idx)
        return HISTORY_CUES.any { head.contains(it) } || QUOTE_CUES.any { head.contains(it) }
    }
}
