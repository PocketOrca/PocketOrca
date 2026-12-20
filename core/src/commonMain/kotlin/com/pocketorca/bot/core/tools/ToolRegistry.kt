package com.pocketorca.bot.core.tools

import com.pocketorca.bot.core.agent.ToolPort
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * 工具注册表（编译期注册，v0.1.0 不做 MCP、不做动态注册）。
 *
 * 设计口径（BRIEF-v0.1.0）：
 *  - 5 个内置工具：now / calc / note / remember / recall_chat，免配置；
 *  - 工具返回**人类可读纯文本**（不包 {"ok":...}），小模型直接读得懂；
 *    失败也返回一句人话，绝不抛异常/返回空串（空串等于静默失败）。
 *  - [toolsJson] 产 OpenAI tools 数组（插入序固定，便于测试与缓存）。
 */
class ToolSpec(
    val name: String,
    val description: String,
    /** JSON Schema properties 对象。 */
    val parameters: JObj,
    val handler: suspend (JObj) -> String,
)

class ToolRegistry(specs: List<ToolSpec>, disabled: Set<String> = emptySet()) : ToolPort {

    private val specs: List<ToolSpec> = specs.toList()
    private val byName: Map<String, ToolSpec> = this.specs.associateBy { it.name }

    /**
     * 运行时禁用集合（E-5）：设置页关闭「联网搜索」时不让模型看到 web_search。
     * 只改引用（copy-on-write），读方拿到的要么旧集合要么新集合，避免并发遍历中改集合。
     */
    @Volatile
    private var disabled: Set<String> = disabled.toSet()

    fun names(): List<String> = specs.map { it.name }

    fun has(name: String): Boolean = byName.containsKey(name)

    /** 是否已注册且未被禁用（技能层 hasWebSearch 用这个，不能用 has）。 */
    fun isEnabled(name: String): Boolean = byName.containsKey(name) && name !in disabled

    /** 运行时开关：off=true 表示从工具列表隐藏并拒绝调用。 */
    fun setDisabled(name: String, off: Boolean) {
        val cur = disabled
        disabled = if (off) cur + name else cur - name
    }

    /**
     * OpenAI `tools` 字段的内容（数组 JSON）。
     *
     * @param excluding 本次请求额外不提供给模型的工具（一次性、不改全局 disabled）。
     *   vc67：联网确定性短路已注入素材块的轮次用它摘掉 web 工具——"不要再调工具"只写在 prompt
     *   里挡不住 4B（1220 真机：短路后模型仍调 web_search 且 query 是无关旧词，结果盖掉素材）。
     */
    fun toolsJson(excluding: Set<String> = emptySet()): JArr {
        val arr = JArr()
        for (s in specs) {
            if (s.name in disabled || s.name in excluding) continue
            val fn = JObj()
                .put("name", s.name)
                .put("description", s.description)
                .put("parameters", s.parameters)
            arr.put(JObj().put("type", "function").put("function", fn))
        }
        return arr
    }

    override suspend fun call(name: String, argsJson: String): String {
        val spec = byName[name]
            ?: return "工具不可用: 没有名为「$name」的工具。可用工具：" + specs.filter { it.name !in disabled }.joinToString("、") { it.name }
        if (name in disabled) return "工具不可用: 没有名为「$name」的工具。可用工具：" + specs.filter { it.name !in disabled }.joinToString("、") { it.name }
        // D1-T1：参数不是合法 JSON 对象时不再静默回落空参调用（那会把缺参错误计成「成功」）；
        // 空白串视为无参 {}，维持旧行为。
        val args: JObj = if (argsJson.isBlank()) {
            JObj()
        } else {
            try {
                parseJson(argsJson) as? JObj
                    ?: return "工具执行失败: 参数不是合法 JSON 对象：" + argsJson.take(40)
            } catch (_: Throwable) {
                return "工具执行失败: 参数不是合法 JSON 对象：" + argsJson.take(40)
            }
        }
        return try {
            spec.handler(args)
        } catch (e: ToolFailure) {
            // D1-T1：缺必填参数等确定性失败，走「工具执行失败」前缀（isToolFailure 可判）
            "工具执行失败: " + (e.message ?: "参数缺失")
        } catch (t: Throwable) {
            "工具「$name」执行出错：" + (t.message ?: t::class.simpleName ?: "未知错误")
        }
    }
}

/** 参数 schema 构造小工具：只声明 type/properties/required，等价于手写 JSON。 */
internal fun schema(properties: Map<String, Pair<String, String>>, required: List<String>): JObj {
    val props = JObj()
    for ((k, v) in properties) {
        props.put(k, JObj().put("type", v.first).put("description", v.second))
    }
    val req = JArr()
    required.forEach { req.put(it) }
    return JObj().put("type", "object").put("properties", props).put("required", req)
}
