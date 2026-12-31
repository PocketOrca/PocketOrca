package com.pocketorca.bot.core.agent

/**
 * vc82（v0.1.1 P1）语言镜像：海外用户硬伤——4B 对英文输入回中文。
 *
 * 1224 S25 实测定案（勿重议）：
 * - prompt 路由对 4B 无效（S0 头部/尾部/双写/英文强措辞 4 变体 14/16 仍中文）；
 * - 唯一有效杠杆 = 双向 wrapper 挂在本轮 user 消息
 *   （`[reply in English only]\n\n问题\n\n(Reply in English only.)`）= 0/5 中文，中文对照不受影响；
 * - wrapper 只进请求体，不落库、不进历史（否则污染原文层与下一轮上下文）；
 * - system.md 恢复内置 S0，语言规则不进 S0（覆盖文件会整份替换压掉全部 12 条规则）。
 *
 * 判定口径（任务书 P1-1）：代码层判定，不赌模型。最近一条 user 消息以 ASCII 词为主 → English。
 * 实现：句中含 CJK 表意字符 → 中文（中文夹英文品牌词如「iPhone 16 价格」不算英文）；
 * 无 CJK 且有 ≥2 个 ≥2 字母的英文词 → 英文；其余（短句/纯数字/其他文字）→ 默认中文、零改动。
 */
object ReplyLang {
    /** 双向 wrapper 固定形态（1224 真机 0/5 中文实测的原文形态，勿改措辞）。 */
    const val HEAD: String = "[reply in English only]"
    const val TAIL: String = "(Reply in English only.)"

    private val CJK = Regex("[\\u3400-\\u9fff\\u3040-\\u30ff\\uac00-\\ud7af]")
    private val LATIN_WORD = Regex("[A-Za-z]{2,}")

    /** 最近一条 user 消息的语言判定：true = 英文输入，需要 wrapper。 */
    fun isEnglish(lastUserText: String): Boolean {
        if (CJK.containsMatchIn(lastUserText)) return false
        return LATIN_WORD.findAll(lastUserText).count() >= 2
    }

    /** 包一层双向 wrapper（只用于请求体）。 */
    fun wrap(text: String): String = "$HEAD\n\n$text\n\n$TAIL"

    /**
     * 对整段会话消息（role, content）做语言镜像变换：
     * 只包装最后一条 user 消息，其余（含助手消息与更早 user）原样返回。
     * 纯函数：输入列表不被修改，返回新列表。
     */
    fun applyToMessages(history: List<Pair<String, String>>): List<Pair<String, String>> {
        val lastUserIdx = history.indexOfLast { it.first == "user" }
        if (lastUserIdx < 0) return history
        val content = history[lastUserIdx].second
        if (!isEnglish(content)) return history
        return history.mapIndexed { i, p ->
            if (i == lastUserIdx) p.first to wrap(p.second) else p
        }
    }
}
