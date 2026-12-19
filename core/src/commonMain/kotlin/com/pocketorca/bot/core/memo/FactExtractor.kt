package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.nowMs
import io.ktor.client.HttpClient
import kotlinx.coroutines.sync.Mutex

/**
 * 对话结束后的事实抽取编排（旧 MainActivity.runExtract，vc238/vc240 行为等价）。
 *
 * 链路：ExtractClient（非流式小请求）→ ExtractLogic.parse/clean → RouteLogic.route
 *   → 高置信直写 FactStore.put（TOUCH 传 trust=0，不降级手动 trust=1.0）
 *   → 低置信/写失败落 proposals（不许静默丢）→ MemoStore.addProposals。
 *
 * 单飞（旧 ExtractTask.BUSY 的等价物）：同一时刻只跑一次，重入返回 skipped=busy。
 * 开关 memoExtract 关 → skipped=off，一个请求都不发。
 */
class FactExtractor(
    private val store: MemoStore,
    private val client: HttpClient,
    private val baseUrl: () -> String?,
    private val bearer: () -> String? = { null },
    /** vc246：抽取请求用的模型名，须与主对话一致（在线 Provider 不认 "local"）。 */
    private val model: () -> String? = { null },
    private val now: () -> Long = { nowMs() },
) {

    data class Stats(
        val ok: Boolean = false,
        val error: String = "",
        val skipped: String = "",
        val rows: Int = 0,
        val insert: Int = 0,
        val touch: Int = 0,
        val replace: Int = 0,
        val proposal: Int = 0,
        val added: Int = 0,
        val dropped: Int = 0,
        val ms: Long = 0,
    ) {
        /** 一行诊断文案（写 diag.log / 记忆页用）。 */
        fun summary(): String = if (skipped.isNotEmpty()) {
            "extract skipped=$skipped"
        } else if (!ok) {
            "extract FAILED $error"
        } else {
            "extract rows=$rows insert=$insert touch=$touch replace=$replace proposal=$proposal added=$added ms=$ms"
        }
    }

    private val gate = Mutex()

    suspend fun run(userText: String, replyText: String): Stats {
        if (!store.available()) return Stats(error = "记忆文件层未就绪")
        if (!store.extractOn()) return Stats(ok = true, skipped = "off")
        if (!gate.tryLock()) return Stats(ok = true, skipped = "busy")
        try {
            return doRun(userText, replyText)
        } finally {
            gate.unlock()
        }
    }

    private suspend fun doRun(userText: String, replyText: String): Stats {
        return try {
        val today = store.today()
        val res = ExtractClient.run(client, baseUrl(), bearer(), userText, replyText, today, model())
        if (!res.ok) {
            store.setLastError("抽取失败：" + res.error)
            return Stats(error = "抽取失败：" + res.error, ms = res.ms)
        }
        val p = ExtractLogic.parse(res.content)
        if (p.failed()) {
            store.setLastError("抽取解析失败：" + p.error)
            return Stats(error = "抽取解析失败：" + p.error, ms = res.ms)
        }
        val nowMs = now()
        val rows = ExtractLogic.clean(p.rows, nowMs)
        val facts = store.facts()
        val acts = RouteLogic.routeSimilar(rows, facts.activeRows())
        // P0-3(1214)：批内同 (ent,pred) 只允许一条直写——倒序遍历取"后出现的优先"，
        // 被淘汰的降级进 proposals（不许静默丢）。只在本批生效；跨轮覆盖是设计意图（新值取代旧值）。
        val seenKey = HashSet<String>()
        val finalActs = ArrayList<RouteLogic.Action>(acts.size)
        for (act in acts.reversed()) {
            val r = act.row ?: continue
            if (RouteLogic.PROPOSAL == act.act) {
                finalActs.add(act)
                continue
            }
            val key = Norm.entity(r.ent) + "\u0001" + Norm.predicate(r.pred)
            if (seenKey.add(key)) finalActs.add(act) else finalActs.add(act.asProposal())
        }
        finalActs.reverse() // 恢复原顺序，后续计数与写库顺序不变
        val lines = ArrayList<String>()
        var nIns = 0
        var nTouch = 0
        var nRepl = 0
        var nProp = 0
        for (act in finalActs) {
            val row = act.row
            if (row == null) continue
            if (RouteLogic.PROPOSAL == act.act) {
                lines.add(ExtractLogic.toLine(row, today))
                nProp++
            } else {
                // TOUCH 传 trust=0：put 的 touch 只刷 updated，不把手动 trust=1.0 降级
                val trust = if (RouteLogic.TOUCH == act.act) 0.0 else RouteLogic.TRUST_LLM
                val id = facts.put(
                    row.ent, row.pred, row.value, row.value,
                    FactLogic.kindOf(row.cat), "llm", "", trust, 0L, nowMs,
                )
                if (id.isEmpty()) {
                    // 直写失败 → 降级进 proposals，不许静默丢
                    lines.add(ExtractLogic.toLine(row, today))
                    nProp++
                } else if (RouteLogic.INSERT == act.act) {
                    nIns++
                } else if (RouteLogic.REPLACE == act.act) {
                    nRepl++
                } else {
                    nTouch++
                }
            }
        }
        val added = store.addProposals(lines)
        if (store.lastError().isNotEmpty()) {
            Stats(
                error = store.lastError(), rows = rows.size, insert = nIns, touch = nTouch,
                replace = nRepl, proposal = nProp, added = added, dropped = p.dropped, ms = res.ms,
            )
        } else {
            Stats(
                ok = true, rows = rows.size, insert = nIns, touch = nTouch, replace = nRepl,
                proposal = nProp, added = added, dropped = p.dropped, ms = res.ms,
            )
        }
    } catch (e: Throwable) {
        store.setLastError("抽取异常：" + (e.message ?: e::class.simpleName ?: "Throwable"))
        Stats(error = "抽取异常：" + (e.message ?: e::class.simpleName ?: "Throwable"))
        }
    }
}
