package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

/**
 * vc53 SogouEngine 离线单测：fixture 逐字节抽取自 1215 真机捕获页
 * （m.sogou.com/web/searchList.jsp 实抓 HTML 的结果数据岛），非手写。
 * 线上连通性属 BingEngineLiveTest 同级 Live 测试，不在门禁分母。
 */
class SogouEngineTest {

    companion object {
        // 真实结果岛：政府页（含 <em> 命中标记 + 发布日期）
        const val ISLAND_YISHUI = """{"shouldShowTime":true,"isWangpan":false,"icon":"","url":"http:\/\/www.yishui.gov.cn\/info\/9170\/292189.htm","title":"<em>新冠疫苗</em>接种明白纸-欢迎您来到沂水县人民政府","isHitExp":false,"content":"另一方面,通过有序接种<em>新冠疫苗</em>,可在人群中逐步建立起免疫屏障,阻断新冠肺炎的流行。 2.接种<em>新冠疫苗</em>安全吗? 每个疫苗的安全性、有效性都是有一定数据支撑的。<em>新冠疫苗</em>和其...","showSiteAndDate":{"showName":"山东临沂沂水县政府公众信息网","time":"2026-12-15"},"pdfUrl":"","showOfficialTag":false,"isOfficeHasSign":false,"isOfficeNotHasSign":false,"isBtnExp":false,"clampRow":2,"selectTabLinks":[],"cardInfo":{"classId":"30010582","ppvn":"","qqBrowserVersion":false,"isQB":false,"isQBSME":false,"isHarmonyQB":false,"needCallQB":true,"isIos":false,"isKingCard":"","supportNa":false,"supportWxApp":false,"currentUrl":"https:\/\/m.sogou.com\/web\/searchList.jsp?keyword=%E6%96%B0%E5%86%A0%E7%96%AB%E8%8B%97","userAgent":"Mozilla\/5.0 (Linux; Android 14; SM-S931U) AppleWebKit\/537.36 (KHTML, like Gecko) Chrome\/124.0 Mobile Safari\/537.36","videoAutoPlayType":"","conn":"unknown","pageNum":1,"oldQuery":"新冠疫苗","clk":"6","tcUrl":"./id=eb65bdc0-f858-11f1-8410-b1ad84d9a577/keyword=%E6%96%B0%E5%86%A0%E7%96%AB%E8%8B%97/sec=MLrDPyjUmEmB0fsNtBDqkA../entryTime=1797319621532/vr=30010582/tc?rcer=PSg3WGVy&&title=%E6%96%B0%E5%86%A0%E7%96%AB%E8%8B%97%E6%8E%A5%E7%A7%8D%E6%98%8E%E7%99%BD%E7%BA%B8-%E6%AC%A2%E8%BF%8E&dp=1&pno=1&pcurl=http%3A%2F%2Fwww.yishui.gov.cn%2Finfo%2F9170%2F292189.htm&","pid":"","titleExpType":2,"isNightMode":false,"isPcReact":false,"isAiSearch":false,"vfrom":"","resultExps":{"imageWidthExp":false,"cardPaddingExp":false,"novelExp":false,"summaryExp":true,"whiteBgExp":true},"isYuanbaoBot":false,"pcResultExps":{}},"isOpenUrlExp":false}"""
        // 同一结果重复出现（去重目标）
        const val ISLAND_YISHUI_DUP = """{"shouldShowTime":true,"isWangpan":false,"icon":"","url":"http:\/\/www.yishui.gov.cn\/info\/9170\/292189.htm","title":"<em>新冠疫苗</em>接种明白纸-欢迎您来到沂水县人民政府","isHitExp":false,"content":"另一方面,通过有序接种<em>新冠疫苗</em>,可在人群中逐步建立起免疫屏障,阻断新冠肺炎的流行。 2.接种<em>新冠疫苗</em>安全吗? 每个疫苗的安全性、有效性都是有一定数据支撑的。<em>新冠疫苗</em>和其...","showSiteAndDate":{"showName":"山东临沂沂水县政府公众信息网","time":"2026-12-15"},"pdfUrl":"","showOfficialTag":false,"isOfficeHasSign":false,"isOfficeNotHasSign":false,"isBtnExp":false,"clampRow":2,"selectTabLinks":[],"cardInfo":{"classId":"30010582","ppvn":"","qqBrowserVersion":false,"isQB":false,"isQBSME":false,"isHarmonyQB":false,"needCallQB":true,"isIos":false,"isKingCard":"","supportNa":false,"supportWxApp":false,"currentUrl":"https:\/\/m.sogou.com\/web\/searchList.jsp?keyword=%E6%96%B0%E5%86%A0%E7%96%AB%E8%8B%97","userAgent":"Mozilla\/5.0 (Linux; Android 14; SM-S931U) AppleWebKit\/537.36 (KHTML, like Gecko) Chrome\/124.0 Mobile Safari\/537.36","videoAutoPlayType":"","conn":"unknown","pageNum":1,"oldQuery":"新冠疫苗","clk":"6","tcUrl":"./id=eb65bdc0-f858-11f1-8410-b1ad84d9a577/keyword=%E6%96%B0%E5%86%A0%E7%96%AB%E8%8B%97/sec=MLrDPyjUmEmB0fsNtBDqkA../entryTime=1797319621532/vr=30010582/tc?rcer=PSg3WGVy&&title=%E6%96%B0%E5%86%A0%E7%96%AB%E8%8B%97%E6%8E%A5%E7%A7%8D%E6%98%8E%E7%99%BD%E7%BA%B8-%E6%AC%A2%E8%BF%8E&dp=1&pno=1&pcurl=http%3A%2F%2Fwww.yishui.gov.cn%2Finfo%2F9170%2F292189.htm&","pid":"","titleExpType":2,"isNightMode":false,"isPcReact":false,"isAiSearch":false,"vfrom":"","resultExps":{"imageWidthExp":false,"cardPaddingExp":false,"novelExp":false,"summaryExp":true,"whiteBgExp":true},"isYuanbaoBot":false,"pcResultExps":{}},"isOpenUrlExp":false}"""
        // 疾病卡片噪声（无独立 url 字段配对，深度嵌套）
        const val ISLAND_NOISE = """{"detail_data":{"detail_title":"新冠感染防护手册","detail_subtitle":"跟踪疾病趋势, 守护全家健康","detail_pic":""},"diseases":[{"disease_name":"新冠感染","trends_data":{"trends_disease_name":"新冠感染","trends_level":"开始上涨","trends_rise_day":"70.16%","trends_rise_week":"49.92%","trends_content":{"trends_content_name":"防护提醒","trends_content_data":[{"trends_content_title":"预防","trends_content_main":"飞沫传播，<em>接种新冠疫苗<\/em>、<em>佩戴口罩和勤洗手<\/em>是有效的防护措施"},{"trends_content_title":"治疗","trends_content_main":"对症用药，可在医生指导下使用<em>抗病毒药物Paxlovid（奈玛特韦\/利托那韦组合包装）<\/em>"}],"trends_like":"550"},"trends_statistics":[{"trend_date":"2026-10-15","trend_num":"115"},{"trend_date":"2026-10-18","trend_num":"87"},{"trend_date":"2026-10-21","trend_num":"119"},{"trend_date":"2026-10-24","trend_num":"153"},{"trend_date":"2026-10-27","trend_num":"106"},{"trend_date":"2026-10-30","trend_num":"154"},{"trend_date":"2026-11-02","trend_num":"124"},{"trend_date":"2026-11-05","trend_num":"0"},{"trend_date":"2026-11-08","trend_num":"134"},{"trend_date":"2026-11-11","trend_num":"182"},{"trend_date":"2026-11-14","trend_num":"67"},{"trend_date":"2026-11-17","trend_num":"169"},{"trend_date":"2026-11-20","trend_num":"115"},{"trend_date":"2026-11-23","trend_num":"161"},{"trend_date":"2026-11-26","trend_num":"128"},{"trend_date":"2026-11-29","trend_num":"160"},{"trend_date":"2026-12-02","trend_num":"134"},{"trend_date":"2026-12-05","trend_num":"147"},{"trend_date":"2026-12-08","trend_num":"98"},{"trend_date":"2026-12-09","trend_num":"141"},{"trend_dat"""
        // 英文查询结果岛（海康威视 ↔ Hikvision 跨语言命中）
        const val ISLAND_HIK = """{"shouldShowTime":true,"isWangpan":false,"icon":"","url":"https:\/\/www.hikvisionusa.com\/index.html","title":"<em>海康威视</em>引领智能物联新未来","isHitExp":false,"content":"了解更多 <em>海康威视</em>公益 让世界看见更多美好和希望 了解更多 全局管理,保障运转 为太仓打造智慧管廊解决方案 了解更多 <em>新闻</em>与活动 活动 浙江省制造业首个! <em>海康威视</em>荣获中国...","showSiteAndDate":{"showName":"www.hikvisionusa.com","time":"2026-12-15"},"pdfUrl":"","showOfficialTag":false,"isOfficeHasSign":false,"isOfficeNotHasSign":false,"isBtnExp":false,"clampRow":2,"selectTabLinks":[],"cardInfo":{"classId":"30010582","ppvn":"","qqBrowserVersion":false,"isQB":false,"isQBSME":false,"isHarmonyQB":false,"needCallQB":true,"isIos":false,"isKingCard":"","supportNa":false,"supportWxApp":false,"currentUrl":"https:\/\/m.sogou.com\/web\/searchList.jsp?keyword=hikvision+latest+news","userAgent":"Mozilla\/5.0 (Linux; Android 14; SM-S931U) AppleWebKit\/537.36 (KHTML, like Gecko) Chrome\/124.0 Mobile Safari\/537.36","videoAutoPlayType":"","conn":"unknown","pageNum":1,"oldQuery":"hikvision latest news","clk":"1","tcUrl":"./id=ef5399c0-f858-11f1-9b39-9bc6672d6293/keyword=hikvision%20latest%20news/sec=MLrDPyjUmElJAEWdZEO6Ag../entryTime=1797319628125/vr=30010582/tc?rcer=qFRM_CsO&&title=%E6%B5%B7%E5%BA%B7%E5%A8%81%E8%A7%86%E5%BC%95%E9%A2%86%E6%99%BA%E8%83%BD%E7%89%A9%E8%81%94%E6%96%B0&dp=1&pno=1&pcurl=https%3A%2F%2Fwww.hikvisionusa.com%2Findex.html&","pid":"","titleExpType":2,"isNightMode":false,"isPcReact":false,"isAiSearch":false,"vfrom":"","resultExps":{"imageWidthExp":false,"cardPaddingExp":false,"novelExp":false,"summaryExp":true,"whiteBgExp":true},"isYuanbaoBot":false,"pcResultExps":{}},"isOpenUrlExp":false}"""

        fun page(vararg islands: String): String = islands.joinToString("\n") { "<script id=\"data-x\" type=\"application/json\">$it</script>" }
    }

    @Test
    fun parsesRealFixtureStrippingEmAndAppendingDate() {
        val hits = SogouEngine.parse(page(ISLAND_YISHUI, ISLAND_NOISE), 6)
        val yishui = hits.first { it.url.contains("yishui.gov.cn") }
        assertEquals("http://www.yishui.gov.cn/info/9170/292189.htm", yishui.url)
        assertTrue(!yishui.title.contains("<em>"), "命中标记必须剥掉")
        assertTrue(yishui.title.contains("新冠疫苗接种明白纸"))
        assertTrue(Regex("发布于 20\\d{2}-\\d{2}-\\d{2}").containsMatchIn(yishui.snippet), "发布日期要进 snippet 喂新鲜度")
    }

    @Test
    fun duplicateUrlIsDeduped() {
        val hits = SogouEngine.parse(page(ISLAND_YISHUI, ISLAND_YISHUI_DUP, ISLAND_NOISE), 6)
        assertEquals(1, hits.count { it.url.contains("yishui.gov.cn") })
    }

    @Test
    fun englishQueryFixtureParses() {
        val hits = SogouEngine.parse(page(ISLAND_HIK), 6)
        assertTrue(hits.any { it.url.contains("hikvisionusa.com") })
        assertTrue(hits.first().title.contains("海康威视"))
    }

    @Test
    fun captchaPageClassifiedBlocked() {
        val e = assertFailsWith<WebLookupError> {
            SogouEngine.parse("<html>请输入验证码</html>", 6).let { if (it.isEmpty()) SogouEngine.classifyEmpty("<html>请输入验证码</html>") }
        }
        assertEquals(WebErrors.SEARCH_BLOCKED, e.code)
    }

    @Test
    fun unrecognizedPageClassifiedParseFailed() {
        val html = "<html><body>别的什么页面</body></html>"
        val e = assertFailsWith<WebLookupError> {
            SogouEngine.parse(html, 6).let { if (it.isEmpty()) SogouEngine.classifyEmpty(html) }
        }
        assertEquals(WebErrors.SEARCH_PARSE_FAILED, e.code)
    }
}
