#!/bin/bash
# leak.sh APK N: references held by the server after N commands, before and after GC on both sides
export MSYS_NO_PATHCONV=1; ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; D=emulator-5580; P=app.newzuku.compat.api13
a() { "$ADB" -s $D "$@"; }; s() { "$ADB" -s $D shell "$@" | tr -d '\r'; }
refs() { s "su 0 debuggerd -j \$(pidof shizuku_server) | grep -m1 -oE 'globals=[0-9]+'"; }
gc() { s "for i in 1 2 3; do su 0 kill -10 \$(pidof $P); sleep 0.7; su 0 kill -10 \$(pidof shizuku_server); sleep 0.7; done"; }
a uninstall moe.shizuku.privileged.api >/dev/null; s 'kill -9 $(pidof shizuku_server) 2>/dev/null'; a uninstall $P >/dev/null
a install "$1" | tail -1; a install -t N:/Newzuku/compat-test/app/build/outputs/apk/api13/debug/app-api13-debug.apk | tail -1
s "pm grant $P moe.shizuku.manager.permission.API_V23"
s "\$(dirname \$(pm path moe.shizuku.privileged.api | sed 's/package://'))/lib/x86_64/libshizuku.so" >/dev/null; sleep 4
s "am start -W -n $P/app.newzuku.compat.MainActivity >/dev/null"; sleep 2; gc; echo "idle:            $(refs)"
a logcat -c; s "am start -n $P/app.newzuku.compat.MainActivity --es mode leak --ei n $2 >/dev/null"
for i in $(seq 1 60); do s 'logcat -d -s COMPAT' | grep -q DONE && break; sleep 1; done; s 'logcat -d -s COMPAT' | grep "leak ran" | sed 's/.*COMPAT *: //'
echo "after commands:  $(refs)"; gc; echo "after GC:        $(refs)"
a logcat -c; s "am start -n $P/app.newzuku.compat.MainActivity --es mode badservice >/dev/null"; sleep 5; s 'logcat -d -s COMPAT' | grep -E "unstart|dead" | sed 's/.*COMPAT *: //'; echo "server alive:    $(s 'pidof shizuku_server')"
