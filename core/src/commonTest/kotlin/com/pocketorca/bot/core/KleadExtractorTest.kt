package com.pocketorca.bot.core

import com.pocketorca.bot.core.web.KleadExtractor
import kotlin.test.Test
import kotlin.test.assertTrue

/** W3 spike：klead 1.0.2 在 android+jvm 双目标可用，抽取输出经 KleadExtractor 归一为纯文本。 */
class KleadExtractorTest {

    @Test
    fun extractsArticleTextFromBoilerplate() = kotlinx.coroutines.test.runTest {
        val html = """
            <html><head><title>测试文章标题</title></head><body>
            <nav>导航 导航 导航</nav>
            <article>
              <h1>测试文章标题</h1>
              <p>美联储在最新决议中宣布维持基准利率不变，联邦基金利率目标区间保持在当前水平。</p>
              <p>声明发布后，市场普遍预期下一次调整将取决于通胀数据的表现与就业市场的走向。</p>
            </article>
            <footer>版权所有 广告 广告</footer>
            </body></html>
        """.trimIndent()

        val text = KleadExtractor.extractText(html, "https://example.com/news/1", minChars = 20)
        assertTrue(text != null && text.length >= 40, "text=$text")
        assertTrue(text.contains("美联储"), "缺正文关键词: $text")
    }

    @Test
    fun junkPageReturnsNullOrShort() = kotlinx.coroutines.test.runTest {
        val text = KleadExtractor.extractText("<html><body>hi</body></html>", "https://example.com/")
        assertTrue(text == null || text.length < 40, "text=$text")
    }

}
