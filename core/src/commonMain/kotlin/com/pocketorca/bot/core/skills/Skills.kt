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

    /** 内置 3 个技能（calendar_assist 撞权限、daily_brief 无信息源，已剔除）。 */
    val all: List<Skill> = listOf(
        Skill(
            id = "note_organize",
            // 注意：不含「记一下/帮我记」——那两句由 WriteIntent 确定性写入事实层（vc21），
            // 技能再让模型调 note 会双写、口径冲突。
            triggers = listOf("便签", "待办", "清单", "整理笔记", "备忘", "记下来", "记到便签", "列一下待办"),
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
            triggers = listOf("算一下", "算算", "计算", "多少钱", "等于多少", "加减", "乘以", "除以", "记账", "总共花了", "合计"),
            body = """
                # 技能：记账算账（simple_calc）
                ## 触发条件
                用户要做算术、算总价、算账、比较金额。
                ## 步骤
                1. 把用户给的数量与金额整理成一个表达式（例：23.5*4+18）。
                2. 调用 calc 工具，expr 填表达式（只支持 + - * / % 和括号）。
                3. 若用户还要把结果记下来，再调用 note（最多一次）。
                ## 允许工具
                calc、note
                ## 输出格式
                「<表达式> = <结果>」，需要时补一句「已记到便签」。数字不要自己心算，必须用 calc。
            """.trimIndent(),
        ),
        Skill(
            id = "web_lookup",
            triggers = listOf("查一下", "查查", "搜一下", "搜索", "最新", "新闻", "多少钱一", "现在几点", "今天几号", "天气"),
            body = """
                # 技能：联网查（web_lookup）
                ## 触发条件
                用户问需要实时/外部信息的事（新闻、价格、天气、今天的日期时间）。
                ## 步骤
                1. 日期时间类问题先用 now 工具拿准确时间，不要猜。
                2. 需要外部信息时调用 web_search（v0.1.0 若工具列表里没有，就如实说「我现在还没法联网查」）。
                3. 拿到结果后用一两句话总结，不贴原始网页。
                ## 允许工具
                now、web_search
                ## 输出格式
                先给答案，再补一句来源或时间；查不到就直说查不到，不要编。
            """.trimIndent(),
        ),
    )

    /**
     * 纯函数：命中哪个技能。命中数最多者胜；同分按 [all] 顺序（确定性）。
     * 空文本、无命中返回 null。
     */
    fun match(text: String, skills: List<Skill> = all): Skill? {
        val t = text.trim()
        if (t.isEmpty()) return null
        var best: Skill? = null
        var bestHits = 0
        for (s in skills) {
            var hits = 0
            for (tr in s.triggers) if (tr.isNotEmpty() && t.contains(tr)) hits++
            if (hits > bestHits) {
                best = s
                bestHits = hits
            }
        }
        return best
    }

    /** 组装注入块正文：带前缀、带执行叮嘱（短链路：做完一句话说结果）。 */
    fun block(skill: Skill): String =
        INJECT_PREFIX + "当前任务适用技能「" + skill.id + "」，请按下面步骤执行：\n\n" +
            skill.body.trim() +
            "\n\n（按步骤执行；调用工具失败不要空转。完成后用一句话告诉用户结果。）"
}
