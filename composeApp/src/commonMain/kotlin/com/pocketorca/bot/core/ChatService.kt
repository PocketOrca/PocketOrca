package com.pocketorca.bot.core

import com.pocketorca.bot.ui.L

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 聊天服务接口（对应 web 端 services/http.ts ChatService）。
 * http 与 mock 同签名实现，设置页开关切换；UI 不感知传输细节。
 */
interface ChatService {
    /** GET {base}/models → 模型 id 列表。失败抛异常，由调用方显式报出。 */
    suspend fun listModels(baseUrl: String, apiKey: String): List<String>

    /**
     * 解析该模型实际可用的上下文窗口（token）。0 = 未知（调用方不得裁剪）。
     * 默认实现返回 0；真实实现依次查 llama.cpp /props、/models 条目、已知模型表。
     */
    suspend fun modelWindow(baseUrl: String, apiKey: String, model: String): Int = 0

    /** 流式对话：逐块产出增量文本与工具活动行。sessionId = 当前会话 id（跨会话注入近期原文时排除自身）。 */
    fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String? = null): Flow<ChatEvent>
}

/** 一次流式对话里的事件：正文增量 / 工具活动 / 结束。 */
sealed interface ChatEvent {
    /** 助手正文增量（进吐字泵）。 */
    data class Delta(val text: String) : ChatEvent

    /** 工具调用活动行（如「⟡ calc(...)」），只做状态展示，不进正文。 */
    data class Tool(val line: String) : ChatEvent

    /**
     * UI 批次 2（1218）§3：本轮联网来源表（编号→标题/URL/日期）。
     * 由 AgentChatService 在 web_research 成功后发出（确定性短路路径直接持有素材块；
     * 循环路径经 LoggedTools 钩子捕获），ChatStore 挂到当前流式助手消息 id 上。
     * 引用角标只认这张表：模型文末「来源：」列表不参与映射（编号映射由代码做，不赌模型）。
     */
    data class Sources(val list: List<CitationSource>) : ChatEvent
}

/**
 * Mock 实现（对应 services/mock.ts）：断网可跑通全部 UI 流程。
 * 输出显式标注 mock，不冒充真实模型回答。
 */
class MockChatService(
    private val firstTokenDelayMs: Long = 400,
    private val chunkDelayMs: Long = 30,
) : ChatService {

    override suspend fun listModels(baseUrl: String, apiKey: String): List<String> {
        delay(200)
        return listOf("mock-qwen3.6-35b", "mock-glm-4.7-flash")
    }

    override fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String?): Flow<ChatEvent> = flow {
        val last = history.lastOrNull { it.role == Role.USER }?.text.orEmpty()
        val reply = L("（mock）收到：$last。这是离线演示回复，验证 UI 全流程。","(mock) Received: $last. This is an offline demo reply to verify the UI.")
        delay(firstTokenDelayMs)
        val chunks = reply.chunked(2)
        chunks.forEach { piece ->
            emit(ChatEvent.Delta(piece))
            delay(chunkDelayMs)
        }
    }
}

/** OpenAI 兼容 SSE 解析（纯函数，jvm 可测）。 */
object Sse {
    const val DONE = "[DONE]"

    /** 返回 data 行载荷；非 data 行返回 null。 */
    fun dataOf(line: String): String? {
        val t = line.trim()
        if (!t.startsWith("data:")) return null
        return t.removePrefix("data:").trim().ifEmpty { null }
    }

    /** 从 data 载荷中取出 delta.content；无法解析或无内容返回 null。 */
    fun contentOf(payload: String): String? {
        if (payload == DONE) return null
        return try {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(payload)
            val choices = root.jsonObject["choices"] ?: return null
            val first = choices.jsonArray.firstOrNull() ?: return null
            val delta = first.jsonObject["delta"] ?: return null
            delta.jsonObject["content"]?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            null
        }
    }

    /** 从 /models 响应里取 id 列表（纯函数）。 */
    fun modelIds(body: String): List<String> = try {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(body)
        val arr = root.jsonObject["data"]?.jsonArray ?: return emptyList()
        arr.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
    } catch (_: Exception) {
        emptyList()
    }
}

/** 统计行格式化（对应 lib/sse.ts formatStats）。 */
fun formatStats(chunks: Int, firstTokenMs: Long?, wallMs: Long, stopped: Boolean): String {
    if (chunks == 0 && !stopped) return ""
    val parts = mutableListOf<String>()
    parts += "$chunks chunk"
    if (firstTokenMs != null) parts += L("首字 ","first tok ") + fmt2(firstTokenMs / 1000.0) + "s"
    parts += fmt1(wallMs / 1000.0) + "s"
    if (stopped) parts += L("已停止","Stopped")
    return parts.joinToString(" · ")
}

private fun fmt1(v: Double): String {
    val r = kotlin.math.round(v * 10) / 10
    val whole = r.toLong()
    val frac = kotlin.math.round((r - whole) * 10).toLong()
    return "$whole.$frac"
}

private fun fmt2(v: Double): String {
    val r = kotlin.math.round(v * 100) / 100
    val whole = r.toLong()
    val frac = kotlin.math.round((r - whole) * 100).toLong()
    return "$whole." + frac.toString().padStart(2, '0')
}
