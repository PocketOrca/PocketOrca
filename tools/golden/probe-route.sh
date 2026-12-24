#!/bin/bash
# BC-2e：RouteLogic 对拍（旧 Java 直编 JVM）。输出 route.json。
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
CLS=$HERE/build/logic-classes
OUT=$HERE/out
MEMO=$ROOT/app/src/main/java/com/dawoer/npullm/memo

rm -rf "$CLS"
mkdir -p "$CLS" "$OUT"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  "$MEMO/Norm.java" "$MEMO/FactLogic.java" "$MEMO/MemoLogic.java" "$MEMO/InjectLogic.java" \
  "$MEMO/Recall.java" "$MEMO/ExtractLogic.java" "$MEMO/RouteLogic.java" \
  "$HERE/rec/com/dawoer/npullm/memo/RouteProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS:$JSON" \
  com.dawoer.npullm.memo.RouteProbe "$OUT"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
cp "$OUT/route.json" "$RES/route.json"
echo "copied -> $RES/route.json"
