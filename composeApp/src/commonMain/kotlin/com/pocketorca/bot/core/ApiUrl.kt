package com.pocketorca.bot.core

/** URL 归一（纯函数）：去尾斜杠；无版本段时补 /v1；再拼子路径。 */
object ApiUrl {
    /** 归一后的 base（含 /v1）。空串返回空串。 */
    fun base(baseUrl: String): String {
        var b = baseUrl.trim().trimEnd('/')
        if (b.isEmpty()) return ""
        // 已含任意版本段（/v1 /v4 …）则不再补 /v1；智谱 /api/paas/v4 等非 v1 版本段同样命中
        if (!Regex("/v\\d+(/|$)").containsMatchIn(b)) b = "$b/v1"
        return b
    }

    fun chatCompletions(baseUrl: String): String {
        val b = base(baseUrl)
        return if (b.isEmpty()) "" else "$b/chat/completions"
    }

    /** GET {base}/models（拉取模型列表，对应 web 端 listModels）。 */
    fun models(baseUrl: String): String {
        val b = base(baseUrl)
        return if (b.isEmpty()) "" else "$b/models"
    }
}
