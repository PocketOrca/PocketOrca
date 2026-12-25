<div align="center">

<img src="composeApp/src/androidMain/res/drawable-nodpi/ic_launcher_foreground.png" width="110" alt="PocketOrca"/>

# PocketOrca

**Your pocket companion — the Agent with a "good memory."**

[中文](#中文)

`Android · Kotlin Multiplatform · Apache-2.0`

[Download](#get-the-app) · [Report an issue](../../issues) · [Discussions](../../discussions)

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/PocketOrca/PocketOrca" alt="Release"/></a>
  <a href="#get-the-app"><img src="https://img.shields.io/badge/platform-Android-3DDC84" alt="Android"/></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/PocketOrca/PocketOrca" alt="License"/></a>
  <a href="../../discussions"><img src="https://img.shields.io/badge/discussions-welcome-2ea44f" alt="Discussions"/></a>
</p>

</div>

---

# English

Most AI chat apps forget you the moment you close them — and quietly claim they "saved that"
when they saved nothing. **PocketOrca takes the opposite bet: an agent with real memory and
accountable execution, built in the hope that a 70-year-old mother or a 6-year-old can pick it
up and use it — with zero configuration.**

## What makes it different

- 🧠 **It actually remembers you.** Three-layer memory — structured facts, verbatim conversation
  recall across sessions, and skills. Tell it once "my car is a black Tiguan": force-stop the
  app, open a brand-new chat, ask "what car do I have?" — it answers. Most chat clients store
  nothing between sessions; the ones that do keep a single text file.
- 🛡️ **It doesn't lie about what it did.** Time, math, "remember that…", notes, and search intent
  are executed by *deterministic code*, not by a small model's judgment. If a reply claims
  "I've saved that" or "I found online that…" but no tool actually ran, the app appends a public
  correction. No silent failures, no fabricated answers.
- 🔍 **Web research, not a search box.** A deterministic pipeline: intent → query fan-out →
  multi-engine retrieval → page reading → **numeric cross-validation across sources** → answers
  with numbered `[1][2]` citations, each dated. Junk results are rejected layer by layer —
  if nothing good is found, it says so. *Rather report nothing than serve garbage.*
- 🔒 **Your data never leaves the device.** Memory, conversations, and documents live in a local
  database and plain readable files — one-tap export, one-tap delete. No account, no server,
  no telemetry. The only outbound traffic is your own API calls and search queries to search
  engines — disclosed and switchable.
- 🤝 **Pairs seamlessly with PocketOrca-LLM.** Already have PocketOrca-LLM on your phone? The
  first-run guide opens it in one tap and your local model is ready. Not installed? Any
  OpenAI-compatible endpoint works (DeepSeek, GLM, …) — or try Mock mode with zero setup.
- 🌍 **Zero friction.** Chinese & English, streaming replies paced like natural speech, tap-able
  citations, quote any message, regenerate, links open in place.

## How it compares to a typical chat client

| | Typical chat client | PocketOrca |
|---|---|---|
| Memory across sessions | None, or one text file | Facts + episodes + skills, conflict-aware |
| "I saved that" claims | Model says it, nothing happened | Code-verified; false claims get a public correction |
| Web answers | Model summarizes snippets | Research pipeline with cross-checked, dated citations |
| Tool execution | Depends on the model's mood | Deterministic short-circuits + budgets + stuck-loop detection |
| Your data | Often synced to a cloud | Local files, exportable, deletable |

## Get the app

1. **Install** — grab the latest APK from [Releases](../../releases).
2. **First-run guide** — pick a language and a theme color, then set up a model: if
   PocketOrca-LLM is installed, open it in one tap; otherwise paste any OpenAI-compatible
   endpoint + key and tap "Fetch models".
3. **Chat.**

> v0.1.0 runs models via your own API key (BYOK). A built-in local inference engine is the
> v0.2 goal — see [Roadmap](#roadmap).

<p align="center">
  <img src="img/demo-memory.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="Memory: tell it once, force-stop, it still remembers"/>
  <img src="img/demo-citations.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="Web research with numbered, dated citations"/>
  <img src="img/demo-first-run.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="Zero-config first run"/>
  <img src="img/demo-tools.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="Deterministic tools: notes, calc, artifacts"/>
</p>

## Under the hood (for the curious)

- **Kotlin Multiplatform core + Compose Multiplatform UI** — one core (memory, agent loop,
  tools, web pipeline) shared across platforms; only thin platform shells differ.
- **Proven, not promised**: the memory engine was ported line-by-line from a battle-tested
  implementation and is pinned by byte-level golden tests — ~900 tests green on every change.
- **9 built-in tools** (now / calc / note / remember / recall_chat / read_chat /
  save_artifact / list_artifact / read_artifact) + web trio (web_search / web_research /
  open_url), plus a skill system loaded by trigger words.

## Roadmap

- **v0.1.x** — three-channel memory loading, summary compression, self-authored skills
- **v0.2** — built-in local inference engine (small MoE on flagship SoCs; older devices get a
  plain-chat tier that auto-upgrades to the full agent when a cloud key is configured); iOS build

## License

Code: Apache-2.0. The name and orca logo are PocketOrca trademarks — forks welcome, impostors not.

---

# 中文

大多数 AI 聊天应用在你关掉它的那一刻就忘光了你——还会一本正经地说"已经帮你记下了"，实际什么都没存。**PocketOrca 反着做：一个有真实记忆、对自己的行为负责的 Agent，希望让 70 岁的母亲和 6 岁的孩子都能用起来，零配置。**


<p align="center">
  <img src="img/demo-memory.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="记忆：说一次，强停后仍记得"/>
  <img src="img/demo-citations.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="联网研究：带编号与日期的引用"/>
  <img src="img/demo-first-run.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="零配置首次引导"/>
  <img src="img/demo-tools.gif" width="260" style="border:1px solid #d0d7de; border-radius:12px; margin:4px;" alt="确定性工具：便签、计算、产物"/>
</p>
## 我们的不同

- 🧠 **真的记得你。** 三层记忆——结构化事实、跨会话的原文召回、技能层。说一次"我的车是黑色途观"：强制停止 App、开一个全新对话、问"我的车是什么"——它答对。多数聊天客户端跨会话什么都不存；有存的也只是一个文本文件。
- 🛡️ **不谎报自己做过的事。** 时间、计算、"帮我记住"、便签、联网意图由**确定性代码**执行，不赌小模型的判断。回复里说"已记下/查到了"但实际没执行，App 会当众追加更正。没有无声失败，没有编造。
- 🔍 **联网研究，不是搜索框。** 确定性管道：意图 → 查询扇出 → 多引擎检索 → 抓页阅读 → **多源数字交叉验证** → 带编号 `[1][2]` 引用、每条带日期的回答。垃圾结果逐层拒绝，查不到就如实说。*宁可查不到，不给垃圾。*
- 🔒 **数据不出设备。** 记忆、对话、文档全在本机数据库和可读明文文件里——一键导出、一键删除。无账号、无服务端、无埋点。仅有的对外流量是你自己的 API 调用和发给搜索引擎的查询词——如实申报、可关闭。
- 🤝 **和 PocketOrca-LLM 无缝配套。** 手机里已经装了 PocketOrca-LLM？首启引导一键打开它，本地模型即刻就位；没装也可以填任何 OpenAI 兼容端点（DeepSeek、GLM……），或者先开 Mock 免配置体验。
- 🌍 **零摩擦。** 中英双语、拟人节奏的流式吐字、可点引用、任意消息可引用、重新生成、链接原地打开。

## 和典型聊天客户端的对比

| | 典型聊天客户端 | PocketOrca |
|---|---|---|
| 跨会话记忆 | 无，或一个文本文件 | 事实 + 情景 + 技能，冲突自动取代 |
| "已保存"宣称 | 模型随口说，啥也没发生 | 代码核验；谎报会被当众更正 |
| 联网回答 | 模型复述摘要片段 | 研究管道：交叉验证、带日期引用 |
| 工具执行 | 看模型心情 | 确定性短路 + 运行预算 + 卡死检测 |
| 你的数据 | 常被同步上云 | 本机文件，可导出、可删除 |

## 获取应用

1. **安装** —— 从 [Releases](../../releases) 下载最新 APK。
2. **首次引导** —— 选语言、挑主题色，然后配模型：装了 PocketOrca-LLM 就一键打开；没有就填 OpenAI 兼容端点 + Key，点「获取模型列表」即可。
3. **开聊。**

> v0.1.0 通过你自己的 API Key 用模型（BYOK）。内置本地推理引擎是 v0.2 目标，见[路线图](#路线图)。

## 底层（给好奇的人）

- **Kotlin Multiplatform core + Compose Multiplatform UI** —— 记忆、Agent 循环、工具、联网管道一份核心代码跨平台共享，平台差异只在薄壳。
- **证明出来的，不是承诺出来的**：记忆引擎由久经真机考验的实现逐行平移，字节级 golden 测试钉住——每次改动约 900 条测试全绿。
- **9 个内置工具**（now / calc / note / remember / recall_chat / read_chat / save_artifact / list_artifact / read_artifact）+ 联网三件套（web_search / web_research / open_url），外加按触发词加载的技能系统。

## 路线图

- **v0.1.x** —— 记忆三通道加载、摘要式压缩、模型自写技能
- **v0.2** —— 内置本地推理引擎（旗舰 SoC 跑小激活 MoE；旧设备纯对话档，配云端 Key 自动升级完整 Agent）；iOS 构建

## 许可

代码：Apache-2.0。名称与虎鲸图标为 PocketOrca 商标——欢迎 fork，禁止冒充。
