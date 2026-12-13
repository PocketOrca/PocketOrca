package com.pocketorca.bot.core.agent

import kotlin.test.Test
import kotlin.test.assertEquals

/** 上下文窗口解析：自动模式以模型给出为准，未知返回 0（不裁剪）。 */
class ModelWindowTest {

    @Test
    fun knownModelsMapToTheirRealWindows() {
        assertEquals(131072, ModelWindow.of("deepseek-chat"))
        assertEquals(131072, ModelWindow.of("deepseek-reasoner"))
        assertEquals(128000, ModelWindow.of("gpt-4o-mini"))
        assertEquals(200000, ModelWindow.of("claude-sonnet-4"))
        assertEquals(131072, ModelWindow.of("Qwen3-32B"))
    }

    @Test
    fun unknownModelReturnsZeroMeansNoTrim() {
        assertEquals(0, ModelWindow.of("my-tiny-4b"))
        assertEquals(0, ModelWindow.of(""))
        assertEquals(0, ModelWindow.of(null))
    }

    @Test
    fun modelsBodyEntryWinsOverNameTable() {
        val body = """{"data":[{"id":"local-4b","context_length":4096},{"id":"x"}]}"""
        assertEquals(4096, ModelWindow.fromModelsBody(body, "local-4b"))
        assertEquals(0, ModelWindow.fromModelsBody(body, "missing"))
    }

    @Test
    fun llamaPropsWinsOverEverything() {
        // 运行中真实窗口 2048 比标称 131072 更可信：超窗会被 llama-server 静默截断
        assertEquals(2048, ModelWindow.resolve("deepseek-chat", 0, 2048))
    }

    @Test
    fun resolveFallsBackInOrder() {
        assertEquals(4096, ModelWindow.resolve("deepseek-chat", 4096, 0))
        assertEquals(131072, ModelWindow.resolve("deepseek-chat", 0, 0))
        assertEquals(0, ModelWindow.resolve("whatever-4b", 0, 0))
    }
}
