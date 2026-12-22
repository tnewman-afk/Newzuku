#!/bin/bash
# swap.sh LABEL APK [run.py args]: puts one manager on the emulator, clean, and runs the checks
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; D=emulator-5580; L=$1; A=$2; shift 2
"$ADB" -s $D uninstall moe.shizuku.privileged.api
"$ADB" -s $D shell 'kill -9 $(pidof shizuku_server); rm -f /data/user_de/0/com.android.shell/shizuku.json; rm -rf /data/local/tmp/rish; for p in 11 12 13; do pm uninstall app.newzuku.compat.api$p; done' >/dev/null 2>&1
"$ADB" -s $D install "$A"
mkdir -p ${NZ_TMP:-N:/tmp}; cd N:/Newzuku/compat-test; PYTHONIOENCODING=utf-8 python -u run.py $D $L "$@" > ${NZ_TMP:-N:/tmp}/t-$L.txt 2>&1
