#!/bin/bash
# BC-3c：ChatStore golden 录制。读场景脚本 → 旧 Java 实现真跑（sqlite-jdbc + android shim）→ 钉 JSON。
# 用法：tools/golden/probe-chatstore.sh [scenario.json]
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
export TZ=${GOLDEN_TZ:-Asia/Shanghai}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
SQLITE=$(find "$HOME/.gradle/caches" -name "sqlite-jdbc-3.46.0.0.jar" | head -1)
SLF4J=$(find "$HOME/.gradle/caches" -name "slf4j-api-2.0.17.jar" | head -1)
SCEN=${1:-$HERE/scenarios/chatstore.json}
OUT=$HERE/out/chatstore.json
WORK=$HERE/build/probe-chatstore-work
CLS=$HERE/build/chatstore-classes

rm -rf "$CLS"
mkdir -p "$CLS" "$(dirname "$OUT")"

FILES=$(find "$HERE/shim" -name '*.java')
RAG="$ROOT/app/src/main/java/com/dawoer/npullm/rag/ChatStore.java \
$ROOT/app/src/main/java/com/dawoer/npullm/rag/MemoryWindows.java"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  $FILES $RAG "$HERE/rec/ProbeChatStore.java"

$JDK/java -cp "$CLS:$JSON:$SQLITE:$SLF4J" ProbeChatStore "$SCEN" "$OUT" "$WORK"
