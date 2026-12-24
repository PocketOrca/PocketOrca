#!/bin/bash
# BC-2b：A 组纯逻辑对拍（Norm/FactLogic/MemoLogic/InjectLogic）。
# 用旧 Java 源码直接编成 JVM（这四个类零 android 依赖），逐条落 JSON；
# Kotlin 侧 GoldenTest 重放比对。时区钉死 Asia/Shanghai，否则 mmdd/[今天] 不稳定。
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
  "$MEMO/Recall.java" \
  "$HERE/rec/com/dawoer/npullm/memo/LogicProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS:$JSON" \
  com.dawoer.npullm.memo.LogicProbe "$OUT"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
for f in inject.json memologic.json factlogic.json recall.json; do
  cp "$OUT/$f" "$RES/$f"
  echo "copied -> $RES/$f"
done

# 端到端 5 例（InjectLogic+MemoLogic 重放 = 旧端口块字节）也复制进测试资源
E2E="$RES/e2e"
mkdir -p "$E2E"
for f in hit_resident.json no_hit.json inject_off.json facts_off.json empty_setting.json; do
  cp "$OUT/$f" "$E2E/$f"
done
echo "copied -> $E2E/*.json"
