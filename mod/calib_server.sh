#!/bin/bash
# 校准"生电机器招来天钉"的分数：在开发用的专用服务器上把机器投影一台台贴进测试世界跑一会（attention/ServerCalib），不需要画面。
#   ./calib_server.sh [all|quick|名字,名字] [日志文件]
# 每次从干净的测试世界模板复制一份 run/calibworld；跑完服务器自己关掉，日志里有 "CALIB DONE"。汇总：python3 -I tools/calib_report.py 日志
# 两组同时跑：第二组用 CALIB_WORLD=calibworld2 CALIB_PORT=25566（世界目录和端口不能重）。
# 整个脚本包在 main 里：bash 先读完再执行，跑的时候改这个文件也不会接着读到改过的半行（2026-11-19 差点读到 rm -rf "run/"）。
main() {
  cd "$(dirname "$0")" || exit 1
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
  local WHICH="${1:-all}"
  local LOG="${2:-run/calib_${WHICH//,/_}.log}"
  local WORLD="${CALIB_WORLD:-calibworld}" PORT="${CALIB_PORT:-25565}"
  case "$WORLD" in calibworld*) ;; *) echo "CALIB_WORLD 要以 calibworld 开头"; return 1 ;; esac
  if [ -d run/nailtest_template ]; then rm -rf "run/${WORLD:?}" && cp -R run/nailtest_template "run/${WORLD:?}"; fi
  NAIL_CALIB="$WHICH" ./gradlew --no-daemon --offline runServer --args="--nogui --world ${WORLD} --port ${PORT}" > "$LOG" 2>&1
  if grep -q "CALIB DONE" "$LOG"; then echo "[calib] $WHICH done: $LOG"; else echo "[calib] $WHICH 没跑完，看 $LOG"; fi
}
main "$@"
exit $?
