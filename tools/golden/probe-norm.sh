#!/bin/bash
# BC-2：旧实现对拍探针（Norm 先跑通，后续每个平移类照此扩）。
# 输出 tools/golden/out/norm.json，并复制为 core 的测试资源。
set -euo pipefail
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
CLS=$HERE/build/classes
OUT=$HERE/out

rm -rf "$CLS"; mkdir -p "$CLS" "$OUT"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  "$ROOT/app/src/main/java/com/dawoer/npullm/memo/Norm.java" \
  "$HERE/rec/com/dawoer/npullm/memo/NormProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -cp "$CLS:$JSON" com.dawoer.npullm.memo.NormProbe "$OUT/norm.json"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
cp "$OUT/norm.json" "$RES/norm.json"
echo "copied -> $RES/norm.json"
