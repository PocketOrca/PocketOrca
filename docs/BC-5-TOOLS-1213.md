# BC-5 · 5 工具 + ToolRegistry + ChatStore 接 agent loop（1213）

> 范围：BRIEF-v0.1.0 模块 B 的「agent loop 骨架 + 5 工具（now/calc/note/remember/recall_chat，免配置）」。
> 验收口径（BC-0 评估表）：真机能聊、能调 5 工具。**真机待验**（见 §5）。

## 1. 新增代码

### core（commonMain，纯逻辑，无 android 引用）

| 文件 | 内容 |
|---|---|
| `core/.../tools/ToolRegistry.kt` | `ToolSpec(name, description, parameters, handler)` + `ToolRegistry : ToolPort`；`toolsJson()` 产 OpenAI `tools` 数组（插入序固定）；未知工具/参数解析失败/执行异常都转人话文本，**永不抛、永不返回空串** |
| `core/.../tools/Calc.kt` | 递归下降算式求值：`+ - * / % () ^`、负号、小数、百分号后缀（15%）、全角归一（＋－×÷（）１２３）、千分位逗号；**不 eval 任意代码**（P1 红线）；结果格式化用 `floor(x*1e10+0.5)` 避免 0.30000000000000004 |
| `core/.../tools/BuiltinTools.kt` | 5 个工具实现，依赖端口注入（时钟 / MemoFiles / FactStore / ChatStore，均可换测试实现） |

### composeApp（接线）

| 文件 | 内容 |
|---|---|
| `AndroidMain/net/AgentChatService.kt` | `ChatService` 实现：`KtorLlmPort` + `ToolRegistry` + `MemoPort` 组装 `AgentApi`，走工具循环；工具活动行走独立事件、不进正文；`record()` 把会话消息写进 bot 自有 `bot.db` 的 `msg` 表（原文层），供 `recall_chat` 跨会话检索；关闭时 abort 在途连接 |
| `core/ChatService.kt` | `Flow<String>` → `Flow<ChatEvent>`（`Delta` / `Tool` 两态） |
| `core/ChatStore.kt` | 消费 `ChatEvent`；新增 `toolLine` 状态（流式时显示，结束/停止/失败清空）；新增 `onMessage` 回调（user/assistant 落库） |
| `ui/ChatRoute.kt` | 状态行显示 `toolLine`（主题色 11sp） |
| `MainActivity.kt` | 正式路径换 `AgentChatService`；Mock 仍离线演示 |
| `composeApp/build.gradle.kts` | `androidMain` 增 `implementation(project(":core"))`（此前 app 与 core 模块零依赖，A 阶段是独立实现） |

## 2. 工具契约（给模型看的 schema）

| 工具 | 参数 | 返回（人话） |
|---|---|---|
| `now` | 无 | `现在是 2026-12-13 14:23:05 星期日` |
| `calc` | `expr` | `= 1312`；失败 `算式有误：…` |
| `note` | `action`(add/list), `text` | `已记到便签：…` / 便签列表；文件 `files/memo/便签.md` |
| `remember` | `content`(必填), `ent`(默认我), `pred`(默认备忘) | `已记住：我 · 过敏 = 我对花生过敏`；写 `facts` 表 + `记忆.md` 双写 |
| `recall_chat` | `query` | `找到 N 条含「…」的历史消息：…`；空结果明说 |

设计取舍：

- **窄工具 + 显式 schema**：小模型（本地 2-4B 是终局）靠结构约束而非智力；`remember` 给 `content` 一句话 + 可选 ent/pred，避免逼模型填三元组；`recall_chat` 明确要求关键词而非整句问题。
- **纯文本返回**：不走 `{"ok":...}` JSON 包装——`AgentLoop.slimResult` 里 `!ok` 会被包成「工具不可用（MCP 服务可能未运行）」，对内置工具是误导文案；内置工具失败直接一句人话。
- **note 属产物层**：独立 `便签.md`，不进 `记忆.md`（产物是资产不是记忆，架构口径）。
- **原文层落地**：`recall_chat` 查 bot 自有 `bot.db`（core `ChatStore.search`，LIKE 转义、最新在前）。会话消息由 UI `onMessage` 回调同步写入；**BC-5 之前的历史消息不在库内**（SharedPreferences 旧数据未回填），回填属 BC-6 可选项。

## 3. 测试（jvmTest 100 → 109 绿）

`core/src/jvmTest/.../tools/ToolsTest.kt`（9 条，真 SQLite + 真文件层，不写假实现）：

- 注册表：5 工具顺序、`toolsJson` 结构、未知工具返回人话（含可用工具清单）；
- `calc`：四则/括号/百分比/取模/全角/千分位/负号；除零与残缺算式给人话错误；
- `now`：钉死时钟 → `2026-12-13 14:23:05 星期日` 精确串；
- `note`：add 两次 + list 命中 + 文件真实落盘 2 行；
- `remember`：写入后 `FactStore.active("我","过敏")` 真能查到；
- `recall_chat`：跨 cid 搜到历史消息；空结果文案精确。

门禁：`:core:jvmTest` 109 绿 · `:composeApp:testDebugUnitTest` 绿 · `:core:assembleDebug` 通 · `:composeApp:assembleDebug` 通 · `commonMain` `import android.` = 0。

## 4. 偏差与已知缺口（如实）

1. **真机验收未做**：VM 到 S25/S23U 的 5555/8086 当前均不可达（S25 拒绝连接、S23U 无路由，手机不在同一网段/未开无线调试）。b16 APK 已出，等设备回归后验「能聊 + 调工具」。
2. **工具循环的请求体键序**：`tools` 数组由 `JObj` 插入序生成（model/stream/messages/tools），旧 LLM 侧无内置工具可对拍，无 golden；BC-4 已验证循环本体（含每轮请求体）与旧实现等价。
3. **旧会话未进 `bot.db`**：`recall_chat` 只能搜到本次升级后的新消息。回填需从 SharedPreferences 遍历导入（BC-6）。
4. **工具行展示**：`toolLine` 只显示「最近一条」，不保留历史；中间消息气泡（interim）按 1213 挂账属 v0.1.x。
5. **`remember` 信任度固定 0.8**、`src="tool"`；无冲突提问 UI（FactStore 冲突进 pending 的行为沿用旧实现口径）。
6. **每轮都带 `tools`**：不支持 function calling 的模型会自行忽略或报错；v0.1.0 由用户选支持工具的模型（设置页自由填 model）。
7. **`listModels` 复用 `KtorChatService`**：两个 HTTP 客户端并存（列表用 KtorChatService 默认 client，对话用 AgentChatService client），未合并——避免动已验收的 A 阶段路径。
8. **`note` 文件名为 `便签.md`**（直接走 MemoFiles 裸名，不经过 MemoStore 的 `.md` 拼接）。

## 5. 产物

- `~/dl/pocketorca-bot-v0.1.0-b16-debug.apk`，versionCode 16，md5 `5692ef16`
- LAN：http://192.168.1.213:8000/pocketorca-bot-v0.1.0-b16-debug.apk
- b15（`ce89befc`）存档保留。

## 6. 下一步（BC-6）

端到端闭合：冷启 → 聊天 → 调工具 → 重启 → 跨会话问旧事能答；`hits/resident` 用新实现现算取证；四门禁全跑；旧会话回填 `bot.db` 决定做/不做。
