package com.pocketorca.bot.core.web

import com.pocketorca.bot.core.web.engines.BingEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test

/**
 * W3 对拍（默认跳过）：`POCKETORCA_LIVE=1 ./gradlew :core:jvmTest --tests '*W3ExtractCompareLiveTest'`
 *
 * 口径沿用 vc36 摸底：Bing 前 5 条 × 5 组查询（25 页）、桌面 UA，
 * 逐页统计 旧 WebPageExtractor vs klead+旧 兜底链 各自抽到的正文字数与 ≥300 字命中数。
 * 目标：混合链 ≥300 字命中 ≥60%（基线 8/25=32%）。
 * 只用于人工对拍报告，不进 CI 门禁。
 */
class W3ExtractCompareLiveTest {

    private val queries = listOf(
        "重庆 火锅 推荐",
        "iPhone 17 评测",
        "海康威视 2026 财报",
        "宁德时代 麒麟电池",
        "科技新闻",
    )

    @Test
    fun compareOldVsHybridOn25Pages() {
        if (System.getenv("POCKETORCA_LIVE") != "1") return
        val http = HttpClient(OkHttp) { expectSuccess = false }
        runBlocking {
            val fetcher = KtorPageFetcher(http)
            var oldHits = 0
            var newHits = 0
            var fetched = 0
            val lines = StringBuilder()
            for (q in queries) {
                val hits = BingEngine(http).search(q, 5)
                lines.append("### $q\n")
                for (h in hits) {
                    val page = fetcher.fetch(h.url)
                    val rawHtml = fetcher.fetchHtml(h.url)
                    if (page.httpStatus in 200..299 && rawHtml != null) fetched++
                    val oldText = rawHtml?.let { WebPageExtractor.extract(it) } ?: ""
                    val newText = rawHtml?.let { KleadExtractor.extractText(it, h.url, minChars = 1) } ?: ""
                    val oldOk = oldText.length >= 300
                    val newOk = newText.length >= 300
                    if (oldOk) oldHits++
                    if (newOk) newHits++
                    lines.append(
                        "- ${h.url}\n" +
                            "  old=${oldText.length}${if (oldOk) "✓" else ""} new=${newText.length}${if (newOk) "✓" else ""} status=${page.httpStatus}\n"
                    )
                }
            }
            println(lines)
            println("LIVE-W3 fetched2xx=$fetched/25 old≥300=$oldHits/25 hybrid≥300=$newHits/25")
        }
    }
}
