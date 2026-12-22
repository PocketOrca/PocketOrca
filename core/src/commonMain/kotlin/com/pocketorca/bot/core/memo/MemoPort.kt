package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.MemoryPort
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * C 组：记忆注入端口 —— 会话级冻结（旧 MemoPort.java 131 行）。
 *
 * 请求组装期就地改写 messages（不改落库数据）：
 *  1. system 位保证 S0 在内（会话内字节不变）；
 *  2. 数据块 `<memo v=N>…</memo>` 作为独立 role=user 消息插在最后一条 user 之前；
 *  3. 同一会话块字节冻结，只在 4 种触发下重算：新会话 / 写入意图 / 出现新候选 / 显式要求。
 *
 * P0-2（1214 方案 §2）：冻结态从全局单份改为按 scopeKey（会话 cid）分管，
 * 上限 16 个 cid（LRU 逐出）；旧全局字段删除。epoch 仍全局递增，
 * 每个 Frozen 记自己装配时的 epoch，bumpSession 后对该 cid 视为新会话强制重算。
 *
 * 关键约束：块绝不进 system、不落 chat.db；工具循环每轮调用必须幂等。
 * 开关 memo.inject 关闭 → S0 与块一并移除，完全退回无记忆行为。
 *
 * 偏差（记 docs/BC-4-NOTE.md）：旧实现 synchronized 方法；新实现 suspend + Mutex
 * （commonMain 无 synchronized，且调用点本来就在挂起上下文里）。
 */
class MemoPort(private val store: MemoStore?, private val relevanceGate: Boolean = false) : MemoryPort {

    private val lock = Mutex()

    /** 单个作用域（会话）的冻结态快照。 */
    private class Frozen(
        val epoch: Int,
        val query: String?,
        val hits: List<String>?,
        val block: String?,
        val ver: Int,
        val writeStamp: Long,
    )

    /** key = scopeKey（会话 cid）；accessOrder=true 便于 LRU 逐出。 */
    private val frozen = LinkedHashMap<String, Frozen>(16, 0.75f, true)

    /** 上一轮注入的 S0 文案（含默认回落），供 ensureSystem 剥旧自定义文案尾。S0 与会话无关，仍全局。 */
    private var lastS0: String? = null

    @Volatile
    private var refreshRequested: Boolean = false

    fun store(): MemoStore? = store

    /** 显式要求刷新（页面按钮/写记忆后）：下一轮重算块一次。 */
    fun requestRefresh() {
        refreshRequested = true
    }

    /** P0-2：切换/新建会话时清该作用域的冻结（不是全局清）。 */
    suspend fun dropFrozen(scopeKey: String?) {
        if (scopeKey.isNullOrEmpty()) return
        lock.withLock { frozen.remove(scopeKey) }
    }

    private fun resetCache() {
        frozen.clear()
    }

    override suspend fun inject(messages: JArr?) = lock.withLock { injectLocked(messages, "main") }

    override suspend fun inject(messages: JArr?, scopeKey: String) =
        lock.withLock { injectLocked(messages, scopeKey) }

    override suspend fun injectBody(bodyJson: String): String = injectBody(bodyJson, "main")

    override suspend fun injectBody(bodyJson: String, scopeKey: String): String = lock.withLock {
        val s = store
        if (s == null || !s.available()) return@withLock bodyJson
        try {
            val j = parseJson(bodyJson) as? JObj ?: return@withLock bodyJson
            val msgs = j.optJSONArray("messages") ?: return@withLock bodyJson
            injectLocked(msgs, scopeKey)
            j.put("messages", msgs)
            j.toString()
        } catch (_: Throwable) {
            bodyJson
        }
    }

    /** 唯一注入实现（调用方持锁；旧实现是 synchronized 方法，Mutex 不可重入所以要分出来）。 */
    private fun injectLocked(messages: JArr?, scopeKey: String) {
        val s = store
        if (s == null || messages == null || !s.available()) return
        try {
            val s0 = s.s0Text()
            if (!s.injectOn()) {
                InjectLogic.removeAll(messages, s0)
                lastS0 = null
                resetCache()
                return
            }
            InjectLogic.ensureSystem(messages, s0, lastS0)
            lastS0 = s0

            val query = MemoLogic.lastUserText(messages)
            val hits = s.hitLinesFor(query)
            val curEpoch = s.sessionEpoch()
            val curWrite = s.writeStamp()

            val f = frozen[scopeKey]
            val newSession = f == null || curEpoch != f.epoch
            val writeChanged = f != null && curWrite != f.writeStamp && curWrite > 0L
            val refresh = InjectLogic.needRefresh(
                newSession, writeChanged, refreshRequested, f?.query, query, f?.hits, hits,
            )
            refreshRequested = false

            var block: String? = f?.block
            var ver: Int = f?.ver ?: 0
            if (refresh || block == null) {
                val b = s.buildFor(query, relevanceGate)
                ver = 0
                block = null
                if (b == null || b.text.isEmpty()) {
                    if (b != null && b.skipped) s.noteInject(null, 0)
                } else {
                    block = b.text
                    ver = s.blockVersion()
                    s.noteInject(b, ver)
                }
                frozen[scopeKey] = Frozen(curEpoch, query, hits, block, ver, curWrite)
                while (frozen.size > 16) frozen.remove(frozen.keys.first())
            }

            val blk = block
            if (blk != null) InjectLogic.ensureBlock(messages, blk) else InjectLogic.removeBlock(messages)
        } catch (_: Throwable) {
            // 注入失败不阻断对话（旧实现 Log.w 后吞掉；lastError 由 store 留痕）
        }
    }

    /** 供页面/测试：当前冻结块副本（无块返回 ""）。 */
    suspend fun frozenBlock(): String = lock.withLock { frozen.values.lastOrNull()?.block ?: "" }

    /** 供页面/测试：冻结块的命中行副本（可能为空）。 */
    suspend fun frozenHits(): List<String> = lock.withLock { frozen.values.lastOrNull()?.hits?.toList() ?: emptyList() }
}
