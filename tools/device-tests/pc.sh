#!/bin/bash
# pc.sh SERIAL APK: the ways a computer starts it, and what an update does afterwards
export MSYS_NO_PATHCONV=1; ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; D=$1
s() { "$ADB" -s $D shell "$@" | tr -d '\r'; }
st() { echo "   server=[$(s 'pidof shizuku_server')] guard=[$(s 'pidof shizuku_guard')] apk=$(s 'tr "\0" "\n" < /proc/$(pidof shizuku_server)/environ | grep ^CLASSPATH' | grep -oE 'api-[A-Za-z0-9_-]{6}')  installed=$(s 'pm path moe.shizuku.privileged.api' | grep -oE 'api-[A-Za-z0-9_-]{6}')"; }
stop() { s 'kill -9 $(pidof shizuku_guard) $(pidof shizuku_server) 2>/dev/null'; sleep 1; }
stop; echo "1. Start Newzuku.bat"; NEWZUKU_NO_PAUSE=1 cmd.exe /c "N:\Newzuku\pc\Start Newzuku.bat" $D </dev/null | tr -d '\r' | grep -v '^$'; st
stop; s 'am start -W -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >/dev/null'; sleep 2; s 'ls -la /sdcard/Android/data/moe.shizuku.privileged.api/start.sh'
echo "2. adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh"; s 'sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh' | tail -1; sleep 1; st
echo "3. the app is updated, no computer command after it"; "$ADB" -s $D install -r "$2" | tail -1; sleep 26; st
