#!/bin/bash
# 跑一组自动测试并在 AUTOTEST DONE 后关掉客户端（免得下一组启动时上一个客户端还开着、抢同一个测试世界）
#   ./autotest_run.sh <场景> [日志文件]
# 客户端 JVM 崩了（日志里有 "A fatal error has been detected"，2026-11-15 连续碰到 C2 编译器 / Metal 驱动在进世界时崩）就关掉 C2 重跑一次；
# 启动时直接 abort（退出码 134/139）就原样重跑一次
cd "$(dirname "$0")"
MODE="${1:-scene}"; LOG="${2:-run/autotest_${MODE}.log}"
run_once() {
  if pgrep -f "forge.enabledGameTestNamespaces" >/dev/null; then echo "[autotest_run] 还有客户端在跑，先等它退出"; return 2; fi
  ./dev.sh autotest "$MODE" > "$LOG" 2>&1 &
  DEV=$!
  for i in $(seq 1 ${AUTOTEST_TIMEOUT:-900}); do   # 长场景（校准分数）用 AUTOTEST_TIMEOUT=秒 放宽
    if grep -q "AUTOTEST DONE" "$LOG" 2>/dev/null; then sleep 2; break; fi
    if grep -q "A fatal error has been detected" "$LOG" 2>/dev/null; then break; fi
    if ! kill -0 $DEV 2>/dev/null; then break; fi
    sleep 1
  done
  pkill -9 -f "forge.enabledGameTestNamespaces" 2>/dev/null
  wait $DEV 2>/dev/null
  grep -q "AUTOTEST DONE" "$LOG" && return 0
  grep -q "A fatal error has been detected" "$LOG" && return 3
  # 启动时 Metal 驱动 abort（退出码 134，2026-11-15 在超视距模组建 GLProxy 时碰到过；还没跑到我们的代码），重跑就好
  grep -qE "non-zero exit value (134|139)" "$LOG" && return 4
  return 1
}
run_once; r=$?
if [ $r -eq 3 ] && [ -z "$JAVA_TOOL_OPTIONS" ]; then
  echo "[autotest_run] 客户端 JVM 崩了，关掉 C2 编译器重跑一次"
  sleep 3
  export JAVA_TOOL_OPTIONS="-XX:TieredStopAtLevel=1"
  run_once; r=$?
elif [ $r -eq 4 ]; then
  echo "[autotest_run] 客户端启动时崩了（退出码 134/139），重跑一次"
  sleep 3
  run_once; r=$?
fi
[ $r -eq 0 ] && echo "[autotest_run] $MODE done" || echo "[autotest_run] $MODE 没跑完，看 $LOG"
[ $r -eq 2 ] && exit 1 || exit 0
