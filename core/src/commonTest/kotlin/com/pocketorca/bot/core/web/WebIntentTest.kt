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
}
