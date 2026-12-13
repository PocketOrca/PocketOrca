package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * D 组：摘要生成的一次性非流式请求（旧 CompactClient.java 108 行）。
 *
 * 与 [KtorLlmPort] 的区别：不解析 SSE、不派发增量、读超时短（压缩必须快，
 * 失败立刻降级到「只裁工具历史」，绝不阻塞用户输入）。
 * 本文件当前只有纯函数部分（extractContent），网络调用在 BC-4c 接入 Ktor。
 */
object CompactClient {

    const val CONNECT_MS = 5000
    const val READ_MS = 12000

    /** 结果：ok=false 时 error 必填（红线：失败必须报失败）。 */
    class Result {
        var ok: Boolean = false
        var summary: String = ""
        var error: String = ""
        var status: Int = 0
        var ms: Long = 0
    }

    /** OpenAI 兼容非流式响应取 choices[0].message.content；解析失败返回 null。 */
    fun extractContent(resp: String?): String? {
        return try {
            if (resp == null) return null
            val j = parseJson(resp) as? JObj ?: return null
            val ch = j.optJSONArray("choices") ?: return null
            if (ch.length() == 0) return null
            val msg = ch.optJSONObject(0)?.optJSONObject("message") ?: return null
            val o = msg.opt("content")
            if (o is String) o else null
        } catch (_: Throwable) {
            null
        }
    }
}
