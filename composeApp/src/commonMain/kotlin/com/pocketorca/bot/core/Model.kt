package com.pocketorca.bot.core

import com.pocketorca.bot.ui.L

import kotlinx.serialization.Serializable

/**
 * 数据契约（冻结，对应 PocketOrca-UI src/types/index.ts）。
 * UI / mock / http / 测试四方引用同一份；memo 平移 KMP 时以此为准。
 */
@Serializable
enum class Role { USER, ASSISTANT }

@Serializable
data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val streaming: Boolean = false,
    val done: Boolean = false,
    /** vc59 引用：本消息引用的上一条消息原文（整段全文，不截断）；空 = 无引用。 */
    val quote: String = "",
)

/** 多会话（对应 types/index.ts Conversation；标题=首条消息前 20 字）。 */
@Serializable
data class Conversation(
    val id: String,
    val title: String,
    val messages: List<ChatMessage> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** 设置（对应 services/settings.ts Settings，字段名一致）。 */
@Serializable
data class Settings(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val dark: Boolean = true,
    /** 原则 #9：mock 与 http 同接口，断网可跑通全 UI。 */
    val useMock: Boolean = false,
    /** 主题色 id（见 ui/AccentPalette：orange/blue/violet/emerald/rose/cyan）。 */
    val accent: String = "orange",
    /** 毛玻璃质感开关（iOS 风格半透明 + 背景极光）。 */
    val glass: Boolean = true,
    /** 消息正文字号（sp）：13 小 / 15 标准 / 17 大 / 20 特大。 */
    val fontSize: Int = 15,
    /** 消息正文颜色：default 默认 / accent 主题色 / soft 柔和灰 / contrast 高对比黑白。 */
    val fontColor: String = "default",
    /** 背景：solid 纯色 / effect 纯色+主题特效（默认）/ aurora 极光。 */
    val bgStyle: String = "effect",
    /**
     * 上下文窗口（token）——0 = 自动（默认）：跟随模型自己给出的窗口
     * （llama.cpp /props > /models 条目 > 已知模型表），拿不到就**不裁剪**。
     * 手动填 >0 时按该值裁剪（范围 2048–131072）。
     */
    val contextWindow: Int = 0,
    /**
     * 联网搜索（模块 E）：默认开。关闭后 web_search 不注册给模型，技能层自动剥步骤。
     * 注意：开启时查询词会发给 bing.com/维基（Play 数据安全需申报）。
     */
    val webSearch: Boolean = true,
    /**
     * W2 L4 自定义搜索端点（SearXNG/Bocha 等任意兼容端点）：空 = 不参与 failover。
     * 出机由用户自行配置并自担，App 不申报（任务书 §1 用户拍板 1214）。
     */
    val searchEndpoint: String = "",
    val searchEndpointKey: String = "",
    /**
     * vc56 三端点槽位（BYOK 多地址）：每槽自持 label/base/key。空 = 旧版单端点用户（未迁移，
     * 首启由 [migrateEndpoints] 用旧 baseUrl/apiKey 种子第 0 槽，老用户无感升级）。
     * baseUrl/apiKey 保留为「当前活动槽」的镜像字段：历史读写路径（KtorChatService/抽取）不动。
     */
    val endpoints: List<EndpointProfile> = emptyList(),
    /** 当前活动槽位下标（0..2）；越界会被 [syncActive] 钳制。 */
    val activeEndpoint: Int = 0,
    /**
     * i18n Beta（1223）：界面语言。system 跟随系统（默认）/ zh 简中 / en 英文。
     * 只加字段不改名，旧 JSON 兼容（kotlinx 默认值回落）。
     */
    val language: String = LANG_SYSTEM,
    /**
     * vc76 欢迎引导（首启 onboarding）：false = 首启显示欢迎页+API 配置页。
     * 旧用户兼容：AppRoot 侧用 baseUrl 非空判「已配置」跳过引导，不靠此字段。
     */
    val onboarded: Boolean = false,
) {
    /** 与 web 端 canSend 同口径：有模型名，或开了 mock。 */
    val canSend: Boolean get() = model.isNotBlank() || useMock
}

/** vc56 单个 BYOK 端点槽位。@Serializable：只加字段不改名，旧 JSON 兼容（kotlinx 默认值回落）。 */
@Serializable
data class EndpointProfile(
    val label: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
)

/** 旧版单端点 → 三槽迁移：只种一次（endpoints 为空且旧字段非空），幂等。 */
fun Settings.migrateEndpoints(): Settings =
    if (endpoints.isEmpty() && (baseUrl.isNotBlank() || apiKey.isNotBlank())) {
        copy(
            endpoints = listOf(EndpointProfile(label = L("地址1","Endpoint 1"), baseUrl = baseUrl, apiKey = apiKey)),
            activeEndpoint = 0,
        )
    } else {
        this
    }

/** 活动槽钳制 + 镜像同步：baseUrl/apiKey 始终等于活动槽内容（读写历史路径零改动）。 */
fun Settings.syncActive(): Settings {
    if (endpoints.isEmpty()) return this
    val i = activeEndpoint.coerceIn(0, endpoints.lastIndex)
    val p = endpoints[i]
    return copy(activeEndpoint = i, baseUrl = p.baseUrl, apiKey = p.apiKey)
}

/** 编辑活动槽字段（设置页 Base URL / Key 输入框的唯一写入口）。 */
fun Settings.editActive(baseUrl: String? = null, apiKey: String? = null): Settings {
    var s = migrateEndpoints()
    if (s.endpoints.isEmpty()) {
        // 全新用户（旧字段也空）：首个编辑动作直接种第 0 槽
        s = s.copy(endpoints = listOf(EndpointProfile(label = L("地址1","Endpoint 1"))))
    }
    val i = s.activeEndpoint.coerceIn(0, s.endpoints.lastIndex)
    val p = s.endpoints[i]
    val np = p.copy(baseUrl = baseUrl ?: p.baseUrl, apiKey = apiKey ?: p.apiKey)
    val ne = s.endpoints.toMutableList().also { it[i] = np }
    return s.copy(endpoints = ne, baseUrl = baseUrl ?: p.baseUrl, apiKey = apiKey ?: p.apiKey)
}

/** 切换/创建活动槽（空槽点击即建空档，用户再填地址；模型名保留待新端点重拉后回落）。 */
fun Settings.switchEndpoint(index: Int): Settings {
    val target = index.coerceIn(0, 2)
    var eps = endpoints
    while (eps.size <= target) eps = eps + EndpointProfile(label = L("地址","Endpoint ") + "${eps.size + 1}")
    return copy(endpoints = eps, activeEndpoint = target).syncActive()
}


/** 会话标题口径：取前 20 字，超出加省略号。 */
fun titleOf(firstMessage: String): String {
    val t = firstMessage.trim()
    return if (t.length > 20) t.take(20) + "..." else t
}
