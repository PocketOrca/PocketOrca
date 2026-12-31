# PocketOrca-bot · 模块 A 施工记录（1212）

> 依据：`PocketOrca-bot-BRIEF-v0.1.0-1212.md` 模块 A。裁判顺序 ARCH > BRIEF > TASKBOOK > STATUS。

## A2 重写（1212，用户纠偏：对齐既有 UI 设计稿）

A1 的 UI 是另起炉灶，与已定稿的 `~/PocketOrca-UI`（SolidJS+TS+Vite，含 mock 服务与 `listModels` 拉取模型）不一致。A2 按该设计 1:1 重写 Compose 层，代码结构与字段名逐项对应：

| 设计稿（src/） | bot（composeApp） |
|---|---|
| `types/index.ts` | `core/Model.kt`（ChatMessage/Conversation/Settings/Role，@Serializable） |
| `services/http.ts` ChatService | `core/ChatService.kt`（interface + Sse 解析 + formatStats） |
| `services/mock.ts` | `core/ChatService.kt` 的 `MockChatService`（同签名，断网可跑） |
| `services/http.ts` 实现 | `net/KtorChatService.kt`（GET /models + POST /chat/completions SSE） |
| `services/settings.ts` | `core/Persistence.kt` + `androidMain/AndroidPersistence.kt`（SharedPreferences JSON） |
| `stores/chat.ts` + `controller.ts` | `core/ChatStore.kt`（多会话/流式/停止/重生成/标题 20 字/统计） |
| `components/TopBar` / `ConversationList` / `MessageList` / `InputBar` | `ui/ChatRoute.kt`（同一屏）+ `ui/HistoryPanel.kt` |
| `components/SettingsPanel` | `ui/SettingsPanel.kt`（右侧抽屉：base_url/key/拉取模型/模型下拉/Mock/深色） |

新增能力（A1 没有）：拉取模型列表（`GET {base}/models` → 下拉选择）、Mock 开关、多会话历史抽屉、明暗切换、复制/重新生成、统计行（chunk/首字/耗时）、会话持久化（重启保留）。文案与配色对齐设计稿（orange-600 主色、neutral-950 深色底）。

已知偏差：助手消息不渲染 Markdown（设计稿用 marked，Compose 侧无对应依赖，先纯文本）；iOS 目标仍缺。

## A3 视觉层（1212，build 4）

用户要求三项，全部落地：
1. **全局动效**：极光背景双光斑 22s 缓漂移（`rememberInfiniteTransition`）、流式光标 650ms 呼吸、消息入场/重排 `Modifier.animateItem()`、两个抽屉 `slideInHorizontally+fadeIn` 进出。
2. **毛玻璃**：`ui/Glass.kt` 提供 `AuroraBackground`（blur 90/110dp 光斑）与 `Modifier.glassSurface`（surface 62-68% 半透明 + 白色 5% 高光层 + 1dp 描边）。顶栏改为浮动玻璃胶囊，输入区/设置/历史面板全部玻璃化；设置里可关（`Settings.glass`，关掉退回实心 surface + 无极光）。
3. **多色主题**：`AccentPalette` 六套（orange/blue/violet/emerald/rose/cyan），由 seed 推导完整深浅色板（背景掺 5-7% 主题色）；设置页色板圆点可切，持久化 `Settings.accent`。

代价/边界：`Modifier.blur` 仅 Android 12+ 生效（API 29-30 降级为无模糊光斑，功能不受影响）；无真·背景实时采样模糊（Compose 无 backdrop-filter），玻璃观感=半透明+高光+描边+慢动极光。

## 范围（BRIEF 原文要点）
- Compose Multiplatform 三屏骨架：对话 / 设置（隐藏）/ 记忆（隐藏）。
- 纯文字输入；不做语音、不申请麦克风权限。
- 流式输出。
- 单入口连续流：会话对用户不可见，无会话列表。

## 已实现
- 工程：KMP + Compose MP 1.9.1 / Kotlin 2.2.20 / AGP 8.11.1 / Gradle 8.14.3，`compileSdk 36`、`minSdk 29`、包名 `com.pocketorca.bot`。
- 依赖源：阿里云 maven 镜像（google/public/gradle-plugin），Gradle 发行版腾讯镜像（本机 dl.google.com 不可达）。
- 三屏：
  - 对话：消息列表 + 流式气泡（▌光标）+ 停止按钮 + 空态引导；自动滚底。
  - 设置（长按顶栏标题进入，单入口）：base_url / api key / model / 保存；记忆入口。
  - 记忆：三层记忆说明占位（注入/召回/读写随 BC 交付）。
- 流式引擎抽象 `ChatEngine`：
  - `DemoEngine`：未配置模型时使用，输出显式标注「演示模式」，不冒充模型回答。
  - `HttpChatEngine`（androidMain，Ktor + OkHttp）：OpenAI 兼容 `/chat/completions` SSE，`Sse` 解析为 pure 函数（jvm 可测）。
- 配置持久化：`AndroidConfigStore`（SharedPreferences，本机）。
- 单元测试（commonTest）：SSE 行解析 / delta 抽取 / URL 归一。

## 与 BRIEF 的偏差（如实）
1. **iOS 目标未加入 Gradle**：Linux 无 Xcode，`xcodebuild` 不可执行；KMP `iosArm64` 目标在 Linux 无法编译链接。iOS「可编译」验收移到有 macOS 的环节，暂以纯 commonMain 代码保证可平移。
2. **A 阶段自带最小 HTTP 传输**：BRIEF 的 B 模块才做远程 API；但 A 验收要求「发出首条并收到流式响应」，故 A 内置最小 SSE 客户端（约 90 行）+ 演示引擎兜底。B 阶段在其上叠 agent loop / 5 工具，传输实现不视为最终形态。
3. **设置页可发现性**：按「隐藏设置」要求，入口为长按顶栏标题；不设可见齿轮（避免第二入口）。冷启动空态有一行文字提示，属引导非入口。
4. **api key 明文存 SharedPreferences**：BC/上架前加固（KeyStore 或加密）再收口，当前与种子内测定位一致，不对外分发。

## 验收对照
| BRIEF A 验收 | 状态 |
|---|---|
| 真机冷启 3 秒内可输入界面 | 待真机 |
| 发出首条并收到流式响应 | 待真机（演示引擎可先验链路） |
| 流式无卡顿 | 待真机 |
| 纯文字可用、无语音代码/权限 | 已满足（manifest 仅 INTERNET） |
| 生产壳必须 Compose MP，禁 webview | 已满足 |

## 构建
```bash
cd ~/PocketOrca-bot
export JAVA_HOME=~/llama-apk/sdk/jdk21
./gradlew :composeApp:assembleDebug          # 产物 composeApp/build/outputs/apk/debug/
./gradlew :composeApp:testDebugUnitTest      # commonTest
```
SDK 根：`~/android-sdk`（platforms/android-36 → ~/llama-apk/sdk/android-36；build-tools/34.0.0 → ~/llama-apk/sdk/bt34/android-14；JDK21）。

## A4（build 5，1212 追加）

**新增设置项**（`Settings` 三字段，随 SharedPreferences 持久化）：
- `fontSize: Int`（13/15/17/20）——消息正文字号，用户气泡与助手正文同用。
- `fontColor: String`（default/accent/soft/contrast）——助手正文颜色；`contrast`=深色纯白/浅色近黑；用户气泡保持 onPrimary 不改。
- `bgStyle: String`（solid/effect/aurora）——背景风格，默认 `effect`。

**背景实现**（`ui/Glass.kt`）：`ThemeBackground(style)` 分发。
- `effect`（默认）：纯色底（主题推导 background）+ 主题主色/次色双呼吸光晕（Canvas radialGradient）+ 18 颗上浮粒子（确定性伪随机、36s 循环）；全部取色自主题色板，切换主题即换色。
- `solid`：纯色底。
- `aurora`：保留 A3 极光光斑。

**滚动跟随修复**（`ui/ChatRoute.kt`，修「生成中光标不跟踪、无法上下拖动」）：
- 旧实现 `LaunchedEffect(messages.size, len) { animateScrollToItem(lastIndex) }` 每个 token 都强制滚到底 → 用户上拖被瞬间拽回。
- 新实现：`autoFollow = derivedStateOf { 末项可见且已贴底(+24px) }`。仅当 autoFollow 时才跟随：新消息 → `scrollToItem(lastIndex)`；同一消息增长 → `scrollBy(底部溢出量)`，不再动画抢手势。用户上拖后 autoFollow=false，跟随即暂停；拖回底部自动恢复；非贴底时右下角显示「↓」回底按钮。
- `withFrameNanos {}` 等一帧再读 `layoutInfo`，避免拿到旧高度。

**验收**：13 条 jvmTest 全绿；versionCode=5；`aapt2` 核 versionCode=5，dex 核新文案（纯色+特效/回到底部/文字大小）在位。产物 `~/dl/pocketorca-bot-v0.1.0-b5-custom.apk`（md5 dbe477006555ea5e4f35b01a6825a33e）。真机观感待用户验收。

## A5（build 6，1212 追加）

**流式滚动根治：消息列表改 `reverseLayout = true`**
- build5 的「逐帧补滚动」失败原因：`withFrameNanos` 在下一帧**测量之前**恢复，读到的是旧 `layoutInfo`，overshoot 恒为 0 → 从不滚动。
- 改为反向列表：index 0 固定在底部，流式增长由布局天然锚定底部，不需要任何滚动补丁；用户上拖即离开 index 0（`atBottom = firstVisibleItemIndex==0 && offset<24px`），新内容不拽回画面；「↓」按钮 `animateScrollToItem(0)` 直达最底（旧实现滚到最后一条的顶部，所以看起来"到第一行"）。
- 消息渲染用 `messages.asReversed()`，`regen/copy` 的原始下标 = `messages.lastIndex - i`；`LaunchedEffect(currentId, size)` 在发送/重生成/切会话时回底。

**主题色 6 → 20 套**：橙/琥珀/金/黄/青柠/绿/青绿/青/天蓝/蓝/靛/紫/罗兰/品红/粉/玫/红/珊瑚/酒红/石墨，设置页改用 `FlowRow` 自动换行（6 列→3 行），色板仍由 seed 推导深浅方案。

**删除**：输入区下方「Enter 发送 · Shift+Enter 换行 / 生成中…」提示（web 桌面口径，手机无意义）。

**产物**：`~/dl/pocketorca-bot-v0.1.0-b6-custom.apk`（md5 89078712ab86b4b3143f7366e04a31b7，versionCode 6）。

## A6（build 7，1212 追加）：助手消息 Markdown 渲染

**实现**：`ui/ChatRoute.kt` 新增私有 `MarkdownBody(text, fontSp, textColor)`，助手消息（非流式占位"…")走它，用户气泡保持纯文本。
- 依赖：`com.mikepenz:multiplatform-markdown-renderer:0.40.2` + `-m3:0.40.2`（commonMain）。
- **版本锁定原因（更正，1212 复测）**：0.42.0 及以上的 aar-metadata 要求 `minCompileSdk=37`；dl.google.com 现在可达（HTTP 200），platform 37.2 包能下（已实测 65MB 落盘），但 **AGP 8.11.1 的 SDK 管理器不认手工安装的 android-37 平台**，报 `Failed to find target with hash string 'android-37'`（补 Pkg.Desc/Platform.Version/Layoutlib/package.xml 均无效，需升 AGP 9.1 + Gradle 9）。升级整条工具链对 KMP 2.2.20 + Compose 1.9.1 有连带风险，收益仅是 0.46 的 alertTitle 等小改进 → 维持 0.40.2（`minCompileSdk=36`，当前工具链最新可用）。0.40.2 的 `markdownTypography()` 无 `alertTitle` 参数。
- 样式：`markdownColor(text = textColor)` 跟随「文字颜色」设置；`markdownTypography` 的 text/paragraph/ordered/bullet/list/quote/table 全部映射为 `fontSize=fontSp` 的正文，标题 h1–h6 压成 fontSp+6/+4/+2/+1/0 的聊天紧凑级，行内代码/代码块用 Monospace `fontSp-1`。
- 已知限制：**图片节点不显示**（渲染器图片支持要 coil3 模块）；流式中途若 Markdown 未闭合，会按当前解析结果显示，结束后自动修正。
- 验收：13 条 jvmTest 全绿；versionCode=7；APK 内 `mikepenz` 类在位；dex 文案核验。产物 `~/dl/pocketorca-bot-v0.1.0-b7-md.apk`（md5 991e6106315ec4e43b9af19f5c61fc2a），gofile https://gofile.io/d/RM2lnbCb 。真机观感待用户验收。
