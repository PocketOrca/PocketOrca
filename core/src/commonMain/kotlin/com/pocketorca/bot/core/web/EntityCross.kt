package com.pocketorca.bot.core.web

/**
 * P2（v0.1.1 任务书 §P2-1）实体级交叉验证——NumberCross 的同族扩展，覆盖「人物/归属类」事实
 * （1923 法国总统是谁、相对论谁提出…）。1230 取证：该类查询 sogou 零结果、baidu 片段不含答案、
 * 一手页多为反爬空壳——素材层没有答案时 4B 会硬编（vc73 实锤「杜美格」），prompt 禁令无效
 * （反复教训：必须代码层硬拦），所以本类产出是**确定性标注**进素材块，不是靠模型自觉。
 *
 * 抽取口径（保守，宁漏勿误）：
 * - CJK 名：紧邻归属动词（担任/出任/就任/当选/是/为/：）或角色词（总统/总理/作者…）后的 2-6 字串；
 * - 拉丁名：2-3 个首字母大写词（含停用词表过滤普通短语）。
 * 分歧→「来源不一致：A 说 X，B 说 Y」；唯一候选且多源在场→「仅单一来源提及」；两案都不给唯一结论。
 */
object EntityCross {

    /** 归属/角色触发词（query 与正文两侧共用）。 */
    private val ROLE = Regex(
        "总统|总理|首相|主席|国王|女王|市长|省长|院长|校长|作者|编剧|导演|提出者|发明者|创始人|冠军|得主|获得者|主演|设计师|总编辑|指挥官|将军",
    )

    /** 名字在归属动词前：「米勒兰…担任/出任/就任/当选」。 */
    private val NAME_BEFORE = Regex("([\\u4e00-\\u9fff]{2,6})(?:担任|出任|就任|当选)")

    /** 名字紧贴角色词后，连接词必须在场（防抓到职位前缀）：「总统是X / 总统的是X / 总统：X」。 */
    private val ROLE_WORDS = "总统|总理|首相|主席|国王|女王|市长|省长|院长|校长|作者|编剧|导演|提出者|发明者|创始人|冠军|得主|获得者|主演|设计师|指挥官|将军"
    private val NAME_AFTER = Regex(
        "(?:$ROLE_WORDS)(?:的(?:是|为|叫)|(?:是|为|叫)(?=[\\u4e00-\\u9fff])|：|:|——|\\s+)([\\u4e00-\\u9fff]{2,6})",
    )

    /** 引述型：「资料说是X / 文中提到X / 答案是X」。 */
    private val NAME_CITE = Regex(
        "(?:说是|提到|指出|写的是|答案是|见于|记载为)([\\u4e00-\\u9fff]{2,6})",
    )

    /** 拉丁人名：2-3 个首字母大写词。 */
    private val LATIN = Regex("\\b[A-Z][a-zà-ÿ']+(?:\\s+[A-Z][a-zà-ÿ']+){1,2}\\b")

    /** 拉丁停用词：地名/机构/常见短语首词，命中即整段不取名。 */
    private val LATIN_STOP = setOf(
        "The", "United", "New", "San", "Los", "World", "France", "French", "China", "Chinese",
        "Paris", "Europe", "European", "Great", "North", "South", "President", "Prime",
        "Source", "Sources", "Read", "More", "Image", "Video", "Reuters", "BBC", "CNN", "Google",
    )

    /** 一条源内抽到的候选名（已去重，剥掉粘连的「的/是/为/叫/了」前缀）。 */
    fun candidates(text: String): Set<String> {
        val raw = LinkedHashSet<String>()
        for (m in NAME_BEFORE.findAll(text)) raw.add(m.groupValues[1])
        for (m in NAME_AFTER.findAll(text)) raw.add(m.groupValues[1])
        for (m in NAME_CITE.findAll(text)) raw.add(m.groupValues[1])
        for (m in LATIN.findAll(text)) {
            val name = m.value
            val words = name.split(" ")
            if (words.any { it in LATIN_STOP }) continue
            if (ROLE.containsMatchIn(name)) continue
            raw.add(name)
        }
        // 候选剥前缀 + 剔含角色词（如「法国总统」=职位不是人名）与单字
        return raw.map { it.replace(Regex("^[的是为叫了已对说与和]"), "") }
            .filter { it.length >= 2 && !ROLE.containsMatchIn(it) }
            .toSet()
    }

    /**
     * 逐源比对。sources = [(来源名, 正文/摘要)]。与 NumberCross 同法：同名 ≥2 源=一致；
     * ≥2 个互不相同候选=分歧；唯一候选且来源 ≥2=单一来源。无候选返回空串。
     */
    fun annotate(query: String, sources: List<Pair<String, String>>): String {
        if (!ROLE.containsMatchIn(query) && !query.contains("谁") && !query.contains("哪位")) return ""
        val perSource = sources.map { (name, text) -> name to candidates(text) }
        val all = perSource.flatMap { it.second }.toSet()
        if (all.isEmpty()) return ""

        val agreeNames = all.filter { name -> perSource.count { name in it.second } >= 2 }
        val disagree = (all - agreeNames.toSet())
        val lines = mutableListOf<String>()
        if (disagree.size >= 2 && agreeNames.isEmpty()) {
            // 互不相同的候选各自只有一源 → 无法裁决，明示
            val shown = perSource.filter { it.second.isNotEmpty() }
                .joinToString("，") { "${it.first} 提到 ${it.second.joinToString("/")}" }
            lines.add("来源不一致：$shown。请以来源原文为准，不要自行取舍。")
        }
        val onlyOne = all.filter { perSource.count { s -> it in s.second } == 1 }
        if (agreeNames.isEmpty() && onlyOne.size == 1 && sources.size >= 2) {
            lines.add("仅 1 个来源提到「${onlyOne.first()}」，未经多源交叉验证，表述时必须注明只此一说。")
        }
        if (lines.isEmpty()) return ""
        return "\n\n[事实交叉验证] " + lines.joinToString("；")
    }
}
