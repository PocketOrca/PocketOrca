#!/bin/bash
# BC-4b：假服务端回放（旧 HttpLlmPort 侧录制）。
# 场景脚本 tools/golden/scenarios/llmport.json 由两侧共用；Kotlin 侧（KtorLlmPort）逐字段对拍。
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
export TZ=${GOLDEN_TZ:-Asia/Shanghai}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
AG=$ROOT/app/src/main/java/com/dawoer/npullm/agent
OUT=$HERE/out
CLS=$HERE/build/llmport-classes
STUB=$HERE/build/llmport-stub

rm -rf "$CLS" "$STUB"
mkdir -p "$CLS" "$OUT" "$STUB/com/dawoer/npullm/agent"

{
  echo "package com.dawoer.npullm.agent;"
  echo "public interface AgentApi {"
  sed -n '/    public interface Listener {/,/^    }/p' "$AG/AgentApi.java"
  sed -n '/    public static final class SinkBridge/,/^    }/p' "$AG/AgentApi.java"
  echo "}"
} > "$STUB/com/dawoer/npullm/agent/AgentApi.java"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS" \
  $(find "$HERE/shim" -name '*.java') \
  "$AG/AgentPorts.java" "$AG/LlmCall.java" "$AG/LlmRound.java" "$AG/AgentSession.java" \
  "$AG/HttpLlmPort.java" \
  "$STUB/com/dawoer/npullm/agent/AgentApi.java" \
  "$HERE/rec/com/dawoer/npullm/agent/ScenarioProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS:$JSON" \
  com.dawoer.npullm.agent.ScenarioProbe "$HERE/scenarios/llmport.json" "$OUT"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
cp "$OUT/llmport.json" "$RES/llmport.json"
cp "$HERE/scenarios/llmport.json" "$RES/llmport-scenarios.json"
echo "copied -> $RES/llmport.json + llmport-scenarios.json"
