#!/bin/bash
# BC-2f：MemoryWindows 对拍。旧类位于 rag/，只依赖 ChatStore.MAIN_CID；
# 该常量的值从真实 ChatStore.java 抽取后注入替身（不手写、不猜）。
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
CLS=$HERE/build/memwin-classes
OUT=$HERE/out
RAG=$ROOT/app/src/main/java/com/dawoer/npullm/rag
STUB=$HERE/build/stub-src

CID=$(sed -n 's/.*MAIN_CID *= *"\([^"]*\)".*/\1/p' "$RAG/ChatStore.java" | head -1)
[ -n "$CID" ] || { echo "FAIL: 抽不到 ChatStore.MAIN_CID" >&2; exit 1; }
echo "MAIN_CID=$CID (from rag/ChatStore.java)"

rm -rf "$CLS" "$STUB"
mkdir -p "$CLS" "$STUB/com/dawoer/npullm/rag" "$OUT"
sed "s/__MAIN_CID__/$CID/" "$HERE/rec/com/dawoer/npullm/rag/ChatStore.java" \
  > "$STUB/com/dawoer/npullm/rag/ChatStore.java"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  "$RAG/MemoryWindows.java" "$STUB/com/dawoer/npullm/rag/ChatStore.java" \
  "$HERE/rec/com/dawoer/npullm/rag/MemWinProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS:$JSON" \
  com.dawoer.npullm.rag.MemWinProbe "$OUT"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
cp "$OUT/memwin.json" "$RES/memwin.json"
echo "copied -> $RES/memwin.json"
