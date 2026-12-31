package com.pocketorca.bot.core.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** vc56 联网确定性意图：规则表钉住（触发词/时效词/query 抽取）。 */
class WebIntentTest {

    @Test
    fun explicitSearchVerbsAlwaysHit() {
        for (t in listOf("查一下成都美食", "搜一下海康威视", "帮我查个天气", "搜索最新新闻", "查查汇率")) {
            assertTrue(WebIntent.explicit(t), t)
            assertTrue(WebIntent.hit(t), t)
        }
    }

    @Test
    fun timelyWordsHitWithoutVerbs() {
        for (t in listOf("美联储最新利率", "今天有什么新闻", "海康威视财报", "美联储利率", "茅台股价")) {
            assertTrue(WebIntent.timely(t), t)
            assertTrue(WebIntent.hit(t), t)
        }
    }

    @Test
    fun smallTalkDoesNotTrigger() {
        for (t in listOf("今天好累", "我现在在上班", "介绍一下你自己", "我的车是什么")) {
            assertFalse(WebIntent.hit(t), t)
        }
    }

    @Test
    fun queryStripsVerbsAndQuestionWords() {
        // 「帮我查一下」整体吃掉（动词表+提问词黑名单双层剥）
        assertEquals("成都美食推荐", WebIntent.query("帮我查一下成都美食推荐"))
        assertTrue(WebIntent.query("美联储最新利率是多少").contains("美联储"))
        assertTrue(WebIntent.query("美联储最新利率是多少").contains("利率"))
    }

    @Test
    fun queryFallsBackWhenNothingLeftToSearch() {
        // 纯动词句（「查一下？」）剥完为空 → 返回空串，短路层据此放弃联网不瞎搜
        assertEquals("", WebIntent.query("查一下？"))
    }

    @Test
    fun timelyButExplicitVerbsDoNotDoubleStrip() {
        // 时效词在 query 里保留（fanout 补年份靠它）
        val q = WebIntent.query("最新新闻")
        assertTrue(q.contains("最新") || q.contains("新闻"), q)
    }

    /** vc66（1220 真机）：裸「多少钱」不是联网意图（无主语），且判为省略句；有上文时 query 回填主语。 */
    @Test
    fun barePriceFollowUpIsEllipsisAndBackfillsFromPreviousUserTurn() {
        assertFalse(WebIntent.timely("多少钱"))
        assertFalse(WebIntent.hit("多少钱"))
        assertTrue(WebIntent.isEllipsis("多少钱"))
        // 无上文：不猜，原样返回（调用方据 isEllipsis 放弃短路）
        assertEquals("多少钱", WebIntent.query("多少钱"))
        // 有上文：用上轮用户问题的主语补回
        assertEquals(
            "华为最新旗舰手机 多少钱",
            WebIntent.query("多少钱", "华为最新的旗舰手机有哪些"),
        )
        // 句子自己带主语 → 不是省略句，不受影响
        assertFalse(WebIntent.isEllipsis("华为旗舰手机多少钱"))
        assertFalse(WebIntent.isEllipsis("最新新闻"))
        assertFalse(WebIntent.isEllipsis("帮我查一下成都美食推荐"))
    }

    @Test
    fun queryStripsFillerParticles() {
        assertEquals("华为最新旗舰手机", WebIntent.query("帮我查一下华为最新的旗舰手机有哪些"))
    }

    /** vc62：翻译/写作句里的时效词只是被写的材料，不短路联网（真机「请把这段话逐句翻译成英文：今天天气很好…」被 TIME 检索带跑）。 */
    @Test
    fun writingOrTranslationRequestDoesNotTriggerTimelyShortcut() {
        val samples = listOf(
            "请把这句话翻译成英文：我每天早上六点去公园跑步。",
            "请把下面这段话逐句翻译成英文：今天天气很好，我去公园散步，看到很多人在锻炼身体。",
            "帮我写一篇关于今天天气的散文",
            "写一篇关于最新款手机发布的短文",
        )
        for (t in samples) {
            assertTrue(WebIntent.writeLike(t), "样例应判写作/翻译: $t")
            assertFalse(WebIntent.hit(t), "写作/翻译句不应触发联网短路: $t")
        }
        // 带时效词的翻译句：旧逻辑会走 timely 短路（真机复现）
        assertTrue(WebIntent.timely("请把下面这段话逐句翻译成英文：今天天气很好，我去公园散步。"))
        assertTrue(WebIntent.timely("帮我写一篇关于今天天气的散文"))
        // 显式搜索动词仍最优先
        assertTrue(WebIntent.hit("帮我查一下最新汇率"))
        // vc88 口径：写作/翻译线索优先，explicit 不再越过 writeLike（vc87 真机：chips 翻译
        // 粘贴的材料里含「提供的搜索结果中」→ explicit 劫持整轮去联网）。
        assertFalse(WebIntent.hit("翻译一下「最新新闻」这个短语，并帮我查一下它的出处"))
    }

    /** vc88（vc87 真机实锤）：chips 点填「模板+粘贴材料」被联网短路劫持——材料里带
     *  「搜索」二字（助手回复「提供的搜索结果中」）或时效词时，翻译/总结任务必须照常
     *  交给模型，不得短路联网。 */
    @Test
    fun chipTemplatesWithPastedMaterialNeverWebShortcut() {
        val material = "根据提供的素材，没查到1923年法国总统是谁。\n提供的搜索结果中：摘要1主要涉及维希政府；" +
            "摘要2提到1923年12月21日孙中山在怀士堂演讲；摘要3提到戴高乐侄子出生于1923年。最新报道可查。"
        val chips = listOf("翻译成英文：$material", "总结下面的内容：$material", "改写得更通顺：$material")
        for (t in chips) {
            assertTrue(WebIntent.writeLike(t), "chips 模板句应判写作类: $t")
            assertFalse(WebIntent.hit(t), "chips 任务不得被联网短路劫持: $t")
        }
        // 写作类拦网不殃及纯搜索句
        assertTrue(WebIntent.hit("帮我查一下词典软件哪个好用"))
    }

    /** vc73（1222 真机）：4B 对人名/年代类知识问句只会凭记忆编（1923年法国总统→编「阿尔芒·哈比希」），S0 写「先联网」也不调工具 → 路由确定性接管。 */
    @Test
    fun factQuestionsTriggerWebShortcut() {
        // 年份问句
        assertTrue(WebIntent.factLike("1923年法国总统是谁？"))
        assertTrue(WebIntent.hit("1923年法国总统是谁？"))
        assertTrue(WebIntent.hit("1949年中国发生了什么大事"))
        // 问源问句
        assertTrue(WebIntent.hit("法国现任总统是谁"))
        assertTrue(WebIntent.hit("苹果是谁的公司"))
        assertTrue(WebIntent.hit("相对论是谁提出的"))
        assertTrue(WebIntent.hit("中国第一任总理是哪年上任的"))
        assertTrue(WebIntent.hit("英国第一位女首相是哪位"))
        assertTrue(WebIntent.hit("开国大典是哪一年"))
        // 第一/二人称 → 记忆/寒暄问句，不联网
        assertFalse(WebIntent.hit("我爸爸是谁"))
        assertFalse(WebIntent.hit("你是谁"))
        assertFalse(WebIntent.factLike("我的女儿生日是哪一年"))
        // 写作类仍拦
        assertFalse(WebIntent.hit("写一篇关于1923年历史的短文"))
        // 原有时效行为不变
        assertTrue(WebIntent.hit("美联储最新利率是多少"))
    }
}
