#!/bin/bash
# BC-2d：ExtractLogic 对拍（旧 Java 纯函数直编 JVM）。
# 输出 extract.json → core/src/jvmTest/resources/golden/，Kotlin 侧 ExtractGoldenTest 重放比对。
# 时区钉死 Asia/Shanghai：absolutize 走 Norm.date（系统时区）。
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
  "$MEMO/Recall.java" "$MEMO/ExtractLogic.java" \
  "$MEMO/ExtractClient.java" "$ROOT/app/src/main/java/com/dawoer/npullm/agent/CompactClient.java" \
  "$ROOT/app/src/main/java/com/dawoer/npullm/agent/CompactLogic.java" "$ROOT/app/src/main/java/com/dawoer/npullm/agent/ApiBase.java" \
  "$HERE/rec/com/dawoer/npullm/memo/ExtractProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS:$JSON" \
  com.dawoer.npullm.memo.ExtractProbe "$OUT"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
cp "$OUT/extract.json" "$RES/extract.json"
echo "copied -> $RES/extract.json"
