package com.pocketorca.bot.core.skills

/**
 * 技能层（BRIEF-v0.1.0 模块 D）：程序性记忆。
 *
 * 形态：内置 SKILL.md 文本（触发条件 / 步骤 / 允许工具 / 输出格式），
 * [SkillLoader] 是**纯函数**——按用户这句话命中哪个技能，返回技能正文。
 * 模型自写 skill 属 v0.1.x，本版只做「能被加载使用」。
 *
 * 注入铁律（vc21 实测教训）：
 *  - 技能块只能作**独立 role=user 消息**追加在用户问题之后（Qwen 模板禁第二条 system，实测 500）；
 *  - 必须以 [INJECT_PREFIX] 开头，否则 MemoLogic.lastUserText 会把它当用户问题去检索事实。
 */
object Skills {
    /** 注入前缀：与 MemoLogic 的跳过规则共用同一字面量口径。 */
    const val INJECT_PREFIX = "【系统注入·技能】"

    data class Skill(
        val id: String,
        /** 命中触发词任一即可；中文按子串匹配。 */
        val triggers: List<String>,
        /** SKILL.md 正文（含 触发条件/步骤/允许工具/输出格式 四段）。 */
        val body: String,
    )

    /** 「读/打开已保存文章」线索：命中时 write_article 不参与匹配（vc60）。 */
    private val READ_MARKER = Regex("(读一下|读一读|读给我|念一下|念给|打开|那篇|这篇|再读|原样|读出来|给我读)")

    /** 内置 3 个技能（calendar_assist 撞权限、daily_brief 无信息源，已剔除）。 */
    val all: List<Skill> = listOf(
        Skill(
            id = "note_organize",
            // 注意：不含「记一下/帮我记」——那两句由 WriteIntent 确定性写入事实层（vc21），
            // 技能再让模型调 note 会双写、口径冲突。
            triggers = listOf("便签", "待办", "清单", "整理笔记", "备忘", "记下来", "记到便签", "列一下待办", "note", "to-do", "todo", "checklist", "my notes"),
            body = """
                # 技能：便签整理（note_organize）
                ## 触发条件
                用户想把某件事记下来、列待办、或者要看已有的便签/待办清单。
                ## 步骤
                1. 若用户要记内容：调用 note 工具，text 填用户原话里的要点（不要加自己的解释）。
                2. 若用户要看清单：调用 note 工具，action=list。
                3. 一次只调一次 note，不要重复调用。
                ## 允许工具
                note
                ## 输出格式
                记成功：「已记到便签：<要点>」；看清单：按行列出，不编造条目。
            """.trimIndent(),
        ),
        Skill(
            id = "simple_calc",
            // vc66（1220 真机）：去掉裸「多少钱」——无主语追问（「华为旗舰手机」→「多少钱」）
            // 曾把整句拉进记账技能，模型去调 calc 算了个不相干的东西。算账类由「算一下/总共花了/合计」等承接触发。
            triggers = listOf("算一下", "算算", "计算", "等于多少", "加减", "乘以", "除以", "记账", "总共花了", "合计", "calculate", "equals", "total", "sum", "how much is"),
            body = """
                # 技能：记账算账（simple_calc）
                ## 触发条件
                用户要做算术、算总价、算账、比较金额。
                ## 步骤
                1. 把用户给的数量与金额整理成一个表达式（例：23.5*4+18）。
                2. 调用 calc 工具，expr 填表达式（只支持 + - * / % 和括号）。
                3. 只有用户明确说「记到便签/记一下结果」时才调用 note（最多一次）；没要求就不要调用 note。
                ## 允许工具
                calc、note
                ## 输出格式
                「<表达式> = <结果>」。用户没要求记录时不要提便签、不要说「已记到便签」。数字不要自己心算，必须用 calc。
            """.trimIndent(),
        ),
        Skill(
            id = "web_lookup",
            // W4（任务书 v3 §4）：时效词扩充——利率/汇率/财报/股价/比分/发布进 triggers
            triggers = listOf("查一下", "查查", "搜一下", "搜索", "最新", "新闻", "多少钱一", "现在几点", "今天几号", "天气", "search", "latest", "news", "weather", "price of", "look up",
                "利率", "汇率", "财报", "股价", "比分", "发布"),
            body = """
                # 技能：联网研究（web_lookup）
                ## 触发条件
                用户问需要实时/外部信息的事（新闻、价格、天气、利率、汇率、财报、股价、比分、新品发布、今天的日期时间）。
                ## 步骤
                1. 日期时间类问题先用 now 工具拿准确时间，不要猜。
                2. 需要外部信息时先调用 web_research（一次）：它会多源检索并整理带引用的素材块。
                3. 素材还不够、或来源里有没读过的关键链接时，用 open_url 深挖（最多 2 次）。
                4. 仍缺信息再换关键词调用 web_search（最多 2 次，不要重复同一查询）。
                5. 数字类信息（价格/利率/股价/比分等）以素材块里交叉验证后的结论为准；来源之间有分歧时必须明示「来源不一致」，不要擅自挑一个数。
                6. 人物/归属类事实（谁担任、谁提出、哪一年）：只按素材块回答，素材没写答案就如实说没查到，不要凭已有知识补；素材标注「来源不一致/仅单一来源」时必须如实转述该限制。
                7. 若工具列表里没有联网工具，如实说「我现在还没法联网查」，绝对不要编。
                8. 以上联网步骤正常合计不超过 5 轮，够用就停，不要空转。
                ## 允许工具
                now、web_research、open_url、web_search
                ## 输出格式
                先一句结论，再给要点 3-5 条（每条一句、行首「- 」）。用到素材的句子在句末标 [编号]（如 [1]，编号取素材块 [正文 N]/[摘要 N] 的 N）。最后另起一行写「来源：」，把实际用到的来源链接逐条附上；时效性问题每条来源标注页内日期。查不到或来源被拒就如实说，不要编。
            """.trimIndent(),
        ),
        Skill(
            id = "write_article",
            // M4（MEMORY-v2-1215）：写文章走产物层——save_artifact 是硬合同，回执必须带 artifact 指针
            // vc62：v0.1.1 去掉「翻译」触发词——真机「请把这句话翻译成英文」被拉进写文章技能，4B 回
            // 「I don't have access to save artifacts…」并把这句道歉自动落盘成垃圾产物（artifact:10）。
            // 翻译是聊天任务，直接译文即可，不是写文章。
            triggers = listOf("写文章", "写一篇", "介绍", "write an article", "write an essay", "write about"),
            body = """
                # 技能：写文章（write_article）
                ## 触发条件
                用户要写文章、写一篇东西、介绍某个主题。
                （若用户只是想读/打开已保存的旧文章——说「读一下/打开/念给我听/那篇」——不是本技能：调 list_artifacts 或 read_artifact，不要重写。）
                ## 步骤
                1. 需要外部事实时先检索：web_research（一次）；不够再用 open_url / web_search 补，合计不超过 5 轮，够用就停。
                2. 写完整正文（标题 + 分段正文），不要只给提纲。
                3. 写完必须调用 save_artifact：title=标题，kind=article，content=完整正文。正文写完但没调用 save_artifact = 没保存。
                4. 给用户的回执必须原样带产物指针：已保存：<标题>（artifact:<id> #<hash8>）。artifact 编号只能来自 save_artifact 的真实返回，不能自己编。
                5. 用户要修改/更新旧文章：先 read_artifact{id} 取原文 → 在原文上改 → 重新 save_artifact（新 id，旧件不覆盖）→ 回执给新指针。
                6. save_artifact 没真正成功之前，绝对不能说「已保存/已写好」。
                ## 允许工具
                web_research、open_url、web_search、save_artifact、read_artifact、list_artifacts
                ## 输出格式
                直接写完整正文（标题 + 分段正文）。不要自己写「已保存…」回执行，也不要编 artifact 编号——真正落盘后系统会补上。
            """.trimIndent(),
        ),
    )

    /**
     * 纯函数：命中的全部技能，按 triggers 命中数降序（同分按 [all] 顺序，确定性）。
     * P1-6（AUDIT-1213 缺陷⑥）：「算一下 23×4 记到便签」本来同时需要 simple_calc 与 note_organize，
     * 旧 match 只给一个 → 另一段步骤丢失。
     *
     * @param maxSkills 最多注入几个（默认 2：再多小模型也扛不住，且会互相抢步骤）
     */
    fun matchAll(text: String, skills: List<Skill> = all, maxSkills: Int = 2): List<Skill> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        // vc60：读/打开旧文章的话不是「写文章」——「把《PocketOrca-LLM 介绍》那篇读一下」曾被
        // 触发词「介绍」拉进 write_article，4B 重写并另存了重复产物（artifact:3）。
        val readMarker = READ_MARKER.containsMatchIn(t)
        val scored = skills.map { s -> s to s.triggers.count { it.isNotEmpty() && t.contains(it, ignoreCase = true) } }
            .filter { it.second > 0 }
            .filter { !(readMarker && it.first.id == "write_article") }
            .sortedWith(compareByDescending { it.second }) // sortedWith 稳定：同分保序
        return scored.take(maxSkills.coerceAtLeast(1)).map { it.first }
    }

    /** 单个技能（旧入口，保留兼容）。 */
    fun match(text: String, skills: List<Skill> = all): Skill? = matchAll(text, skills, 1).firstOrNull()

    /**
     * 组装注入块正文：带前缀、带执行叮嘱（短链路：做完一句话说结果）。
     *
     * @param hasWebSearch 注册表里有没有 web_search；没有时把 web_lookup 的联网步骤剥掉
     *        （W4 起联网步骤含 web_research/open_url，一并剥），换成「如实说查不到」
     *        ——否则模型会照着步骤去调一个不存在的工具（audit 缺陷⑥后半）。
     */
    fun block(skill: Skill, hasWebSearch: Boolean = true): String {
        var body = skill.body.trim()
        if (!hasWebSearch && skill.id == "web_lookup") {
            body = body.split('\n')
                .filter { !it.contains("web_research") && !it.contains("open_url") && !it.contains("web_search") }
                .joinToString("\n")
                .trim()
            body += "\n\n（当前版本没有联网工具：涉及实时/外部信息时如实告诉用户你查不到，绝对不要编。日期时间仍可用 now 工具。）"
        }
        // 联网技能的「一句话」会直接压掉要点列表（vc246 实测：新闻被压成三句分号堆砌），
        // 所以只对非联网技能保留一句收尾。
        val tail = if (skill.id == "web_lookup") {
            "\n\n（按步骤执行；调用工具失败不要空转。完成后严格按上面的输出格式作答，要点不要省。）"
        } else if (skill.id == "write_article") {
            "\n\n（按步骤执行；正文必须调用 save_artifact 落成产物，回执必须带 artifact 指针；未真正保存前不要说「已保存」。）"
        } else {
            "\n\n（按步骤执行；调用工具失败不要空转。完成后用一句话告诉用户结果。）"
        }
        return INJECT_PREFIX + "当前任务适用技能「" + skill.id + "」，请按下面步骤执行：\n\n" +
            body + tail
    }
}