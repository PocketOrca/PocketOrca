# 模块 E · web_search 实现与验收（1213，vc34）

规格：`PocketOrca-bot-WEBLOOKUP-SPEC-v2.1-1213.md`（对账定稿）。
对账评审：`PocketOrca-bot-WEBLOOKUP-V2-REVIEW-1213.md`；最终方案：`PocketOrca-bot-E-FINALPLAN-1213.md`。

## 交付物

| 文件 | 内容 |
|---|---|
| `core/.../web/Model.kt` | staging 平移；错误码补 `SEARCH_BLOCKED`/`SEARCH_PARSE_FAILED`；`MAX_QUERY 200`、`MAX_HTML 500K`、`EXCERPT 450`；`WebLookupResult.filtered` |
| `core/.../web/HtmlText.kt` | 实体解码（命名/十进制/十六进制，`&#0183;`=·）、剥标签、空白压缩、urlEncode |
| `core/.../web/engines/BingEngine.kt` | 请求构造 + 精确 `b_algo` 块解析（深度配平）、标题/URL/摘要、b_ad/ck 过滤、URL 去重、7 码分类 |
| `core/.../web/engines/WikiEngine.kt` | MediaWiki list=search JSON → SearchHit |
| `core/.../web/engines/FallbackSearch.kt` | 仅 EMPTY/PARSE_FAILED/BLOCKED 时换 Wiki；网络失败不换源 |
| `core/.../web/KtorPageFetcher.kt` | Ktor GET → WebPageExtractor；非 2xx/SSRF/异常 → body=null |
| `core/.../web/WebSafety.kt` | 成人/赌博/盗版域名黑名单 20 条（子域匹配） |
| `core/.../web/WebSearchTool.kt` | ToolSpec：query 归一 + 人话错误文案；工具名 `web_search` |
| `core/.../tools/ToolRegistry.kt` | `disabled` 集合（copy-on-write）、`setDisabled`、`isEnabled`；toolsJson 过滤 + call 拒绝 |
| `composeApp/.../AgentChatService.kt` | 注册 web 工具（Bing+Wiki+KtorPageFetcher）；每轮按设置 `setDisabled`；`hasWeb=isEnabled`；diag 对 web args 截 60 字 |
| `composeApp/.../core/Model.kt` | `Settings.webSearch=true` |
| `composeApp/.../ui/SettingsPanel.kt` | 「联网搜索（查询词会发给 Bing）」开关 |
| `composeApp/.../ui/LinkifiedText.kt` | 助手完成态正文 http(s) 可点（LinkAnnotation → Chrome） |
| `core/.../skills/Skills.kt` | web_lookup 技能：要求末尾附「来源：<链接>」 |
| 测试 | `BingEngineTest`（真实 fixture 2 份 + 合成异常页）、`WebSearchToolTest`、`BingEngineLiveTest`（`POCKETORCA_LIVE=1` 才跑）、staging `WebLookupToolTest` |

## 验收（1213 实测）

- **测试**：core jvmTest **213** + app **18** = **231，0 失败**；golden 套内全绿；DDL md5 测试绿。
- **门禁**：`commonMain` 无 `import android.*`（`developer.android.com` 只是权威域名常量；门禁口径改为 import 级，已在规格 §9 写明）；无新增第三方解析依赖（只用 Ktor）。
- **VM 真网**：Bing 10 条 / Wiki 5 条 / 工具端到端 3 条素材、failedFetches=3、块 1258 字。
- **S25 真机（adb + ADBKeyboard）**：
  - 新会话「查一下重庆火锅推荐」→ 模型调用 `web_search`（1 次），工具块 1258 字，20.6s 出答案；改进技能文案后带「来源：https://…」。
  - 「查一下成都美食推荐」→ 9.0s，答案带来源链接。
  - 点「来源」链接 → `com.android.chrome` 前台（验收「链接可打开」）。
  - 设置关「联网搜索」→ `skill matched=web_lookup web=false`、tools 不含 web_search、回答「查不到实时天气，我目前无法联网」；重开恢复 true。
- **APK**：`~/dl/pocketorca-bot-v0.1.0-vc34-debug.apk` md5 `df690a4d24b4ce15713f2c8dd4353529`，已装 S25（versionCode 34）。

## 偏差（相对 v2 规格，均已进 v2.1）

1. 工具名 `web_search`（v2 通篇写 web_lookup；web_lookup 仅保留为技能 id）。
2. 接口用 staging 现成 `WebSearchPort.search(query, limit): List<SearchHit>`，不新建 `SearchPort(Query)`；`SearchHit` 保持三字段。
3. 错误码 **7**（保留 `TIMEOUT`），不是 6。
4. `WebScorer` 相关性文本 `text ?: snippet`（否则摘要兜底在标题不匹配时必死）。
5. `EXCERPT_CHARS 450`（700×3=2100 > 1500 预算，数学上不可能 top3）。
6. 归一去掉「长度>20 才剥提问词」；黑名单扩充；`MAX_QUERY 200`。
7. 开关用 `ToolRegistry.disabled` 运行时过滤（原 registry 是构造期 specs，无需重建）。
8. `diag` 对 web_search args 截 60 字（原 200；v2 写 40，取中便于排障）。
9. 自定义搜索地址逃生门 v0.1.0 **不做**（推 v0.1.x；省约 90 行 + 申报复杂度）。
10. Wiki 兜底不再判断「百科特征」——Bing 空/解析失败/验证码即换源，纯 JSON 便宜。
11. 助手链接可点：新增 LinkifiedText（v2 未写；验收要求「能打开链接」）。
12. 域名黑名单 20 条已实现（v2 只写了要求）。

## 挂账（v0.1.x）

- `adlt=strict` 未验证有效，儿童安全实际靠域名黑名单。
- 20 条实体查询对拍报告（人工，依赖 8T SearXNG :8080；VM 已可达）。
- `bing.com/ck/` 跳转链目前直接丢块；改版后需 `u=a1` base64 解码。
- 自定义搜索地址（SearXNG JSON 适配 + 设置项 + 申报）。
- 抓页成功率约 54% 未复测；摘要占位符与正文比例需在 20 条报告中统计。
- 搜索无独立重试/限速；当前每次请求一次搜索。

## vc36 · 抽原文（1213）

动机：真机「科技新闻」答「两个搜索源都没有给出实质内容」——不是模型编，是链路上只结了摘要。
VM 摸底（Bing 前 5 × 5 组查询、桌面 UA、原抽取规则）：2xx 16/25（64%），抽到 ≥300 字 **8/25（32%）**，
且**即使抽成功也只喂 450 字/源、总块 1500 字**——模型看到的仍是摘要。

四处改动：

| 改动 | 位置 | 数值/规则 |
|---|---|---|
| 预算放开 | `Model.kt` | `EXCERPT_CHARS 450→1800`、新增 `SNIPPET_CHARS 450`、`BLOCK_BUDGET 1500→6000`、`FETCH_TIMEOUT 6s→8s` |
| 正文优先占位 | `WebLookupTool` | 正文条目先占 KEEP，摘要只在正文不足时补位（原来纯按分数，高分摘要挤掉能抽到正文的条目） |
| 频道页门禁 + 一跳 | `ArticleGate.kt`、`ChannelLinks.kt`、`WebLookupTool` | 明确是频道/首页（`/`、`/channel`、`/category`、`/search`、以 `/` 结尾且无日期）**不抓**；若一条正文都没抽到，抓前 2 个频道页 HTML、各抽链接、合计最多 3 条文章再抓（`EXPAND_CHANNELS=2`/`EXPAND_LINKS=3`/`EXPAND_TIMEOUT=9s`）。未知 URL 形态一律当文章抓 |
| 403 换 UA | `KtorPageFetcher` | 桌面 UA 遇 403/406 → 移动 UA 重试一次；`fetchHtml()` 为新增端口方法（默认 null，替身无需实现） |

实测（VM 真网，同 5 组查询，改版后）：

| 查询 | 正文条数 | 素材块 |
|---|---|---|
| 重庆 火锅 推荐 | 3 | 4150 字（原 ~1350） |
| iPhone 17 评测 | 2 | 4079 |
| 海康威视 2026 财报 | 1 | 2325 |
| 宁德时代 麒麟电池 | 1 | 2171 |
| 科技新闻 | 3（一跳得手） | 3691（原 463、0 正文） |

S25 真机（vc36）：新对话「科技新闻」→ 模型调 `web_search({"query":"科技新闻 2026-12-13"})` →
cctv 频道页一跳进文章页，答出「青海新能源发电量突破 4000 亿千瓦时」+ 原文日期 12 月 13 日 + 来源链接，
总 12.3s（原答「没查到实质内容」）。

测试：core jvmTest **223，0 失败**（新增 `channelPagesAreSkippedButKeptAsSnippet`、
`bodyExcerptGets1800AndSnippetStays450`、`articleGateClassifiesRealSerpUrls`、
`channelLinksExtractOnlyArticleishSameHost`、`channelOnlySerpHopsOneLevelToArticle`）。
`BingEngineLiveTest` 内新增 `PROBE` 段（`POCKETORCA_LIVE=1` 才跑），一次跑 5 组查询并打印正文条数/块字数/耗时。

APK：`~/dl/pocketorca-bot-v0.1.0-vc36-debug.apk`，md5 `4000294d9c5315e9de1ba168de7a73aa`，已装 S25（versionCode 36）。

## vc36 挂账

- 36kr / 头条等 **JS 渲染站**静态 HTML 无文章链接 → 一跳抽不到，仍退摘要（不进 WebView，成本不容）。
- 模型侧 4B 在**同一会话**里会把上一轮 query 复读进 `web_search`（实测：问「科技新闻」工具参数是上一轮的「成都 美食 推荐」）——新对话正常；属模型行为，非工具缺陷，后续可在工具层加「与上轮同参」提示或走 skills 约束。
- 一跳只取同一息源前 2 个频道页，跨站聚合未做。
