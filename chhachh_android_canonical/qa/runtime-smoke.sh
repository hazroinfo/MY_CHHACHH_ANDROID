#!/usr/bin/env bash
set -euo pipefail
adb install -r apks/app-debug.apk
adb logcat -c
adb shell am start -W -n com.chhachh.app/.MainActivity
sleep 20
adb shell pidof com.chhachh.app
mkdir -p runtime-proof
adb shell dumpsys package com.chhachh.app > runtime-proof/package.txt
adb shell uiautomator dump /sdcard/window.xml
adb pull /sdcard/window.xml runtime-proof/window.xml
adb exec-out screencap -p > runtime-proof/launch.png
if [ "$1" = "36" ]; then
  grep -q 'permission_allow_button' runtime-proof/window.xml
  python3 -c 'import xml.etree.ElementTree as E,re,subprocess; n=next(n for n in E.parse("runtime-proof/window.xml").iter("node") if n.get("resource-id", "").endswith("permission_allow_button")); x1,y1,x2,y2=map(int,re.findall(r"\d+",n.get("bounds"))); subprocess.run(["adb","shell","input","tap",str((x1+x2)//2),str((y1+y2)//2)],check=True)'
  adb shell am start -W -n com.chhachh.app/.MainActivity
  sleep 12
  adb shell uiautomator dump /sdcard/after-permission.xml
  adb pull /sdcard/after-permission.xml runtime-proof/after-permission.xml
  adb exec-out screencap -p > runtime-proof/after-permission.png
  if grep -Eq 'WebView update required|permission_allow_button|Connection unavailable' runtime-proof/after-permission.xml; then exit 1; fi
  adb shell dumpsys package com.chhachh.app > runtime-proof/package-after-permission.txt
  grep -q 'android.permission.POST_NOTIFICATIONS: granted=true' runtime-proof/package-after-permission.txt
  grep -Eiq 'Log in|Login|Sign in|Register|Create account|Chhachh' runtime-proof/after-permission.xml
  node chhachh_android_canonical/qa/native-share-smoke.mjs
  node chhachh_android_canonical/qa/session-persistence-smoke.mjs
else
  grep -q 'WebView update required' runtime-proof/window.xml
fi
adb logcat -d > runtime-proof/logcat.txt
if grep -A 12 'FATAL EXCEPTION' runtime-proof/logcat.txt | grep -q 'Process: com.chhachh.app'; then exit 1; fi
if grep -E 'Uncaught SyntaxError.*source: https://chhachh.com' runtime-proof/logcat.txt; then exit 1; fi
