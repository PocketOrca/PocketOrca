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
 */
object WriteIntent {

    /** 祈使式写入动词（长词在前，命中后整段剥掉）。 */
    private val VERBS = arrayOf(
        "帮我记住", "帮忙记住", "帮我记一下", "帮我记下", "帮我记",
        "你要记住", "你记住", "记一下", "记下来", "记下", "记住",
        "别忘了", "别忘记", "不要忘记", "记得提醒我", "提醒我",
    )

    private const val LEAD = " \t\n:：,，、。;；"
    private const val TAIL = "。.！!？?~～ \t\n"

    /**
     * 命中返回要写入的事实正文（已剥掉动词前缀与引导/收尾标点）；未命中返回 null。
     */
    fun content(text: String?): String? {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return null
        var verb: String? = null
        for (v in VERBS) {
            if (v.isNotEmpty() && t.startsWith(v)) {
                verb = v
                break
            }
        }
        if (verb == null) return null
        var rest = t.substring(verb.length)
        rest = rest.trimStart { it in LEAD }.trimEnd { it in TAIL }.jtrim()
        // 剥完只剩语气词/疑问尾巴的，不当写入意图
        rest = rest.trimEnd('吗', '吧', '呢', '啊', '呀').jtrim()
        if (rest.length < 2) return null
        if (rest.length > 120) return null
        return rest
    }
}
