#!/bin/sh
# Starts Newzuku on a phone connected by USB. Needs adb. For macOS and Linux.
PKG=moe.shizuku.privileged.api
command -v adb >/dev/null || { echo "adb was not found: https://developer.android.com/tools/releases/platform-tools"; exit 1; }
[ -n "$1" ] && export ANDROID_SERIAL="$1"
echo "Waiting for the phone. If it asks, allow USB debugging."
adb wait-for-device || exit 1
APK=$(adb shell pm path $PKG | head -n 1 | tr -d '\r')
[ -n "$APK" ] || { echo "Newzuku is not installed on this phone."; exit 1; }
APK=${APK#package:}
adb shell "for s in ${APK%/*}/lib/*/libshizuku.so; do \$s --apk=$APK; done" >/dev/null
sleep 1
if [ -n "$(adb shell pidof shizuku_server | tr -d '\r')" ]; then
  echo "Newzuku is running. You can unplug the phone. It stays on until the phone restarts."
else
  echo "Newzuku did not start."; exit 1
fi
