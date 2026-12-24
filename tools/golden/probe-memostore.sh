#!/bin/bash
# BC-3b：MemoStore golden 录制（同一份场景脚本 → 旧 Java 真跑 → 文件树 + facts 全表逐步钉死）。
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
export TZ=${GOLDEN_TZ:-Asia/Shanghai}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
SQLITE=$(find "$HOME/.gradle/caches" -name "sqlite-jdbc-3.46.0.0.jar" | head -1)
SLF4J=$(find "$HOME/.gradle/caches" -name "slf4j-api-2.0.17.jar" | head -1)
SCEN=${1:-$HERE/scenarios/memostore.json}
OUT=$HERE/out/memostore.json
WORK=$HERE/build/probe-memostore-work
CLS=$HERE/build/memostore-classes

rm -rf "$CLS"
mkdir -p "$CLS" "$(dirname "$OUT")"

FILES=$(find "$HERE/shim" -name '*.java')
MEMO=$(find "$ROOT/app/src/main/java/com/dawoer/npullm/memo" -name '*.java')
AGENT="$ROOT/app/src/main/java/com/dawoer/npullm/agent/AgentPorts.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/LlmCall.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/LlmRound.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/AgentSession.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/CompactClient.java \
$ROOT/app/src/main/java/com/dawoer/npullm/agent/CompactLogic.java"
RAG="$ROOT/app/src/main/java/com/dawoer/npullm/rag/ChatStore.java \
$ROOT/app/src/main/java/com/dawoer/npullm/rag/MemoryWindows.java"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  $FILES $MEMO $AGENT $RAG "$HERE/rec/ProbeMemoStore.java"

$JDK/java -cp "$CLS:$JSON:$SQLITE:$SLF4J" ProbeMemoStore "$SCEN" "$OUT" "$WORK"
