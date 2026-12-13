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
 * 关键约束：块绝不进 system、不落 chat.db；工具循环每轮调用必须幂等。
 * 开关 memo.inject 关闭 → S0 与块一并移除，完全退回无记忆行为。
 *
 * 偏差（记 docs/BC-4-NOTE.md）：旧实现 synchronized 方法；新实现 suspend + Mutex
 * （commonMain 无 synchronized，且调用点本来就在挂起上下文里）。
 */
class MemoPort(private val store: MemoStore?) : MemoryPort {

    private val lock = Mutex()

    /* 冻结态（仅本进程内有效；进程重启后第一轮重新组装即可） */
    private var epoch: Int = -1
    private var cachedQuery: String? = null
    private var cachedHits: List<String>? = null
    private var cachedBlock: String? = null
    private var cachedVer: Int = 0
    private var cachedWriteStamp: Long = 0

    @Volatile
    private var refreshRequested: Boolean = false

    /** 上一轮注入的 S0 文案（含默认回落），供 ensureSystem 剥旧自定义文案尾。 */
    private var lastS0: String? = null

    fun store(): MemoStore? = store

    /** 显式要求刷新（页面按钮/写记忆后）：下一轮重算块一次。 */
    fun requestRefresh() {
        refreshRequested = true
    }

    private fun resetCache() {
        epoch = -1
        cachedQuery = null
        cachedHits = null
        cachedBlock = null
        cachedVer = 0
        cachedWriteStamp = 0
    }

    override suspend fun inject(messages: JArr?) = lock.withLock { injectLocked(messages) }

    override suspend fun injectBody(bodyJson: String): String = lock.withLock {
        val s = store
        if (s == null || !s.available()) return@withLock bodyJson
        try {
            val j = parseJson(bodyJson) as? JObj ?: return@withLock bodyJson
            val msgs = j.optJSONArray("messages") ?: return@withLock bodyJson
            injectLocked(msgs)
            j.put("messages", msgs)
            j.toString()
        } catch (_: Throwable) {
            bodyJson
        }
    }

    /** 唯一注入实现（调用方持锁；旧实现是 synchronized 方法，Mutex 不可重入所以要分出来）。 */
    private fun injectLocked(messages: JArr?) {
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

            val newSession = curEpoch != epoch
            val writeChanged = curWrite != cachedWriteStamp && curWrite > 0L
            val refresh = InjectLogic.needRefresh(
                newSession, writeChanged, refreshRequested, cachedQuery, query, cachedHits, hits,
            )
            refreshRequested = false

            if (refresh || cachedBlock == null) {
                val b = s.buildFor(query)
                epoch = curEpoch
                cachedWriteStamp = curWrite
                cachedQuery = query
                cachedHits = hits
                if (b == null || b.text.isEmpty()) {
                    cachedBlock = null
                    if (b != null && b.skipped) s.noteInject(null, 0)
                } else {
                    cachedBlock = b.text
                    cachedVer = s.blockVersion()
                    s.noteInject(b, cachedVer)
                }
            }

            val blk = cachedBlock
            if (blk != null) InjectLogic.ensureBlock(messages, blk) else InjectLogic.removeBlock(messages)
        } catch (_: Throwable) {
            // 注入失败不阻断对话（旧实现 Log.w 后吞掉；lastError 由 store 留痕）
        }
    }

    /** 供页面/测试：当前冻结块副本（无块返回 ""）。 */
    suspend fun frozenBlock(): String = lock.withLock { cachedBlock ?: "" }

    /** 供页面/测试：冻结块的命中行副本（可能为空）。 */
    suspend fun frozenHits(): List<String> = lock.withLock { cachedHits?.toList() ?: emptyList() }
}
