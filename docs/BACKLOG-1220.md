# BACKLOG 1220（真机反馈）— ✅ 已在 vc66 修复（见文末「vc66 落地」）

## B1 省略句确定性短路割裂（高优）
现象（S25 真机，同一会话）：问「华为最新的旗舰手机有哪些」→答 Mate 90/XT 二代（对）；
接一句「多少钱」→ 去算了个不相干的东西。改问「刚才问你的华为旗舰手机多少钱」→ 答对。

根因（代码实据）：
- `WebIntent.TIMELY_WORDS` 含 `"多少钱"` → `AgentChatService` vc56 确定性短路直接跑
  `web_research(query="多少钱")`（`WebIntent.query` = 剥搜索动词后 normalize，无主语）。
- `Skills.simple_calc.triggers` 也含 `"多少钱"` → 同句注入「记账算账」技能 → 模型去调 `calc`。
- 结构性根因：确定性层只吃 `lastUser` 原文，不看对话上下文；省略/指代句（「多少钱」）
  被当成可独立判定的意图。

修法（用户 1220 拍到先记账）：
- A 最小修：从 `WebIntent.TIMELY_WORDS` / `simple_calc.triggers` 删裸「多少钱」；加「省略句闸」
  （剥触发词后无内容词或句短 <5 字，且上一轮是助手回答 → 不短路，交模型带历史）。
- B 真修：省略句指代回填——从上一轮助手回复取实体词拼 query
  （「多少钱」+ 上轮「华为 Mate 90 / XT 二代」→「华为 旗舰 手机 多少钱」）再走联网。
- A+B 一起做；测试：新增「多少钱」「算一下」无主语用例（不得短路）+ 有主语用例仍短路。

## B2 自动联网 short-cut 的 query 与素材质量（同源，一并修）
现象：工具栏出现「⟡ 已自动联网检索（内容）」，括号里是原句剥过的四不像；回来的素材也不对。

逻辑（vc56 四级裁决链第③级，不是模型调 web_search）：
`AgentChatService.stream` → `settings.webSearch && WebIntent.hit(lastUser)` → 直接调
`web_research`（复合管道）→ `query = WebIntent.query(lastUser)` → 素材块
`【系统注入·网络检索素材】` 贴问题注入 → 模型只合成；检索失败如实收工不进模型。

问题：
1. shortcut 的 query = 用户原句归一后结果，而 `web_research` 的工具合同要求「实体+属性」关键词；
   走短路时没有模型帮忙改写 → `WebSearchTool.normalize` 只剥少量提问词（「有哪些」残留「有」），
   句中「的/款/最新款」留着 → 非自然查询。
2. `WebResearchTool.classify` 遇「最新」判 TIME → `addYearIfTimeSensitive` 给长句尾补年份；
   EN_VARIANTS 只覆盖 美联储/央行/CPI/GDP → 长句查询直接发给百度/搜狗。
3. `SearchRegistry.relevant` 只要求 3 字中文 n-gram 命中任一结果 → 含「华为」的无关页也放行
   （vc51 护栏的已知代价），素材一偏模型就合成出不对的内容。

修法：shortcut 的 query 加确定性改写（去虚词/疑问尾/量词，抽实体+属性；空则交模型）；
`normalize`/`fanout` 别对长句无脑补年份；relevant 的短 query（≤4 字）收紧（要求命中多个 n-gram）。

## vc66 落地（1220，commit 待推）

- `WebIntent`：`TIMELY_WORDS` 删「多少钱」；新增 `isEllipsis()`（剥动词/提问词/虚词后只剩裸属性词即省略句）；
  `query(text, prevUser = null)` 省略句 + 有上轮用户问题 → 用上轮主语回填（"华为最新旗舰手机 多少钱"）；
  新增 `QUERY_FILLERS` 清洗虚词/量词。
- `Skills`：`simple_calc.triggers` 删「多少钱」。
- `AgentChatService`：省略句无上文 → 不短路交模型；有上文 → 回填 query；diag 加 `web-intent ellipsis=… q=…`。
- `WebSearchTool.addYearIfTimeSensitive`：段数>3 / 含裸属性词（多少钱等）/ 非空格 >16 字 → 不补年份。
- `SearchRegistry.relevant`：全查询中文 2-gram + 命中 ≥min(2, grams) 个（旧版 2 字段短词是空检查；单 gram 命中不再放行）。
- 测试：WebIntentTest +2、SkillsTest +1 断言、FreshnessW1Test +1、SearchRegistryRelevanceTest +1；
  聚合 **639 绿 0 败**（core jvmTest 384 + core android 219 + composeApp 36），`:core:assembleDebug` 通，
  commonMain `import android` = 0。
- APK `~/dl/pocketorca-bot-v0.1.1-vc66-debug.apk` md5 `5daf8844ca11b3ff131be5ec3f7df5fa`，versionCode=66，未装真机。
- 真机复测：同一会话问「华为最新旗舰手机有哪些」→ 接「多少钱」：diag 应见 `web-intent ellipsis=true prev=… q=华为最新旗舰手机 多少钱`，
  应带 [n] 来源答出价格而非去算账；单独问「多少钱」（无上文）不短路、交模型。
