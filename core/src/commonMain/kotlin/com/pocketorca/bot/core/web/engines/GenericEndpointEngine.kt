package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.HtmlText
import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.contentType

/**
 * 自定义搜索端点引擎（任务书 §1 L4，用户拍板：Bocha 不内置，走此层由用户自担出机）。
 *
 * 兼容三种响应形态（探测式解析，按序试）：
 *  1. SearXNG JSON：GET `<base>/search?q=…&format=json` → `{"results":[{"title","url","content"}]}`
 *  2. Bocha：POST `<base>` + `X-API-KEY` → `{"data":{"webPages":{"value":[{"name","url","snippet"}]}}}`
 *  3. 通用 `{"data":[{"title"|"name","url","content"|"snippet"|"description"}]}`
 *
 * 未配置（base 空）→ 抛 SEARCH_UNAVAILABLE（注册表当普通失败跳过，W2 验收项「无配置跳过」）。
 */
class GenericEndpointEngine(
    private val http: HttpClient,
    /** 返回 null = 未配置自定义端点。 */
    private val config: () -> EndpointConfig?,
) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val cfg = config() ?: throw WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "未配置自定义搜索端点")
        validate(cfg.baseUrl)

        // ① SearXNG：GET base/search?q=&format=json
        val searxUrl = cfg.baseUrl.trimEnd('/') + "/search?q=" + HtmlText.urlEncode(query) + "&format=json"
        val body1 = tryGet(searxUrl, cfg.apiKey)
        if (body1 != null && parseResponse(body1, limit).isNotEmpty()) {
            return parseResponse(body1, limit)
        }

        // ② Bocha / 通用：POST base，{query}
        val body2 = tryPost(cfg.baseUrl, cfg.apiKey, query)
        if (body2 != null) {
            val hits = parseResponse(body2, limit)
            if (hits.isNotEmpty()) return hits
        }
        throw WebLookupError(WebErrors.SEARCH_PARSE_FAILED, "自定义端点响应结构不识别")
    }

    private suspend fun tryGet(url: String, apiKey: String?): String? = try {
        http.get(url) {
            apiKey?.let { header("Authorization", "Bearer $it") }
        }.bodyAsText()
    } catch (t: Throwable) {
        null
    }

    private suspend fun tryPost(url: String, apiKey: String?, query: String): String? = try {
        http.post(url) {
            apiKey?.let { header("X-API-KEY", it) }
            contentType(io.ktor.http.ContentType.Application.Json)
            setBody("""{"query":""" + jsonString(query) + "}")
        }.bodyAsText()
    } catch (t: Throwable) {
        null
    }

    private fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    companion object {

        /** 格式校验（W2 验收项）：http(s)://、无空白、长度上限。 */
        fun validate(baseUrl: String) {
            val b = baseUrl.trim()
            if (b.isEmpty()) throw WebLookupError(WebErrors.INVALID_ARGUMENT, "自定义搜索端点为空")
            if (!b.startsWith("http://") && !b.startsWith("https://")) {
                throw WebLookupError(WebErrors.INVALID_ARGUMENT, "自定义搜索端点必须以 http:// 或 https:// 开头")
            }
            if (b.length > 500 || b.any { it.isWhitespace() || it.code < 0x20 }) {
                throw WebLookupError(WebErrors.INVALID_ARGUMENT, "自定义搜索端点格式不对")
            }
        }

        /**
         * 响应解析（纯函数，fixture 单测）：按序试 SearXNG / Bocha / 通用 data 数组三种形态。
         * 都不匹配返回空。objectBlock 返回**含外括号**的完整块。
         */
        fun parseResponse(body: String, limit: Int = 6): List<SearchHit> {
            val out = ArrayList<SearchHit>()
            val seen = HashSet<String>()

            // 形态 1：SearXNG {"results":[{"title","url","content"|"snippet"}]}
            val results = objectBlock(body, "results")
            if (results != null) {
                for (item in splitJsonObjects(stripOuter(results))) {
                    val url = str(item, "url") ?: continue
                    if (!seen.add(url)) continue
                    val title = (str(item, "title") ?: "").ifEmpty { url }
                    if (title.length < 4) continue
                    val snippet = str(item, "content") ?: str(item, "snippet") ?: ""
                    out.add(SearchHit(title, url, snippet))
                    if (out.size >= limit) return out
                }
                if (out.isNotEmpty()) return out
            }

            // 形态 2：Bocha {"data":{"webPages":{"value":[{"name","url","snippet"}]}}}
            // 形态 3：{"data":[…]}
            val dataObj = objectBlock(body, "data")
            if (dataObj != null) {
                val dataInner = stripOuter(dataObj)
                if (dataObj.startsWith("{")) {
                    val webPages = objectBlock(dataInner, "webPages")
                    if (webPages != null) {
                        val value = objectBlock(stripOuter(webPages), "value")
                        if (value != null) {
                            for (item in splitJsonObjects(stripOuter(value))) {
                                val url = str(item, "url") ?: continue
                                if (!seen.add(url)) continue
                                val title = (str(item, "name") ?: str(item, "title") ?: "").ifEmpty { url }
                                if (title.length < 4) continue
                                out.add(SearchHit(title, url, str(item, "snippet") ?: str(item, "content") ?: ""))
                                if (out.size >= limit) return out
                            }
                            if (out.isNotEmpty()) return out
                        }
                    }
                } else {
                    for (item in splitJsonObjects(dataInner)) {
                        val url = str(item, "url") ?: continue
                        if (!seen.add(url)) continue
                        val title = (str(item, "title") ?: str(item, "name") ?: "").ifEmpty { url }
                        if (title.length < 4) continue
                        out.add(
                            SearchHit(
                                title, url,
                                str(item, "content") ?: str(item, "snippet") ?: str(item, "description") ?: "",
                            ),
                        )
                        if (out.size >= limit) return out
                    }
                }
            }
            return out
        }

        /* ---------- 极简 JSON 结构定位（容错解析，不引第三方 JSON 解析器） ---------- */

        /** 取 key 对应的 `{…}` 或 `[…]` 内文（跳过第一个开括号前的冒号）。 */
        private fun objectBlock(body: String, key: String): String? {
            val needle = "\"$key\""
            val k = body.indexOf(needle).takeIf { it >= 0 } ?: return null
            var i = k + needle.length
            while (i < body.length && body[i] != '{' && body[i] != '[') i++
            if (i >= body.length) return null
            val open = body[i]
            val close = if (open == '{') '}' else ']'
            var depth = 0
            var inStr = false
            var esc = false
            for (j in i until body.length) {
                val c = body[j]
                if (inStr) {
                    when {
                        esc -> esc = false
                        c == '\\' -> esc = true
                        c == '"' -> inStr = false
                    }
                    continue
                }
                when {
                    c == '"' -> inStr = true
                    c == open -> depth++
                    c == close -> {
                        depth--
                        if (depth == 0) return body.substring(i, j + 1)
                    }
                }
            }
            return null
        }

        /** 去掉 objectBlock 返回的完整块的外层 { } 或 [ ]。 */
        private fun stripOuter(s: String): String =
            if ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]"))) {
                s.substring(1, s.length - 1)
            } else {
                s
            }

        /** 顶层对象数组切分（元素内嵌套对象用深度计数处理）。 */
        private fun splitJsonObjects(inner: String): List<String> {
            val out = ArrayList<String>()
            var depth = 0
            var inStr = false
            var esc = false
            var start = -1
            for (j in inner.indices) {
                val c = inner[j]
                if (inStr) {
                    when {
                        esc -> esc = false
                        c == '\\' -> esc = true
                        c == '"' -> inStr = false
                    }
                    continue
                }
                when {
                    c == '"' -> inStr = true
                    c == '{' -> {
                        if (depth == 0) start = j
                        depth++
                    }
                    c == '}' -> {
                        depth--
                        if (depth == 0 && start >= 0) {
                            out.add(inner.substring(start + 1, j))
                            start = -1
                        }
                    }
                }
            }
            return out
        }

        private fun str(obj: String, key: String): String? {
            val needle = "\"$key\""
            val k = obj.indexOf(needle).takeIf { it >= 0 } ?: return null
            var i = k + needle.length
            while (i < obj.length && obj[i] != '"') i++
            if (i >= obj.length) return null
            val sb = StringBuilder()
            var j = i + 1
            while (j < obj.length) {
                val c = obj[j]
                when {
                    c == '\\' && j + 1 < obj.length -> {
                        val n = obj[j + 1]
                        when (n) {
                            '/' -> sb.append('/')
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            else -> sb.append(n)
                        }
                        j += 2
                    }
                    c == '"' -> return sb.toString()
                    else -> {
                        sb.append(c)
                        j++
                    }
                }
            }
            return sb.toString()
        }
    }
}

/** 自定义端点配置（base_url + 可选 key）。 */
data class EndpointConfig(val baseUrl: String, val apiKey: String?)
