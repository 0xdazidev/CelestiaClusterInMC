#!/bin/bash
# 开发脚本：自带 JDK 17 路径，避免用到系统里别的 JAVA_HOME
#   ./dev.sh build                 编译打包（build/libs/）
#   ./dev.sh client                启动客户端并直接进测试世界 nailtest
#   ./dev.sh freeplay              以窗口模式进入「天钉自由游玩」
#   ./dev.sh autotest [scene|strike|video|glow|nightrise|...]  启动客户端跑自动测试（先重置测试世界），截图到 run/screenshots/
#   ./dev.sh server                启动专用服务器
set -e
cd "$(dirname "$0")"
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
# 窗口大小按"点"算，视网膜屏上实际画 2 倍像素：960×540 点 = 1920×1080 像素（以前 1600×900 点 = 3200×1800 像素，太卡，2026-11-14 改）
ARGS="--quickPlaySingleplayer nailtest --width ${NAIL_WIDTH:-960} --height ${NAIL_HEIGHT:-540}"
case "${1:-build}" in
  build)    ./gradlew --no-daemon build ;;
  client)   ./gradlew --no-daemon runClient --args="$ARGS" ;;
  freeplay)
    NAIL_AUTOTEST=false NAIL_NODH=1 NAIL_RENDERSCALE=1 NAIL_HALFRES=false NAIL_FPSLOG=true \
      ./gradlew --no-daemon --offline runClient --args="--quickPlaySingleplayer freeplay --width ${NAIL_WIDTH:-1280} --height ${NAIL_HEIGHT:-720}" ;;
  autotest)
    # 每次从干净的模板恢复测试世界，避免上一次留下的坑影响结果（模板用 tools/dev/prep_world.py 从 run/world 生成）
    if [ -d run/nailtest_template ]; then rm -rf run/saves/nailtest && cp -R run/nailtest_template run/saves/nailtest; fi
    # 测试时客户端静音（用户要求）；录像配音走 tools/dev/mux_sounds.py，不靠游戏实际放声
    if [ -f run/options.txt ]; then sed -i '' 's/^soundCategory_master:.*/soundCategory_master:0.0/' run/options.txt; fi
    # 测试窗口不抢焦点（用户在用电脑，2026-11-13 提出来）：窗口浮在最上层、放到副屏右下角由游戏自己做（DevAutoTest.placeTestWindow），
    # 这里只管一件事——游戏窗口创建时 macOS 会顺手把它激活，启动的前 90 秒里一发现游戏到了最前面，就把焦点还给启动前用户正在用的程序
    PREV=$(osascript -e 'tell application "System Events" to get unix id of first process whose frontmost is true' 2>/dev/null)
    ( for i in $(seq 1 90); do
        PID=$(pgrep -f "forge.enabledGameTestNamespaces" | head -1)
        if [ -n "$PID" ] && [ -n "$PREV" ] && [ "$PREV" != "$PID" ]; then
          FRONT=$(osascript -e 'tell application "System Events" to get unix id of first process whose frontmost is true' 2>/dev/null)
          if [ "$FRONT" = "$PID" ]; then
            osascript -e "tell application \"System Events\" to set frontmost of (first process whose unix id is $PREV) to true" >/dev/null 2>&1 && echo "[dev.sh] focus handed back"
          fi
        fi
        sleep 1
      done ) &
    # --offline：依赖都已缓存，自动测试不联网（网络不稳时构建会卡在联网检查上，2026-11-14）
    NAIL_AUTOTEST="${2:-scene}" ./gradlew --no-daemon --offline runClient --args="$ARGS" ;;
  server)   ./gradlew --no-daemon runServer ;;
  *) echo "usage: $0 build|client|freeplay|autotest [scene|strike|video]|server"; exit 1 ;;
esac
