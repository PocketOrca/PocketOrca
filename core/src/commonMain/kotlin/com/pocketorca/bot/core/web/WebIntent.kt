package com.pocketorca.bot.core.web

/**
 * vc56 联网确定性意图（四级裁决链第③级）。
 *
 * 背景（1218 会话实锤）：2B/4B 看到 web_lookup 技能正文也不发起 web_research 调用，
 * 素材块永远不生成 → 只能编。修法与 WriteIntent/Calc 同构：命中联网意图就不赌模型，
 * 由系统确定性跑 web_research 管道，素材块注入后模型只做合成（不需要 tool call）。
 *
 * 两级触发（纯函数，规则表进测试钉住）：
 *  - 显式搜索动词（查一下/搜一下…）→ 任何主题都短路联网；
 *  - 时效词（最新/新闻/利率…）→ 时效问题网络优先于记忆（记忆里的旧数字是过期答案），
 *    纯寒暄里出现的「今天/现在」不触发（避免「今天好累」误联网）。
 */
object WebIntent {

    /** 显式搜索动词（长词在前防「帮我查」被「查」吃掉——本表无单词根重叠，顺序仍保稳定）。 */
    private val SEARCH_VERBS = listOf(
        "帮我查", "帮我搜", "帮我看看", "查一下", "查查", "查下", "搜一下", "搜搜", "搜索",
    )

    /**
     * 时效词：意味着答案会过期、必须联网核实。刻意不含裸「今天/现在」（寒暄误触发），
     * 「几点/几号」由时间短路（ActionIntent）在更早层接管。
     */
    private val TIMELY_WORDS = listOf(
        "最新", "新闻", "利率", "汇率", "财报", "股价", "比分", "天气", "价格", "多少钱", "发布",
    )

    /**
     * vc62：写作/翻译请求线索。句子里含时效词也只是被写的材料
     * （「请把这段话翻译成英文：今天天气很好…」曾触发 TIME 检索，素材把译文任务带跑）。
     * 写文章任务本身由 write_article 技能走工具检索，不依赖这条短路。
     */
    private val WRITE_CUES = listOf("翻译", "写一篇", "写篇", "帮我写", "撰写", "作文", "润色", "改写")

    /** 显式搜索动词命中（不问主题）。 */
    fun explicit(text: String): Boolean = SEARCH_VERBS.any { it in text }

    /** 时效词命中（不含显式动词也触发——「美联储最新利率」必须联网）。 */
    fun timely(text: String): Boolean = TIMELY_WORDS.any { it in text }

    /** 写作/翻译请求（时效词不据此短路联网）。 */
    fun writeLike(text: String): Boolean = WRITE_CUES.any { it in text }

    /** 该轮是否确定性短路联网。 */
    fun hit(text: String): Boolean = explicit(text) || (timely(text) && !writeLike(text))

    /**
     * 确定性 query：剥寒暄/动词/标点 → 复用 WebSearchTool.normalize（提问词黑名单/全角归一/
     * 截 200）；剥完不足 2 字退回原句归一结果（不猜）。empty = 无可检索内容。
     */
    fun query(text: String): String {
        var s = text
        for (w in SEARCH_VERBS) s = s.replace(w, " ")
        return WebSearchTool.normalize(s)
    }
}
