# 真机测试第二轮（1219 下午，vc61 → vc62）

- 设备：S25 (SM-S931U) USB adb，vc61（0.1.1），本地模型 Qwen3.5-4B-MTP-Q4_K_M @127.0.0.1:8080
- 方法：adb + uiautomator dump 驱动（ADBKeyboard base64 输入），每项新开对话；取证 = files/diag.log + databases/bot.db 拉回本地查
- 目标：vc61 五修后的回归 + 上一轮未真机验证的交互层（引用/重新发送/角标/划选）+ 边界鲁棒性

## 一、通过项（vc61 真机实测）

| # | 项 | 实测 |
|---|---|---|
| 1 | 时间短路 | 「现在几点？今天星期几」→ time-block 0.1s，答对（12:24:39 星期六）；注入 web_lookup 技能仍为已知噪音（不影响答案） |
| 2 | 便签倒装写入 | 「帮我把下午三点取快递记到便签」→ `note-intent content=下午三点取快递`，0.1s，便签.md 落盘 |
| 3 | 便签读向短路 | 「便签里记了什么？」→ `note-read`，0.8s 列 便签.md 真实条目（非 [备忘] 事实） |
| 4 | 计算前置 | 「帮我算一下 125*8」→ `calc-intent 125*8 = 1000`，1.9s；无「已记到便签」噪音（vc60 已修） |
| 5 | 记住短路 + 召回 | 「帮我记住：我每天早上六点跑步」0.1s；新会话「我每天早上几点跑步？」→ 答对 1.3s、零工具 |
| 6 | 联网（TIME 竞速）| 「查一下今天广州天气」→ race=on → sources=3 → 带 [1][2] 与来源链接，11.4s；点 [n] 弹出来源卡片（标题/日期/URL）正常 |
| 7 | 日期算术 | 「下周五去上海出差，还有几天？」→ date-block 下周五=12-25 还有6天 → 答「还有 6 天。」1.8s |
| 8 | 写文章自动落盘 | 「写一篇关于杭州秋天的短文」→ skill write_article → auto-save → 产物+回执 |
| 9 | 产物列表短路 | 「我保存过哪些文章」→ `artifact-list` 0.2s 全量 |
| 10 | 读旧文（不存在时）| 「把《冬之韵》念给我听」→ read_artifact(id=7) 失败 → list_artifacts → 如实答没有该文章（不编） |
| 11 | 引用整段对话 | 点「引用」→ 输入区引用条 → 发送 → 用户气泡带引用块 + 正文，模型收到【引用消息】块 |
| 12 | 重新发送 | 点用户气泡「重新发送」→ 截断其后轮次重跑，结果 1.8s 重出 |
| 13 | 停止流式 | 「写一篇八百字关于春天的散文」流式中点停止 → `done {"aborted":true}`、UI「· 已停止」、残句落库不崩 |
| 14 | 空发送 | 空输入点发送无反应（不产生空消息） |
| 15 | Emoji | 「😀😀😀」→ 正常口语回复 1.5s |
| 16 | 长输入(~110字) | 输入完整展示、无截断、正常往返 |
| 17 | 设置页/记忆页 | 设置→高级选项→记忆可进；三开关 + S0 提示词 + 返回/刷新都在 |

## 二、发现并修复的问题（vc62）

### F1【真 bug·必修】引用角标渲染成 `[1]1]`（CitationText 消耗长度算错）
- 真机实锤：联网回答正文 UI 显示「…维持不变 [1]1]」「[2]2]」「[3]3]」（DB 文本是干净的 `[1]`，纯渲染 bug）。
- 根因：`CitationText.kt` 旧实现 `consumed = payload.length - 4`（payload="ref:"+数字），`[n]` 完整匹配长度应为 数字+2 → 少算 2 个括号，下标只推进 1 位，剩余 `1]` 被当普通文本再拼一次。
- 修：抽出纯函数 `scanCiteMarks(text)` 返回 `CiteMark(start,end,refNo,url)`，按 end 推进；新增 `CiteScanTest` 3 条（含「按扫描结果重放必须还原原文，无残留」）。
- 真机验证（vc62）：回答显示 `[1]。`，无重复后缀；点角标仍弹来源卡片。

### F2【设计回退】「翻译」被 write_article 技能劫持 + 自动落盘垃圾产物
- 真机实锤：`请把这句话翻译成英文：我每天早上六点去公园跑步。` → `skill matched=write_article` → 4B 回「I don't have access to save artifacts or translate text directly…」→ `auto-save artifact title=I don't have access to s（artifact:10）`，还写了一条 (I don't have access to s, 产物) 常住事实。
- 改：①`Skills` write_article 触发词去「翻译」，技能正文去译文条款（翻译是聊天任务，直接译文即可）；②`AgentChatService` 自动落盘加拒答/道歉护栏（body 前 200 字含 "i don't have access"/"i can't"/"无法保存"/"抱歉"… → `auto-save skip: refusal`）；③`articleTitle` 首行是长句时取第一个逗号前的短题（「杭州的秋天，仿佛…」→「杭州的秋天」）。
- 测试：`SkillsTest`/`MemoryM4Test` 改期望（翻译不再命中 write_article）。
- 真机验证（vc62）：同句 → 直接译文「I run in the park every morning at six o'clock.」2.5s，零技能、零产物；写文章仍自动落盘，标题 `杭州的秋天`（artifact:11）。

### F3【误触发】翻译/写作句里的时效词触发联网检索，素材把任务带跑
- 真机实锤：`请把下面这段话逐句翻译成英文：今天天气很好，我去公园散步，…` → `web: research intent=TIME race=on` → 注入 3802 字搜索素材 → 模型把原文照抄并标 [1]，译文没了。
- 改：`WebIntent` 加 `WRITE_CUES`（翻译/写一篇/写篇/帮我写/撰写/作文/润色/改写）与 `writeLike()`；`hit = explicit || (timely && !writeLike)`——显式搜索动词仍最优先；写文章任务本身由 write_article 技能走工具检索。
- 测试：`WebIntentTest` +1（4 个写作/翻译样例不触发 + 显式动词仍触发）。
- 真机验证（vc62）：同句 → 不再有 research 行，正常给出译文（3.9s）；`美联储最新利率` 仍 race=on。

## 三、已知未修（记录，未改）

- `skill matched=web_lookup` 仍会注入含「天气/新闻」的翻译句（技能只多占注入预算，模型这次没照做）；属技能触发词粒度问题，未动。
- 英文提问（`What is the latest Fed rate decision?`）不触发联网短路（WebIntent 只认中文动词/时效词），模型从记忆块里张冠李戴了另一会话的诺贝尔奖（recent-block 跨会话噪声，旧账）。
- 产物 1–6 的旧垃圾标题（西湖的晨昏/好的，已经…/题目：秋之韵）与存量 6 条旧垃圾事实仍在（待用户拍板）。
- 停止请求在工具执行中要等该工具跑完（4s）才中断。

## 四、设备测试数据清理

- 本轮写入：fact note「我每天早上六点跑步」、便签「下午三点取快递」、artifact 9/10/11（含 3 条 (产物) 事实）。
- 已清：artifact 9/10/11 行与 md 文件、对应 4 条 facts 软删、记忆.md/便签.md 同步删行（app 强制停止后离线改 DB 再推回，integrity_check ok）。

## 五、门禁

- core jvmTest 381 + core android 217 + composeApp 36 = **634 绿 0 败**（vc61 为 380/216/33）
- APK `~/dl/pocketorca-bot-v0.1.1-vc62-debug.apk` md5 `f0e5ba7a0df3f9f66d96a325f71e4760`，versionCode=62，已装 S25 并验证 F1/F2/F3
