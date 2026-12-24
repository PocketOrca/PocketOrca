<div align="center">

<img src="composeApp/src/androidMain/res/drawable-nodpi/ic_launcher_foreground.png" width="120" alt="PocketOrca"/>

# PocketOrca Bot

**An agent that remembers you — and does the right thing for you.**

一个记得你、替你把事做对的手机 Agent · Android · Kotlin Multiplatform

[English](#english) | [中文](#中文)

Apache-2.0 · v0.1.0

</div>

---

# English

Most mobile AI apps are chat tools: you talk, they answer, everything is forgotten tomorrow.
**PocketOrca Bot is not a chat tool.** It is an agent with persistent memory, deterministic
execution discipline, and built-in web research — designed so that a 70-year-old or a 6-year-old
can use it with zero configuration.

## Why PocketOrca Bot is different

### 1. It remembers you — three-layer memory, not a context window

| Layer | What it holds | How it works |
|---|---|---|
| **Facts** | Structured triples (`entity · predicate · value`) | Retrieved and injected on every relevant turn; conflicts are superseded, not duplicated |
| **Episodes** | Verbatim conversation history | Cross-session recall — ask "where did I say I was going?" in a brand-new chat and it answers |
| **Skills** | Procedural knowledge (SKILL.md style) | Loaded by trigger words, like a skill system for the agent itself |
| **Artifacts** | Documents it wrote (articles, notes) | Content-addressed files; referenced, never crammed into prompts |

Tell it once "my car is a black Tiguan" — force-stop the app, open a new chat, ask "what car do
I have?" — it answers. Verified on real devices.

### 2. Small models don't fail silently — determinism by design

Small on-device models are unreliable at deciding *when* to act. So PocketOrca Bot doesn't gamble
on the model:

- **Deterministic short-circuits**: time questions, math, "remember that…", note-taking, and
  search intent are executed by *code*, not by the model. "What time is it?" answers in 0.01s,
  not 4 seconds of hallucinated weekday.
- **Assertion audit**: if the reply claims "I've saved that" or "I found online that…" but no tool
  actually ran, the app appends a public correction — the agent is not allowed to lie about what it did.
- **Execution discipline**: structured tool failures (never "success" on a malformed call),
  stuck-loop detection, run budgets (≤24 tool calls / 5 min), context window management.
- **Anti-fabrication web layer**: every search result passes a relevance hard-gate — junk engines
  are rejected layer by layer, and when nothing good is found it *says so* instead of inventing.
  "Rather report nothing than serve garbage."

### 3. Web research pipeline, not a search box

`web_research` runs a deterministic pipeline: intent classification → query fan-out (≤3, with
recency/year expansion) → multi-engine retrieval (Bing → Sogou → Baidu → DuckDuckGo → custom
endpoint, with health circuit-breaking) → page fetching & local extraction → **numeric
cross-validation across sources** → synthesis with numbered `[1][2]` citations, each carrying the
page's own date. Disagreements between sources are shown, never silently resolved.

### 4. Bring your own key — and stay private

- OpenAI-compatible endpoints (3 slots, per-slot model picker in the top bar). Works with local
  llama-server, DeepSeek, GLM, or anything speaking the protocol — including non-`/v1` version paths.
- **Your data never leaves the device**: memory, conversations, artifacts live in a local SQLite
  database and plain readable files. One-tap export (JSON), one-tap delete. The only traffic is
  your own API calls and search queries to search engines — disclosed, switchable, no account,
  no server, no telemetry.

### 5. Built for everyone (the "zero-friction" bar)

Zero configuration · single entry · short paths · fully automatic. Pure-text input, streaming
replies paced like natural speech, tap-able citations, quote-any-message, regenerate,
tap-to-open links. Chinese & English UI, follows system language.

## What's inside (v0.1.0)

- **9 built-in tools**: `now` `calc` `note` `remember` `recall_chat` `read_chat` `save_artifact`
  `list_artifact` `read_artifact`, plus the web trio `web_search` `web_research` `open_url`
- **Skills**: article writing, web research workflow, note organizing, simple calc — loaded as
  injected contracts, with deterministic fallbacks when a tool is unavailable
- **Architecture**: Kotlin Multiplatform core (`core/` — memory, agent loop, tools, web) +
  Compose Multiplatform UI. Android today; iOS compiles as a build target.
- **Memory engine** ported line-by-line from a battle-tested Java implementation, with byte-level
  golden tests (~900 tests green) — behavior equivalence is proven, not promised.

## Roadmap

- **v0.1.x** — three-channel memory loading, summary compression, self-authored skills, custom search polish
- **v0.2** — built-in local inference engine (small MoE on flagship SoCs; plain chat tier for
  older devices, auto-upgraded to full agent when a cloud key is configured)

## License

Code: Apache-2.0. The name and orca logo are PocketOrca trademarks — forks are welcome, impostors are not.

---

# 中文

大多数手机 AI 应用是聊天工具：你说话，它回答，明天全部忘光。
**PocketOrca Bot 不是聊天工具。** 它是有持久记忆、确定性执行纪律和内置联网研究的 Agent ——
设计标准是：70 岁的母亲和 6 岁的孩子拿来就能用，零配置。

## 我们的不同

### 1. 它记得你 —— 三层记忆，不是一个上下文窗口

| 层 | 存什么 | 怎么工作 |
|---|---|---|
| **事实层** | 结构化三元组（`实体 · 谓词 · 值`） | 每轮按相关性注入；同事项冲突自动取代，不重复堆积 |
| **情景层** | 会话原文 | 跨会话召回——全新对话里问"我之前说过去哪出差"，它答得上来 |
| **技能层** | 程序性知识（SKILL.md 式） | 按触发词加载，是 Agent 自己的技能系统 |
| **产物层** | 它写过的文章/便签 | 内容寻址文件，引用式使用，绝不塞进提示词 |

说一次"我的车是黑色途观"——强制停止 App、开新对话、问"我的车是什么"——它答对。真机验证过。

### 2. 小模型不默默失败 —— 确定性优先

端侧小模型靠不住"该不该行动"的判断，所以我们不让模型赌：

- **确定性短路**：时间、计算、"帮我记住"、便签、联网意图由**代码**执行，不走模型。"现在几点"0.01 秒作答，不会胡编星期几。
- **宣称审计**：回复里说"已记下/查到了"但本轮没有实际执行，App 会当众追加更正——Agent 不许谎报自己做过的事。
- **执行纪律**：工具失败结构化（非法调用绝不计成功）、卡死检测、运行预算（≤24 次工具调用 / 5 分钟）、上下文窗口管理。
- **反编造联网层**：每条搜索结果过硬相关性校验，垃圾引擎逐层拒绝，查不到就**如实说查不到**。"宁可查不到，不给垃圾。"

### 3. 研究管道，不是搜索框

`web_research` 是确定性管道：意图分类 → 查询扇出（≤3，时效类自动补年份）→ 多引擎检索
（Bing → 搜狗 → 百度 → DuckDuckGo → 自定义端点，带熔断健康层）→ 抓页与本地抽取 →
**多源数字交叉验证** → 带编号 `[1][2]` 引用的合成回答，每条来源带页内日期。来源打架会明示
"来源不一致"，绝不擅自取舍。

### 4. 自带钥匙，数据不出机

- OpenAI 兼容端点（3 槽位，顶栏切模型）。llama-server、DeepSeek、GLM……一切兼容协议都行，含非 `/v1` 版本路径。
- **数据不出设备**：记忆、对话、产物全在本机 SQLite 和可读明文文件里。一键导出（JSON）、一键删除。唯一的对外流量是你自己的 API 调用和发给搜索引擎的查询词——如实申报、可关闭。无账号、无服务端、无埋点。

### 5. 为所有人而做（"零摩擦"标准）

零配置 · 单入口 · 短链路 · 全自动。纯文字输入、拟人节奏的流式吐字、可点引用、任意消息可引用、重新生成、链接可点。中英双语界面，跟随系统语言。

## v0.1.0 里有什么

- **9 个内置工具**：`now` `calc` `note` `remember` `recall_chat` `read_chat` `save_artifact`
  `list_artifact` `read_artifact`，外加联网三件套 `web_search` `web_research` `open_url`
- **技能**：写文章、联网研究流程、便签整理、简单计算——以注入合同加载，工具不可用时确定性兜底
- **架构**：Kotlin Multiplatform core（记忆 / Agent 循环 / 工具 / 联网）+ Compose Multiplatform UI。Android 现行；iOS 为可编译目标。
- **记忆引擎**由久经真机考验的 Java 实现逐行平移，字节级 golden 测试（约 900 条测试全绿）——行为等价是证明出来的，不是承诺出来的。

## 路线图

- **v0.1.x** —— 记忆三通道加载、摘要式压缩、模型自写技能、自定义搜索打磨
- **v0.2** —— 内置本地推理引擎（旗舰 SoC 跑小激活 MoE；旧设备降级纯对话档，配了云端 key 自动升级完整 Agent）

## 许可

代码：Apache-2.0。名称与虎鲸图标为 PocketOrca 商标——欢迎 fork，禁止冒充。
