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
 *
 * vc66（1220 真机）：确定性短路只吃 lastUser 原文 → 省略/指代句「多少钱」被当成独立意图，
 * 拿「多少钱」直接去搜（真机：上文问华为旗舰手机，接一句「多少钱」→ 答非所问）。
 * 两道修：①「多少钱」从时效词表删掉；②[isEllipsis] 判省略句，调用方有上文时用
 * [query] 的 prevUser 把主语补回去（「多少钱」+ 上轮 → 「华为最新旗舰手机 多少钱」），
 * 没上文就不短路、交模型。
 */
object WebIntent {

    /** 显式搜索动词（长词在前防「帮我查」被「查」吃掉——本表无单词根重叠，顺序仍保稳定）。 */
    private val SEARCH_VERBS = listOf(
        "帮我查", "帮我搜", "帮我看看", "查一下", "查查", "查下", "搜一下", "搜搜", "搜索",
        // i18n Beta：英文搜索动词
        "search for", "search", "look up", "google",
    )

    /**
     * 时效词：意味着答案会过期、必须联网核实。刻意不含裸「今天/现在」（寒暄误触发），
     * 「几点/几号」由时间短路（ActionIntent）在更早层接管。
     * vc66：删掉裸「多少钱」——它没有主语，是追问属性词，不能单独构成联网意图。
     */
    private val TIMELY_WORDS = listOf(
        "最新", "新闻", "利率", "汇率", "财报", "股价", "比分", "天气", "价格", "发布",
        // i18n Beta：英文时效词
        "latest", "news", "interest rate", "exchange rate", "earnings", "stock price",
        "score", "weather", "price of", "released", "today's", "right now",
    )

    /**
     * vc62：写作/翻译请求线索。句子里含时效词也只是被写的材料
     * （「请把这段话翻译成英文：今天天气很好…」曾触发 TIME 检索，素材把译文任务带跑）。
     * 写文章任务本身由 write_article 技能走工具检索，不依赖这条短路。
     */
    private val WRITE_CUES = listOf("翻译", "写一篇", "写篇", "帮我写", "撰写", "作文", "润色", "改写",
        // vc88（vc87 真机实锤）：chips 的「总结下面的内容」材料里若带时效词/「搜索」二字
        // （助手回复有「提供的搜索结果中」），会被短路劫持去联网而非总结——写作任务优先。
        "总结", "概括", "translate", "write an", "write a", "essay", "proofread", "rewrite", "summarize", "summar")

    /**
     * vc66：query 清洗要剥的口语虚词/量词（normalize 只剥提问词，剥不掉「的/款/有」）。
     * 实测「华为最新的旗舰手机有哪些」归一后剩「华为最新的旗舰手机有」→ 长句直接发给引擎。
     */
    private val QUERY_FILLERS = listOf(
        "有哪些", "哪几款", "有没有", "什么", "这个", "那个", "这款", "那款",
        "的", "地", "得", "了", "吗", "呢", "啊", "吧", "呀", "款", "有",
    )

    /**
     * vc66：只能修饰别人、自己不能当检索主题的「裸属性词」。整句只剩这些 → 省略/指代句。
     * 例：「多少钱」「价格」「怎么样」「贵不贵」。
     */
    private val ELLIPSIS_CORE = listOf(
        "多少钱", "什么价格", "价格多少", "卖多少", "贵不贵", "怎么样", "如何",
        "什么时候", "多大", "多重", "有几", "多少", "价格",
    )

    /** 显式搜索动词命中（不问主题）。 */
    fun explicit(text: String): Boolean = SEARCH_VERBS.any { text.contains(it, ignoreCase = true) }

    /** 时效词命中（不含显式动词也触发——「美联储最新利率」必须联网）。 */
    fun timely(text: String): Boolean = TIMELY_WORDS.any { text.contains(it, ignoreCase = true) }

    /** 写作/翻译请求（时效词不据此短路联网）。 */
    fun writeLike(text: String): Boolean = WRITE_CUES.any { text.contains(it, ignoreCase = true) }

    /**
     * vc73：事实问句线索。1222 真机实锤：4B 对人名/年代类知识问句只会凭记忆编
     * （1923年法国总统→编「阿尔芒·哈比希」），S0 写「先联网」也不调工具——prompt 路由
     * 对小模型无效，与 vc56 同理必须确定性接管。两类触发：
     *  ① 「\d{3,4}年」——带具体年份的问句，答案不易过期但极易记错；
     *  ② 问源问句（是谁/哪一年/哪位/第几任/谁提出…）。
     * 含「我/你」的一律不算（记忆/寒暄问句：「我爸爸是谁」「你是谁」），写作类仍由
     * [writeLike] 拦（「写一篇1923年的故事」不联网）。
     */
    private val FACT_CUES = listOf(
        "哪一年", "哪年", "哪位", "第几任", "谁发明", "谁提出", "谁写的", "谁画的", "谁担任",
        // i18n Beta：英文问源线索
        "which year", "what year", "who invented", "who discovered", "who proposed",
        "who wrote", "who painted", "who was the", "who is the", "first president",
    )
    private val YEAR_RE = Regex("""\d{3,4}年""")

    /** 事实问句命中（人名/年代/归属类，先联网防编造）。 */
    fun factLike(text: String): Boolean {
        if (text.contains("我") || text.contains("你") ||
            text.contains("you", ignoreCase = true) || text.contains("my", ignoreCase = true) ||
            text.contains(" am i", ignoreCase = true)
        ) return false
        return YEAR_RE.containsMatchIn(text) ||
            FACT_CUES.any { text.contains(it, ignoreCase = true) } ||
            text.contains("是谁")
    }

    /** 该轮是否确定性短路联网。vc88：写作/翻译/总结任务一律优先——「搜索」二字出现在
     *  被粘贴的材料里（助手回复的「提供的搜索结果中」）不算显式搜索动词，explicit 同样
     *  要吃 [writeLike] 拦截，否则 chips 翻译/总结整轮被联网短路劫持（vc87 真机实锤）。 */
    fun hit(text: String): Boolean =
        (explicit(text) || timely(text) || factLike(text)) && !writeLike(text)

    /** 去掉口语虚词/量词后压空格（确定性，纯函数）。 */
    private fun cleanQuery(q: String): String {
        var s = q
        for (w in QUERY_FILLERS) s = s.replace(w, "")
        return s.split(' ', '\u3000', '\t', '\n').filter { it.isNotEmpty() }.joinToString(" ")
    }

    /**
     * 省略/指代句：剥掉搜索动词、提问词、虚词后，只剩「裸属性词」或为空 → 没有主语，
     * 必须靠上下文才能成立。「华为旗舰手机多少钱」不命中（剥完还剩「华为旗舰手机」）。
     */
    fun isEllipsis(text: String?): Boolean {
        val t = text ?: return false
        val base = cleanQuery(normalizeWithoutVerbs(t))
        if (base.isEmpty()) return false
        var rest = base
        for (w in ELLIPSIS_CORE) rest = rest.replace(w, " ")
        return rest.none { !it.isWhitespace() }
    }

    /**
     * 确定性 query：剥寒暄/动词/标点 → 复用 WebSearchTool.normalize（提问词黑名单/全角归一/
     * 截 200）→ 再剥虚词/量词（vc66）。剥完不足 2 字退回原句归一结果（不猜）。
     * empty = 无可检索内容。
     *
     * vc66：句是省略/指代句且给了 [prevUser]（上一轮用户问题）→ 用上轮问题的主题词补回主语，
     * 否则就拿「多少钱」这种无主语词去搜。没上文则原样返回（调用方据 isEllipsis 决定不短路）。
     */
    fun query(text: String, prevUser: String? = null): String {
        val base = cleanQuery(normalizeWithoutVerbs(text))
        if (!isEllipsis(text) || prevUser.isNullOrBlank()) return base
        val topic = cleanQuery(normalizeWithoutVerbs(prevUser))
        if (topic.isEmpty() || topic == base) return base
        return (topic + " " + base).trim()
    }

    /** 剥搜索动词 → WebSearchTool.normalize（不含虚词清洗）。 */
    private fun normalizeWithoutVerbs(text: String): String {
        var s = text
        for (w in SEARCH_VERBS) s = s.replace(w, " ")
        return WebSearchTool.normalize(s)
    }
}
