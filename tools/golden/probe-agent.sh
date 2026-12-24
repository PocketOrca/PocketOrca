#!/bin/bash
# BC-4a：C 端口 + D 纯函数内核对拍（ApiBase / CompactLogic / AgentLoop 静态 / HttpLlmPort 静态 / extractContent）。
# 旧 Java 真跑，不手写期望值；AgentApi 只做接口替身（Listener/SinkBridge 由 sed 从真源码抽，零行为）。
set -euo pipefail
export LC_ALL=${GOLDEN_LC_ALL:-C.UTF-8}
export TZ=${GOLDEN_TZ:-Asia/Shanghai}
ROOT=${NPULLM_ROOT:-$HOME/npu-llm-apk}
HERE=$(cd "$(dirname "$0")" && pwd)
JDK=$HOME/llama-apk/sdk/jdk21/bin
JSON=$ROOT/test-libs/org-json.jar
AG=$ROOT/app/src/main/java/com/dawoer/npullm/agent
OUT=$HERE/out
CLS=$HERE/build/agent-classes
CLS2=$HERE/build/loop-classes
STUB=$HERE/build/agent-stub

rm -rf "$CLS" "$CLS2" "$STUB"
mkdir -p "$CLS" "$CLS2" "$OUT" "$STUB/com/dawoer/npullm/agent"

# 替身 AgentApi：只抽 Listener 接口 + SinkBridge 类（AgentLoop 的编译依赖），逻辑零参与。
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
  "$AG/ApiBase.java" "$AG/CompactLogic.java" "$AG/CompactClient.java" \
  "$AG/HttpLlmPort.java" "$AG/AgentLoop.java" \
  "$STUB/com/dawoer/npullm/agent/AgentApi.java" \
  "$HERE/rec/com/dawoer/npullm/agent/AgentProbe.java"

# BC-4c：工具循环 mock 端点（LoopProbe 用旧 AgentLoop 真跑，独立输出目录）
$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS:$JSON" \
  com.dawoer.npullm.agent.AgentProbe "$OUT"

$JDK/javac --release 11 -encoding UTF-8 -nowarn -cp "$JSON" -d "$CLS2" \
  $(find "$HERE/shim" -name '*.java') \
  "$AG/AgentPorts.java" "$AG/LlmCall.java" "$AG/LlmRound.java" "$AG/AgentSession.java" \
  "$AG/ApiBase.java" "$AG/CompactLogic.java" "$AG/HttpLlmPort.java" "$AG/AgentLoop.java" \
  "$STUB/com/dawoer/npullm/agent/AgentApi.java" \
  "$HERE/rec/com/dawoer/npullm/agent/LoopProbe.java"

$JDK/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -cp "$CLS2:$JSON" \
  com.dawoer.npullm.agent.LoopProbe "$HERE/scenarios/loop.json" "$OUT"

RES="$HERE/../../core/src/jvmTest/resources/golden"
mkdir -p "$RES"
cp "$OUT/agent.json" "$RES/agent.json"
cp "$OUT/loop.json" "$RES/loop.json"
cp "$HERE/scenarios/loop.json" "$RES/loop-scenarios.json"
echo "copied -> $RES/agent.json + loop.json + loop-scenarios.json"
