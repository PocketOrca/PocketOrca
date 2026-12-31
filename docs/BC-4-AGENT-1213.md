# BC-4：C 端口 + D 网络/循环

日期：1213 · jvmTest **100 绿** · `:core:assembleDebug` 通 · commonMain `grep android.` = 0
对拍总量：**C/D 组 226 例**（agent 静态 207 + llmport 7 场景 + 工具循环 4 场景 + extract 8 例）+ MemoPort 功能 6 例

## 一、交付

| 内容 | 文件 |
|---|---|
| C 端口值对象（LlmPort/ToolPort/MemoryPort/Sink + LlmCall/LlmRound/AgentSession） | `core/.../agent/AgentPorts.kt` |
| ApiBase（base/ctx/models 解析） | `core/.../agent/ApiBase.kt` |
| CompactLogic（估算/阈值/预算/摘要体/裁剪） | `core/.../agent/CompactLogic.kt` |
| AgentLoop 静态部分（MAX_ROUNDS/READ_MS/compactToolHistory/slimResult） | `core/.../agent/AgentLoop.kt` |
| SseParse（delta/reasoning 抽取、tool_calls 拼装、stats、foldClip） | `core/.../agent/SseParse.kt` |
| **KtorLlmPort**（唯一 SSE 实现，HTTP 由 HttpURLConnection 换 Ktor） | `core/.../agent/KtorLlmPort.kt` |
| CompactClient（摘要一次性请求 + extractContent） | `core/.../agent/CompactClient.kt` |
| **AgentApi + AgentLoopRunner + PlainChatRunner** | `core/.../agent/AgentApi.kt` |
| MemoPort（会话冻结注入） | `core/.../memo/MemoPort.kt` |
| ExtractClient（抽取一次性请求） | `core/.../memo/ExtractClient.kt` |
| 平台装配 `newKtorClient()`（okhttp 引擎） | `core/src/{jvm,android}Main/.../agent/KtorActuals.kt` |

探针：`probe-agent.sh`（静态 207 + 工具循环 4）、`probe-llmport.sh`（假服务端 7）、`probe-extract.sh`（+8 例）。

## 二、对拍口径

1. **静态/纯函数**（207 例）：`call+inputs+out` 逐条比；结构化输出按 JSON 结构比（org-json 是 HashMap 键序）。
2. **KtorLlmPort**（7 场景）：场景脚本 `scenarios/llmport.json` 两侧共用（本机 HttpServer 回放同一字节流），
   比 `status/error/content/reasoning/pieces/tokens/promptTokens/finishReason/toolCalls/deltas/reasonings`；
   `statsJson` 剔除 `total_ms`/`first_token_ms`（墙钟量）后比。
   覆盖：纯聊、timings 汇总、tool_calls 跨 chunk 拼装、HTTP 500 折叠错误体、200 体内 error、**CRLF 且无 [DONE]**、finish=tool_calls 但无 tool_calls。
3. **工具循环**（4 场景）：`scenarios/loop.json` 给「按序响应串」，两侧同跑；比 listener 事件序列 + done 状态 + **每一轮实际发出的请求体**（结构比）。覆盖：两轮收尾、同轮双工具、同参连续熔断、第二轮 500 传播。
4. **MemoPort**（6 例功能测试）：S0 落位、块插在最后一条 user 之前、**重复注入字节不变**、开关关闭后 S0 全剥还原原始 system、新会话重算、requestRefresh 替换不叠加、null 端口空转。
5. **变异验证**：手改 golden 一字 → 测试立红（证明对拍有牙）。

## 三、偏差（如实）

1. **SpeechPort 不搬**（E 组作废）；`McpToolPort` 换 `ToolPort` 接口（工具注册表在 BC-5）。
2. **`Thread` → `CoroutineScope`**：旧 `new Thread(job).start()`；新由调用方给 scope（Android 侧 Dispatchers.IO）。"一次请求一个会话"语义不变。
3. **PlainChatRunner 异常兜底**：旧实现线程静默死亡、listener 永不回调；新实现兜底 `onDone(-1, {"error":...})`。这是唯一**有意加强**的行为（失败必须报失败）。
4. **`MemoPort` synchronized → suspend + Mutex**：commonMain 无 synchronized；Mutex 不可重入，故注入实现抽 `injectLocked` 由 `inject`/`injectBody` 共用。
5. **`statsFrom(null)` 旧实现直接 NPE** → 不构成行为契约，不录 golden；Kotlin 容 null 属安全超集。
6. **`Json.optInt` 修正**：Boolean 曾映射 true=1，org.json 实际回落默认值（对拍实锤，已改）。
7. **请求体键序**：旧 `JSONObject` 是 HashMap 键序、新是插入序 → 请求体按 JSON 结构比（语义全等，模型无感知）。
8. **`Log.*` 观测点**：`KtorLlmPort` 收一个 `log: (tag, msg) -> Unit`，默认静默，由 app 注入 AppLog；工具循环的 2000 字错误体取证保留为 `logHttpErrorBody` 开关。
9. **超时口径**：connect 5s；read 由调用方（纯聊 960s / 工具循环 60s / 摘要 12s / 抽取 60s）；新增总超时 = read+30s（旧实现只有 connect+read）。

## 四、坑

- **行切分不能靠 `readUTF8Line`**：自己按字节切，语义对齐 `BufferedReader.readLine`（`\n`/`\r`/`\r\n` 都算行尾）。场景 `crlf_no_done` 就是这条的钉子。
- **探针写 golden 前必须先真的调那个函数**：`compactToolHistory` 最初只序列化了输入未调用，录出「什么都没变」的假 golden，测试当场红。
- **探针入参必须全录**：`statsFrom` 只录了 chunk 未录 elapsed/firstTok → 无法重放；`summaryBody` 漏录 maxTokens 同理。
- **`statsJson` 是墙钟量**：`total_ms`/`first_token_ms` 两侧永远不同，只能剔键比。
- **Ktor 3.2.3 API 名**：`readAvailable` 是 `io.ktor.utils.io` 扩展（要 import）；`resp.call.cancel()` 走 `kotlinx.coroutines.cancel`（HttpClientCall 是 CoroutineScope）；`io.ktor.client.plugins.timeout` 需已 install HttpTimeout。
- **`kotlin.concurrent.atomics.AtomicLong` 无 `addAndGet`**，用 `addAndFetch(1L)`。
- **agent.json 里 AgentApi 是接口替身**（Listener/SinkBridge 由 sed 从真源码抽），逻辑零参与——这条和 BC-2f 的 `MAIN_CID` 同法。

## 五、下一步（BC-5）

5 工具（now/calc/note/remember/recall_chat）+ ToolRegistry + ChatStore 接 agent loop；之后 BC-6 端到端（真端点冷启 + 重启会话保留）并闭合 `hits/resident` 现算证据链。
