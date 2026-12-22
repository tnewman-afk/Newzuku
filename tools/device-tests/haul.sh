#!/bin/bash
# haul.sh APK N: one app runs N commands; how does the server take it?
export MSYS_NO_PATHCONV=1; ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; D=emulator-5580; P=app.newzuku.compat.api13
s() { "$ADB" -s $D shell "$@" | tr -d '\r'; }
"$ADB" -s $D uninstall moe.shizuku.privileged.api >/dev/null; s 'kill -9 $(pidof shizuku_guard) $(pidof shizuku_server) 2>/dev/null'; "$ADB" -s $D uninstall $P >/dev/null
"$ADB" -s $D install "$1" | tail -1; "$ADB" -s $D install -t N:/Newzuku/compat-test/app/build/outputs/apk/api13/debug/app-api13-debug.apk | tail -1
s "pm grant $P moe.shizuku.manager.permission.API_V23"; s '$(dirname $(pm path moe.shizuku.privileged.api | sed "s/package://"))/lib/x86_64/libshizuku.so' >/dev/null; sleep 3
s "am start -W -n $P/app.newzuku.compat.MainActivity >/dev/null; sleep 1; logcat -c; echo before: server=\$(pidof shizuku_server) \$(grep VmRSS /proc/\$(pidof shizuku_server)/status); am start -n $P/app.newzuku.compat.MainActivity --es mode leak --ei n $2 >/dev/null 2>&1"
for i in $(seq 1 ${3:-22}); do s 'logcat -d -s COMPAT' | grep -q "DONE leak" && break; sleep 2; done
s 'echo after:  server=$(pidof shizuku_server) $(grep VmRSS /proc/$(pidof shizuku_server)/status 2>/dev/null); logcat -d | grep -E "OutOfMemory|restarting|COMPAT.*(EVENT|ran=)|starting it again" | cut -c1-170 | tail -8'
