#!/bin/bash
# BC-3：FactStore golden 录制。读场景脚本 → 旧 Java 实现真跑（sqlite-jdbc + android shim）→ 钉 JSON。
# 用法：tools/golden/probe-factstore.sh [scenario.json]
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
export TZ=${GOLDEN_TZ:-Asia/Shanghai}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
SQLITE=$(find "$HOME/.gradle/caches" -name "sqlite-jdbc-3.46.0.0.jar" | head -1)
SLF4J=$(find "$HOME/.gradle/caches" -name "slf4j-api-2.0.17.jar" | head -1)
SCEN=${1:-$HERE/scenarios/factstore.json}
OUT=$HERE/out/factstore.json
WORK=$HERE/build/probe-factstore-work
CLS=$HERE/build/factstore-classes

rm -rf "$CLS"
mkdir -p "$CLS" "$(dirname "$OUT")"

FILES=$(find "$HERE/shim" -name '*.java')
MEMO="$ROOT/app/src/main/java/com/dawoer/npullm/memo/FactStore.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/MemoStore.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/FactLogic.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/InjectLogic.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/MemoLogic.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/Norm.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/Recall.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/ExtractLogic.java \
$ROOT/app/src/main/java/com/dawoer/npullm/memo/RouteLogic.java"
RAG="$ROOT/app/src/main/java/com/dawoer/npullm/rag/ChatStore.java \
$ROOT/app/src/main/java/com/dawoer/npullm/rag/MemoryWindows.java"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  $FILES $MEMO $RAG "$HERE/rec/ProbeFactStore.java"

$JDK/java -cp "$CLS:$JSON:$SQLITE:$SLF4J" ProbeFactStore "$SCEN" "$OUT" "$WORK"
