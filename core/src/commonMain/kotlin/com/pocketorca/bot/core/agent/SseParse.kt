package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * D 组：SSE 增量解析的纯函数部分（旧 HttpLlmPort 的静态方法，248 行里的可测内核）。
 *
 * 拆分理由：I/O（连接/读流/取消）走 Ktor 端口 [KtorLlmPort]，本对象只做
 * 「一行 payload → 增量/统计」的语义，便于用假服务端录制的字节流做 golden 对拍。
 */
object SseParse {

    /**
     * tool_calls 分片拼装。
     *
     * P0-3（AUDIT-1213 缺陷③）：旧实现无条件拼 name、缺 index 全归 0 →
     * 非严格服务端（每片重复 name / 缺 index / 改 id）会把工具名拼成 `calccalc`、把两个调用挤成一个。
     * 现规则：
     *  1. name 只在空槽时写入，重复分片忽略（不再字符串拼接）；
     *  2. 缺 index 时按 id 认领已有槽，认不到就新开槽；缺 id 且无 index 视为上一槽的续片；
     *  3. 同一 index 上出现新 id → 视为新调用（新开槽，后续同 index 分片跟随重定向）；
     *  4. arguments 聚合；若分片是完整 JSON 且槽里已有完整 JSON，按「双发重复」忽略/替换，不再追加。
     */
    fun assembleToolCalls(tcs: JArr?, acc: MutableList<JObj>) {
        if (tcs == null) return
        try {
            val redirect = HashMap<Int, Int>()
            for (i in 0 until tcs.length()) {
                val frag = tcs.optJSONObject(i) ?: continue
                val hasIdx = frag.has("index")
                val idx = if (hasIdx) frag.optInt("index", 0) else -1
                val fid = if (frag.has("id")) frag.optString("id", "") else ""

                var slot: JObj?
                if (idx >= 0) {
                    while (acc.size <= idx) acc.add(JObj())
                    val real = redirect[idx] ?: idx
                    var cand = acc[real]
                    val existingId = cand.optString("id", "")
                    if (fid.isNotEmpty() && existingId.isNotEmpty() && fid != existingId) {
                        val ns = JObj()
                        acc.add(ns)
                        redirect[idx] = acc.size - 1
                        cand = ns
                    }
                    slot = cand
                } else {
                    slot = if (fid.isNotEmpty()) acc.firstOrNull { it.optString("id", "") == fid } else acc.lastOrNull()
                    if (slot == null) {
                        slot = JObj()
                        acc.add(slot)
                    }
                }
                val one: JObj = slot!!
                if (fid.isNotEmpty() && !one.has("id")) one.put("id", fid)
                if (!one.has("type")) one.put("type", "function")
                var fAcc = one.optJSONObject("function")
                if (fAcc == null) {
                    fAcc = JObj()
                    one.put("function", fAcc)
                }
                val fFrag = frag.optJSONObject("function")
                if (fFrag != null) {
                    if (fFrag.has("name")) {
                        val nm = fFrag.optString("name", "")
                        val cur = fAcc.optString("name", "")
                        // 重复 name 分片（每片都带同一全名）忽略；真分片（"no"+"te"）仍拼接
                        if (nm.isNotEmpty() && nm != cur) fAcc.put("name", cur + nm)
                    }
                    if (fFrag.has("arguments")) {
                        val raw = fFrag.opt("arguments")
                        val add = when (raw) {
                            null -> ""
                            is String -> raw
                            else -> raw.toString() // 对象/数组型 arguments（非标准服务端）
                        }
                        if (add.isNotEmpty()) {
                            val prev = fAcc.optString("arguments", "")
                            if (looksCompleteJson(add) && looksCompleteJson(prev)) {
                                if (add != prev) fAcc.put("arguments", add) // 双发但有差异：以新片为准
                            } else {
                                fAcc.put("arguments", prev + add)
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun looksCompleteJson(s: String): Boolean {
        if (s.length < 2) return false
        val t = s.trim()
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))
    }

    /** 只取正文 content；缺失/JSON null/非字符串一律空串（org.json optString(key,null) 会返回字面量 "null"）。 */
    fun deltaPiece(delta: JObj?): String {
        if (delta == null) return ""
        val oCt = delta.opt("content")
        return if (oCt is String) oCt else ""
    }

    /** 只取 reasoning_content；与正文严格分流。 */
    fun reasoningPiece(delta: JObj?): String {
        if (delta == null) return ""
        val oRc = delta.opt("reasoning_content")
        return if (oRc is String) oRc else ""
    }

    /** usage（OpenAI）优先，timings（llama.cpp）兜底，都没有返回 ""。 */
    fun statsFrom(chunk: JObj?, elapsedMs: Long, firstTokMs: Long): String {
        var n = -1
        var p = -1
        val u = chunk?.optJSONObject("usage")
        if (u != null) {
            n = u.optInt("completion_tokens", -1)
            p = u.optInt("prompt_tokens", -1)
        }
        if (n < 0 || p < 0) {
            val tm = chunk?.optJSONObject("timings")
            if (tm != null) {
                if (n < 0) n = tm.optInt("predicted_n", -1)
                if (p < 0) p = tm.optInt("prompt_n", -1)
            }
        }
        if (n < 0) return ""
        val sb = StringBuilder()
        sb.append("{\"completion_tokens\":").append(n)
        if (p >= 0) sb.append(",\"prompt_tokens\":").append(p)
        sb.append(",\"total_ms\":").append(maxOf(0L, elapsedMs))
            .append(",\"first_token_ms\":").append(maxOf(0L, firstTokMs)).append('}')
        return sb.toString()
    }

    /** 把 aborted 标记并进 stats（失败态与正常态都要带）。 */
    fun withAborted(statsJson: String?, wasAborted: Boolean): String? {
        if (!wasAborted) return statsJson
        return try {
            val o = parseJson(if (statsJson == null || statsJson.isEmpty()) "{}" else statsJson) as? JObj
                ?: return "{\"aborted\":true}"
            o.put("aborted", true)
            o.toString()
        } catch (_: Throwable) {
            "{\"aborted\":true}"
        }
    }

    /** 错误体折叠空白后截断（旧 HttpLlmPort.clip 的调用形态）。 */
    fun clip(s: String?, max: Int): String {
        if (s == null) return ""
        return if (s.length <= max) s else s.substring(0, max) + "…"
    }

    /** 折叠连续空白为单空格再截断（非 200 错误体）。 */
    fun foldClip(s: String?, max: Int): String {
        if (s == null) return ""
        val one = WHITESPACE.replace(s, " ")
        return if (one.length <= max) one else one.substring(0, max) + "…"
    }

    private val WHITESPACE = Regex("\\s+")
}
