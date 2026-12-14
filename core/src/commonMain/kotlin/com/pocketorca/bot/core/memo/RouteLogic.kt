package com.pocketorca.bot.core.memo

/**
 * BC-2e：`memo/RouteLogic.java`（90 行）的 Kotlin 平移。纯函数、零平台依赖。
 *
 * vc240 的抽取行入库路由：抽出行先与 facts 里同 (ent,pred) 的 active 行对账，四分支矩阵——
 *  ① 无命中且 conf>=AUTO_CONF → INSERT（直写 facts，src=llm，trust=0.65）
 *  ② 有命中且值相同（Norm.text 归一后）→ TOUCH（只刷 updated，不入库）
 *  ③ 有命中且值不同且 conf>=AUTO_CONF → REPLACE（旧值 superseded，新值 trust=0.65）
 *  ④ conf<AUTO_CONF（或解析存疑）→ PROPOSAL（待用户裁决）
 *
 * low-conf 值不同不自动覆盖——宁可多问一句，不许静默改写用户记忆。
 */
object RouteLogic {

    /** 直写阈值（边界：conf=0.7 恰在界上 → 直写）。 */
    const val AUTO_CONF = 0.7

    const val INSERT = "insert"
    const val TOUCH = "touch"
    const val REPLACE = "replace"
    const val PROPOSAL = "proposal"

    /** 直写 facts 的信任度（低于手动 1.0，高于提案未采纳）。 */
    const val TRUST_LLM = 0.65

    /** 提案被用户采纳后的信任度（vc240 §2.3）。 */
    const val TRUST_ACCEPTED = 0.85

    /** 一条路由结果。hit 仅在 TOUCH/REPLACE 时非空。 */
    class Action(act: String?, val row: ExtractLogic.Row?, val hit: FactLogic.Row?) {
        val act: String = act ?: PROPOSAL

        /** P0-3(1214)：批内仲裁降级——同 (ent,pred) 后到者胜，败者降为提案，不静默丢。 */
        fun asProposal(): Action = Action(PROPOSAL, row, hit)
    }

    /** 判定用值归一：Norm.text（全半角/尾标点）+ 大小写折叠（仅判定，不改存储值）。 */
    internal fun cmpVal(v: String?): String = Norm.text(v).lowercase()

    /** 单行判定（纯函数）。rows 已过 ExtractLogic.clean（ent/pred/val 已归一）。 */
    fun actFor(row: ExtractLogic.Row?, hit: FactLogic.Row?): String {
        if (row == null) return PROPOSAL
        if (hit == null) return if (row.conf >= AUTO_CONF) INSERT else PROPOSAL
        if (cmpVal(hit.value) == cmpVal(row.value)) return TOUCH
        return if (row.conf >= AUTO_CONF) REPLACE else PROPOSAL
    }

    /** 批量路由：rows=抽取行，actives=facts 当前 active 行（调用方过滤 superseded/pending/deleted）。 */
    fun route(rows: List<ExtractLogic.Row?>?, actives: List<FactLogic.Row?>?): List<Action> {
        val out = ArrayList<Action>()
        if (rows == null) return out
        for (r in rows) {
            if (r == null) continue
            val hit = findHit(r, actives)
            out.add(Action(actFor(r, hit), r, hit))
        }
        return out
    }

    /** 同 (ent,pred) 精确匹配（两侧都已 Norm 归一；防 null）。 */
    fun findHit(row: ExtractLogic.Row?, actives: List<FactLogic.Row?>?): FactLogic.Row? {
        if (row == null || actives == null) return null
        val ent = row.ent
        val pred = row.pred
        for (r in actives) {
            if (r == null) continue
            if (ent == r.ent && pred == r.pred) return r
        }
        return null
    }
}
