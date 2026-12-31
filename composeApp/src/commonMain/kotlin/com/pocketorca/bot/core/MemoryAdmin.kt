package com.pocketorca.bot.core

/** 候选事实（proposals.md 中的一条；index 供采纳/忽略用）。 */
data class MemoryProposal(val index: Int, val text: String)

/** 生效事实（带 id，供记忆页单项删除）。 */
data class MemoryFact(val id: String, val text: String)

/** 记忆页快照（事实层 + 原文层 + 开关 + 候选）。 */
data class MemorySnapshot(
    val injectOn: Boolean = true,
    val writeOn: Boolean = true,
    val extractOn: Boolean = false,
    val factsOn: Boolean = true,
    val facts: List<MemoryFact> = emptyList(),
    val entries: List<String> = emptyList(),
    val proposals: List<MemoryProposal> = emptyList(),
    val chatCount: Long = 0,
    val recent: List<String> = emptyList(),
    val lastError: String = "",
)

/** 导出结果：JSON 文本 + 落盘路径（空 = 未落盘）。 */
data class MemoryExport(val text: String, val path: String = "")

/**
 * 记忆页后台接口（BRIEF 模块 E：记忆手工读写，藏"高级"）。
 * Android 实现见 AgentChatService；纯 UI 层只依赖本接口，便于预览与测试。
 */
interface MemoryAdmin {
    suspend fun snapshot(): MemorySnapshot

    /** key ∈ inject / write / extract / facts。 */
    suspend fun setSwitch(key: String, on: Boolean)

    suspend fun acceptProposal(index: Int): String

    suspend fun ignoreProposal(index: Int): String

    suspend fun export(): MemoryExport

    suspend fun clearFacts(): String

    /** 单项删除一条生效事实（墓碑，可随包导出防复活）。返回结果文案。 */
    suspend fun deleteFact(id: String): String

    suspend fun clearChats(): String

    /** 当前生效的系统提示词（S0）：system.md 有内容用它，空则内置默认。 */
    suspend fun systemPrompt(): String

    /** 保存系统提示词；传空串 = 恢复内置默认。返回给人看的结果文案。 */
    suspend fun saveSystemPrompt(text: String): String
}
