package com.pocketorca.bot.core.memo

/**
 * 写入意图的确定性识别（App 层「写入前移」用）。
 *
 * 为什么不能赌模型：4B 实测（vc20 真机 diag.log）用户说「帮我记住：我的车是黑色途观」时，
 * 请求只回了 11 个 token、零 tool 行，直接宣称「已记」，facts 表实际零写入 —— 用户以为记住了，
 * 重启后什么也没有。这与 BC-5b「检索前移」是同一个结论：小模型该不该调工具不可靠，
 * 关键路径必须由系统确定性完成。
 *
 * 口径刻意收紧：只认**祈使句开头**的「记住/记一下/别忘了」，不对陈述句
 * （如「我下周三去杭州出差」）擅自入库 —— 那是模型判断的活儿，写错比不写更坏。
 *
 * P1-5（AUDIT-1213 缺陷⑤）：
 *  - 切句：「记住X，顺便问Y」只取 X 入库，Y 交回正常问答（[Write.rest]）；
 *  - 问句不当事实写：「记住，我的车是什么颜色？」一律返回 null（交给模型回答）；
 *  - 提醒类（提醒我/到点叫我）系统不做，显式标 [Write.unsupported]，由 App 回固定文案。
 */
object WriteIntent {

    /**
     * @param content 要写入事实层的正文
     * @param rest 同一句里剩下的、需要模型回答的部分（空 = 纯写入）
     * @param unsupported 命中但不支持的动作（如设置提醒）
     */
    data class Write(val content: String, val rest: String = "", val unsupported: Boolean = false)

    /** 祈使式写入动词（长词在前，命中后整段剥掉）。 */
    private val VERBS = arrayOf(
        "帮我记住", "帮忙记住", "帮我记一下", "帮我记下", "帮我记",
        "你要记住", "你记住", "记一下", "记下来", "记下", "记住",
        "别忘了", "别忘记", "不要忘记", "记得提醒我", "提醒我",
        // i18n Beta（1223）：英文触发词。startsWith 大小写不敏感（中文档行为逐字节不变）。
        "remember that", "remember this", "remember,", "remember:", "remember",
        "keep in mind", "note that", "make a note", "don't forget", "do not forget",
        "remind me",
    )

    /** 命中后不写事实、由 App 回固定文案的动作。 */
    private val UNSUPPORTED = arrayOf("提醒我", "记得提醒我", "到点叫我", "叫我起床", "remind me", "wake me up")

    private const val LEAD = " \t\n:：,，、。;；"
    private const val TAIL = "。.！!？?~～ \t\n"

    /** 疑问线索：出现则说明这句话是提问，不是（或不只是）写入。 */
    private val QUESTION_CUES = arrayOf(
        "什么", "几", "多少", "哪", "吗", "呢", "怎么", "为什么", "是否", "?", "？",
        // i18n Beta：英文疑问线索
        "what", "how", "when", "who", "why", "which",
    )

    /** 句界（用于切出「写入内容」与「剩余问题」）。 */
    private const val SPLITS = "，,；;。！!？?\n"

    /** 只取正文（纯写入场景的便捷入口；有剩余问题时返回 null，由调用方走 [parse]）。 */
    fun content(text: String?): String? {
        val w = parse(text) ?: return null
        if (w.unsupported || w.rest.isNotEmpty()) return null
        return w.content
    }

    fun parse(text: String?): Write? {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return null
        var verb: String? = null
        for (v in VERBS) {
            if (v.isNotEmpty() && t.startsWith(v, ignoreCase = true)) {
                verb = v
                break
            }
        }
        if (verb == null) return null

        var rest0 = t.substring(verb.length).trimStart { it in LEAD }.trimEnd { it in TAIL }.jtrim()
        // 提醒类：整句都不写，交给固定文案。
        // vc60：旧逻辑只比对命中的 verb（「别忘了提醒我周三买牛奶」命中「别忘了」≠「提醒我」），
        // 被当事实写进记忆还说「已记住」。改为 verb 或 rest0 开头/含提醒句（「提醒我的闹钟」不算）。
        if (UNSUPPORTED.any { verb == it } || UNSUPPORTED.any { rest0.startsWith(it) } ||
            Regex("(提醒我(?!的)|到点叫我|叫我起床)").containsMatchIn(rest0)
        ) {
            return Write("", rest0, unsupported = true)
        }

        // 切句：在「剩余部分本身是提问」的句界处切开——前面当事实，后面交回模型。
        // 例：「我对花生过敏，顺便告诉我今天几号」→ 事实=我对花生过敏，问题=顺便告诉我今天几号
        var content = rest0
        var rest = ""
        for (i in rest0.indices) {
            if (rest0[i] !in SPLITS) continue
            val tailPart = rest0.substring(i + 1).trimStart { it in LEAD }.trimEnd { it in TAIL }.jtrim()
            if (tailPart.isNotEmpty() && isQuestion(tailPart)) {
                content = rest0.substring(0, i).trimEnd { it in TAIL }.jtrim()
                rest = tailPart
                break
            }
        }

        // 纯提问：不是事实——必须在剥语气词之前判。
        // vc60：旧顺序先 trimEnd('吗') 再 isQuestion，「明天会下雨吗？」被剥成「明天会下雨」逃过检查，
        // 结果问句写进事实层还回「已记住」。
        if (isQuestion(content)) return null
        // 剥完只剩语气词/疑问尾巴的，不当写入意图
        content = content.trimEnd('吗', '吧', '呢', '啊', '呀').jtrim()
        if (content.length < 2) return null
        if (content.length > 120) return null
        return Write(content, rest)
    }

    private fun isQuestion(s: String): Boolean = QUESTION_CUES.any { s.contains(it, ignoreCase = true) }
}
