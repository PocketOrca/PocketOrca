package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * vc51 回归：SearchRegistry.relevant 相关性硬校验（1215 搜索引擎垃圾治理）。
 * 四个场景全部来自 1215 VM 实测的垃圾形态，逐字钉死，勿删。
 */
class SearchRegistryRelevanceTest {

    private fun hits(vararg pairs: Pair<String, String>) =
        pairs.map { SearchHit(it.first, it.second, "") }

    @Test
    fun bingDictionaryGarbageForBenzemaMustReject() {
        // 1215 实测：cn.bing.com「本泽马 现状」返回单字「本」字典页
        val garbage = hits(
            "本（汉语文字）_百度百科" to "https://baike.baidu.com/item/%E6%9C%AC",
            "本（běn）- 本的意思与解释 | 汉语国学" to "https://www.hancibao.com/zi/672c",
        )
        assertFalse(SearchRegistry.relevant("本泽马 现状", garbage))
        assertFalse(SearchRegistry.relevant("本泽马最新动态", garbage))
    }

    @Test
    fun unrelatedCommercialGarbageMustReject() {
        // 1215 实测：「Benzema transfer news」→ 白酒广告；「Benzema club」→ CS2 饰品/租号
        val liquor = hits("宣酒6 40度浓香型白酒 小窖酿造纯粮食酒口粮酒" to "https://xj.example.com")
        assertFalse(SearchRegistry.relevant("Benzema transfer news", liquor))
        val skin = hits("悠悠有品饰品交易平台｜CS2饰品交易" to "https://uu.example.com")
        assertFalse(SearchRegistry.relevant("Benzema club", skin))
    }

    @Test
    fun realHitsMustAccept() {
        val good = hits(
            "重磅解约！本泽马加盟新月仅半年就走，38岁金球先生或退役" to "https://news.qq.com/rain/a/20260831A0165E00",
            "Karim Benzema - Player profile" to "https://www.transfermarkt.com/karim-benzema",
        )
        assertTrue(SearchRegistry.relevant("本泽马 最新动态", good))
        assertTrue(SearchRegistry.relevant("本泽马最新动态", good))
        assertTrue(SearchRegistry.relevant("Karim Benzema football news", good))
        assertTrue(SearchRegistry.relevant("Benzema club", good))
    }

    @Test
    fun commonChineseQueriesStillAccept() {
        // 常规组合查询不得被误杀
        val hotpot = hits("重庆当地人最认可的火锅店是哪些？ - 知乎" to "https://zhihu.example.com")
        assertTrue(SearchRegistry.relevant("重庆 火锅 推荐", hotpot))
        // 全无中文片段和英文词的查询直接放行（如纯数字/短词）
        assertTrue(SearchRegistry.relevant("2026", hits("2026年日历" to "https://x.example.com")))
    }

    @Test
    fun shortQueryNeedsMoreThanOneGram() {
        // vc66：只命中一个泛词（含「华为」的无关页）不再放行——要求命中 ≥min(2, grams) 个 2-gram
        val noise = hits("华为公司发展历程回顾" to "https://x.example.com")
        assertFalse(SearchRegistry.relevant("华为 价格", noise))
        val real = hits("华为旗舰手机价格表 - 官网" to "https://consumer.huawei.com")
        assertTrue(SearchRegistry.relevant("华为 价格", real))
    }

    @Test
    fun knownTradeoffBrandMismatchGoesEmpty() {
        // 已知代价（vc51 注释钉死）：中文名查询命中英文站 → 判不相关 → 走完 failover 如实报空
        val en = hits("Hikvision USA - Leading" to "https://hikvision.example.com")
        assertFalse(SearchRegistry.relevant("海康威视 2026 财报", en))
    }
}
