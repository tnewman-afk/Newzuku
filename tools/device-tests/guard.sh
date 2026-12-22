#!/bin/bash
# guard.sh APK: what happens to the server and its clients when it is hurt in different ways
export MSYS_NO_PATHCONV=1; ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; D=emulator-5580; P=app.newzuku.compat.api13
a() { "$ADB" -s $D "$@"; }; s() { "$ADB" -s $D shell "$@" | tr -d '\r'; }
start() { s "\$(dirname \$(pm path moe.shizuku.privileged.api | sed 's/package://'))/lib/x86_64/libshizuku.so"; }
st() { echo "  server=$(s 'pidof shizuku_server') guard=$(s 'pidof shizuku_guard')"; }
a uninstall moe.shizuku.privileged.api >/dev/null; s 'kill -9 $(pidof shizuku_guard) $(pidof shizuku_server) 2>/dev/null'
a install "$1" | tail -1; s "pm grant $P moe.shizuku.manager.permission.API_V23"
start | tail -4; sleep 2; echo "started"; st
s "am start -W -n $P/app.newzuku.compat.MainActivity >/dev/null"; sleep 1
a logcat -c; echo "crash (SIGSEGV)"; s 'kill -SEGV $(pidof shizuku_server)'; sleep 5; st; s 'logcat -d -s COMPAT' | grep api13 | sed 's/.*COMPAT *: /  client: /' | sort | uniq -c
echo "start over a running one"; start >/dev/null; sleep 3; st; echo "  count: $(s 'ps -A -o NAME,ARGS | grep -c "shizuku_[sg]"')"
echo "a bystander that only mentions the name"; s 'sh -c "sleep 30; echo shizuku_server" >/dev/null 2>&1 & echo $! > /data/local/tmp/by'; start >/dev/null; sleep 1; echo "  bystander alive: $(s 'kill -0 $(cat /data/local/tmp/by) 2>/dev/null && echo yes || echo no')"
echo "killed on purpose (SIGKILL)"; s 'kill -9 $(pidof shizuku_server)'; sleep 3; st
echo "crash loop"; start >/dev/null; sleep 3; for i in 1 2 3 4 5 6 7; do s 'kill -SEGV $(pidof shizuku_server) 2>/dev/null'; sleep 2.2; done; st
