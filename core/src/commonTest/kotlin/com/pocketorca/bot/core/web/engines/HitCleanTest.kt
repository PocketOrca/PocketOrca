package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** vc53 共用清洗流水线单测（五步：归一/去参/双重去重/模式垃圾/限长）。 */
class HitCleanTest {

    @Test
    fun normalizeFieldStripsEmAndEscapes() {
        assertEquals("新冠疫苗接种", HitClean.normalizeField("<em>新冠疫苗</em>接种"))
        assertEquals("a/b\"c", HitClean.normalizeField("a\\/b\\\"c"))
        assertEquals("标题", HitClean.normalizeField(" 标题 "))
    }

    @Test
    fun normalizeUrlStripsTrackingAndFragment() {
        assertEquals("https://a.com/x", HitClean.normalizeUrl("https://a.com/x?utm_source=r&spm=1#frag"))
        assertEquals("https://a.com/x", HitClean.normalizeUrl("https://a.com/x?utm_source=r"))
        // 业务参数不剥
        assertEquals("https://a.com/x?id=3", HitClean.normalizeUrl("https://a.com/x?id=3&utm_source=r"))
    }

    @Test
    fun dedupesByUrlAndTitleGrams() {
        val hits = listOf(
            SearchHit("美联储年内二次加息落地 点阵图暗示明年或再加两次", "https://a.com/1", "x"),
            SearchHit("美联储年内二次加息落地 点阵图暗示明年再加", "https://b.com/2", "y"), // 标题 8-gram 高度重叠
            SearchHit("美联储维持利率不变", "https://a.com/1?utm_source=x", "z"), // URL 相同（去参后）
            SearchHit("完全不同的另一条新闻标题内容", "https://c.com/3", "w"),
        )
        val out = HitClean.clean(hits, 6)
        assertEquals(listOf("https://a.com/1", "https://c.com/3"), out.map { it.url })
    }

    @Test
    fun patternJunkFiltered() {
        val hits = listOf(
            SearchHit("您遇到了什么问题-搜索反馈", "https://a.com/fb", "x"),
            SearchHit("正常标题足够长", "https://a.com/ok", "y"),
        )
        val out = HitClean.clean(hits, 6)
        assertEquals(listOf("https://a.com/ok"), out.map { it.url })
    }

    @Test
    fun shortTitleAndLimitEnforced() {
        val hits = (1..8).map { SearchHit("短", "https://a.com/$it", "x") } + SearchHit("合格标题不止四个字一", "https://b.com/ok", "y")
        val out = HitClean.clean(hits, 6)
        // 短标题(<4)全滤；limit 只约束最终条数
        assertEquals(1, out.size)
        assertTrue(out.single().url.contains("b.com"))
    }
}
