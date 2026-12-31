#!/bin/bash
# BC-1 golden 录制：旧 Java 源码（只读）+ android shim + org-json，JVM 上跑真实注入链。
# 用法：tools/golden/record.sh [nowMs]
set -euo pipefail
# 必须钉 UTF-8 locale：LC_ALL=C 时 JVM 的 sun.jnu.encoding=ASCII，中文文件名（设定.md/记忆.md…）
# 会被映射成同一个 "??.md"，五个记忆文件互相覆盖 → golden 块内容语义错误（BC-2b 实测）。
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
export TZ=${GOLDEN_TZ:-Asia/Shanghai}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
SQLITE=$(find "$HOME/.gradle/caches" -name "sqlite-jdbc-3.46.0.0.jar" | head -1)
SLF4J=$(find "$HOME/.gradle/caches" -name "slf4j-api-2.0.17.jar" | head -1)
NOW=${1:-$(date -d '2026-12-12 09:00:00' +%s%3N)}
OUT=$HERE/out
CLS=$HERE/build/classes

rm -rf "$CLS"
mkdir -p "$CLS" "$OUT"

FILES=$(find "$HERE/shim" -name '*.java')
MEMO=$(find "$ROOT/app/src/main/java/com/dawoer/npullm/memo" -name '*.java')
# 只取注入链真正用到的 agent 文件（端口 + 承载类型）；AgentLoop/HttpLlmPort/Mcp 不在链上
AGENT="$ROOT/app/src/main/java/com/dawoer/npullm/agent/AgentPorts.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/LlmCall.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/LlmRound.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/AgentSession.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/CompactClient.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/CompactLogic.java"
RAG="$ROOT/app/src/main/java/com/dawoer/npullm/rag/ChatStore.java $ROOT/app/src/main/java/com/dawoer/npullm/rag/MemoryWindows.java"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  $FILES $MEMO $AGENT $RAG "$HERE/rec/GoldenRecorder.java"

$JDK/java -cp "$CLS:$JSON:$SQLITE:$SLF4J" GoldenRecorder "$OUT" "$NOW"
