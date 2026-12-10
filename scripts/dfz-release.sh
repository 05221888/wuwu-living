#!/bin/bash
# 大肥猪一键发布：检查补丁在位 → 构建签名 → 校验分发副本一致 → 输出结果
#
# 用法：
#   ./scripts/dfz-release.sh            # 构建 + 同步 + 校验
#   ./scripts/dfz-release.sh --install  # 再覆盖安装到手机并复查调试口
#
# 退出码：0 全部通过；非 0 表示某一项校验失败（脚本会指明是哪一项）。
set -euo pipefail
cd "$(dirname "$0")/.."

INSTALL=0
[ "${1:-}" = "--install" ] && INSTALL=1
BT="${ANDROID_SDK_ROOT:-$HOME/Android}/build-tools/35.0.0"

echo "› 1/4 检查补丁是否在位"
fail=0
check() { if grep -q "$2" "$1"; then echo "  ✓ $3"; else echo "  ✗ $3（缺：$2）"; fail=1; fi; }
check android/java/com/wuwu/dafeizhu/RoomWebActivity.java "navAway" "导航白名单"
check android/java/com/wuwu/dafeizhu/RoomWebActivity.java "takeIntentCfg" "Intent 配置只收 JSON"
check android/java/com/wuwu/dafeizhu/WebBridge.java "targetAllowed" "本机桥目标校验"
check android/java/com/wuwu/dafeizhu/WebBridge.java "MAX_BODY_BYTES" "响应体上限"
check android/java/com/wuwu/dafeizhu/PhoneServer.java "MAX_BODY" "本机桥请求体上限"
check android/AndroidManifest.xml 'dfz.webviewDebug' "WebView 调试开关"
[ "$fail" = 0 ] || { echo "补丁不完整，先跑：python3 scripts/apply-dafeizhu-patches.py --src android --root . --apply"; exit 2; }

echo "› 2/4 构建 + 签名 + 同步分发副本"
( cd android && ./build.sh )

echo "› 3/4 校验分发副本与构建产物一致"
DIST="android/dist/大肥猪.apk"
PUB="public/dafeizhu.apk"
A=$(shasum -a 256 "$DIST" | awk '{print $1}')
B=$(shasum -a 256 "$PUB" 2>/dev/null | awk '{print $1}')
if [ "$A" = "$B" ]; then echo "  ✓ 一致 $A"; else echo "  ✗ 不一致 dist=$A pub=$B"; exit 3; fi
"$BT/apksigner" verify --print-certs "$DIST" | head -2

if [ "$INSTALL" = 1 ]; then
  echo "› 4/4 覆盖安装并复查"
  adb install -r "$DIST" | tail -1
  adb shell am force-stop com.wuwu.dafeizhu
  adb logcat -c
  adb shell am start -n com.wuwu.dafeizhu/.RoomWebActivity --es room home >/dev/null
  sleep 6
  # 必须按本应用 pid 计数：设备上别的 App/浏览器也有 webview_devtools_remote_<pid>，
  # 按名字全局 grep 会把它们算进来，得出「调试口还开着」的假失败（踩过一次）。
  PID=$(adb shell pidof com.wuwu.dafeizhu | tr -d '\r')
  if [ -z "$PID" ]; then
    N=0
  else
    N=$(adb shell cat /proc/net/unix | grep -c "webview_devtools_remote_${PID}" || true)
  fi
  echo "  WebView 调试口实例数：$N（本应用 pid=${PID:-none}，期望 0）"
  B64=$(printf '%s' '(()=>{console.log("CFG_PROBE_HIT");return {}})()' | base64 | tr -d '\n')
  adb shell am force-stop com.wuwu.dafeizhu
  adb shell am start -n com.wuwu.dafeizhu/.RoomWebActivity --es room home --es cfgb64 "$B64" >/dev/null
  sleep 7
  H=$(adb logcat -d -s dafeizhu:* | grep -c CFG_PROBE_HIT || true)
  echo "  Intent 注入命中数：$H（期望 0）"
  [ "$N" = 0 ] && [ "$H" = 0 ] || { echo "  ✗ 安全检查未通过"; exit 4; }
  echo "  ✓ 运行时安全检查通过"
fi

echo "✓ 发布就绪：$DIST"
