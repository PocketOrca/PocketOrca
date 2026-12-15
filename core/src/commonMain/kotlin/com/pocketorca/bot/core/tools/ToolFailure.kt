package com.pocketorca.bot.core.tools

/**
 * D1-T1：工具失败的结构化信号。
 *
 * 病根（FIX-DISCIPLINE-1215 T1）：工具失败判定靠文案前缀（AgentLoop.isToolFailure），
 * 未知工具/禁用工具/非法 JSON 参数的回复不匹配前缀 → 调用方计为「成功」。
 * 内置工具缺必填参数时 throw 本异常，由 ToolRegistry.call 统一转成
 * 「工具执行失败: …」前缀的人话文案，保证失败一定被判失败。
 */
class ToolFailure(message: String) : Exception(message)
