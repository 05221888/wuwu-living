#!/bin/bash
# 大肥猪冷启动计时：force-stop → 清日志 → am start → 等到页面 finished
#
# 用法：./scripts/measure-coldstart.sh <标签> [次数]
#   ./scripts/measure-coldstart.sh 当前包 5
#
# 纪律：改完代码必须用同一台手机、同一标签、同样次数测；先测基线再测新版，
# 否则数字之间不可比。单次波动可达 ±10%，少于 3 次不要下结论。
PKG=com.wuwu.dafeizhu
ACT=$PKG/.RoomWebActivity
runs=${2:-3}
label=$1
for i in $(seq 1 "$runs"); do
  adb shell am force-stop $PKG >/dev/null
  sleep 1
  adb logcat -c
  T0=$(python3 -c 'import time;print(int(time.time()*1000))')
  adb shell am start -n $ACT >/dev/null
  for _ in $(seq 1 200); do
    if adb logcat -d -s dafeizhu:* 2>/dev/null | grep -q 'finished https://app.local/'; then break; fi
    sleep 0.1
  done
  T1=$(python3 -c 'import time;print(int(time.time()*1000))')
  echo "$label run$i: $((T1-T0)) ms"
done
