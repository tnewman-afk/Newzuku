#!/system/bin/sh
# Whether a server that was started over wireless debugging outlives its Wi-Fi. For an emulator with
# su, which is where Android's own Wi-Fi can be switched off and on again. Run it as root, detached:
# it stops adbd on the way. The app has to be installed with WRITE_SECURE_SETTINGS.
echo $$ > /sys/fs/cgroup/cgroup.procs
P=moe.shizuku.privileged.api
F=/data/user_de/0/$P/shared_prefs/settings.xml
FAILED=0
pid() { pidof "$1" || echo -; }
on_wifi() { cmd wifi status | grep -q 'is connected to'; }
say() { echo "  $1: adbd=$(pid adbd) server=$(pid shizuku_server) usb_debugging=$(settings get global adb_enabled) wireless_debugging=$(settings get global adb_wifi_enabled) wifi=$(on_wifi && echo yes || echo no)"; }
expect() { if [ "$2" = "$3" ]; then echo "  ok: $1"; else echo "  FAILED: $1 ($2, not $3)"; FAILED=1; fi; }
join() { svc wifi enable; sleep 2; cmd wifi connect-network AndroidWifi open >/dev/null; for i in $(seq 30); do on_wifi && break; sleep 1; done; sleep 3; }
leave() { svc wifi disable; sleep 8; }
allow() { # Wireless debugging, and yes to the question about this network
  settings put global adb_wifi_enabled 1; sleep 3
  uiautomator dump /data/local/tmp/ask.xml >/dev/null 2>&1
  for word in 'Always allow on this network' 'Allow'; do
    at=$(tr '>' '\n' < /data/local/tmp/ask.xml | grep "text=\"$word\"" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | head -n 1)
    [ -n "$at" ] && set -- $at && input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)) && sleep 1
  done
  sleep 2
}
start() {
  token=$(sed -n 's/.*name="auth_token">\([^<]*\)<.*/\1/p' $F)
  am broadcast -f 32 -a $P.START --es auth "$token" -n $P/moe.shizuku.manager.receiver.ManualStartReceiver >/dev/null
  for i in $(seq 40); do sleep 1; [ -n "$(pidof shizuku_server)" ] && break; done; sleep 5
}
echo "Android $(getprop ro.build.version.release) (SDK $(getprop ro.build.version.sdk))"
for keep in false true; do
  echo "Keep running when Wi-Fi changes: $keep"
  join; allow
  pkill -f shizuku_server; sleep 1; am force-stop $P; sleep 1
  sed -i '/keep_across_networks/d; /auth_token/d; /start_method"/d' $F
  sed -i "s#</map>#<string name=\"auth_token\">test</string>\n<int name=\"start_method\" value=\"0\" />\n<boolean name=\"keep_across_networks\" value=\"$keep\" />\n</map>#" $F
  settings put global adb_enabled 0; sleep 3; say 'USB debugging off'
  start; say 'started over wireless debugging'; first=$(pid shizuku_server)
  leave; say 'left the network'; left=$(pid shizuku_server)
  join; say 'on a network again'
  if [ $keep = false ]; then # Only to compare with: what Android does by itself differs between versions.
    if [ "$first" = - ]; then echo '  it did not start, so this says nothing'
    elif [ "$left" = - ]; then echo '  without it the server is gone'
    else echo '  without it the server is still there'; fi
    continue
  fi
  [ "$first" = - ]; expect 'it started' $? 1
  expect 'the same server after leaving the network' "$left" "$first"
  expect 'the same server on a network again' "$(pid shizuku_server)" "$first"
  leave; kill -9 $(pidof shizuku_server); sleep 1; start; say 'ended, and started with no network'
  [ "$(pid shizuku_server)" = - ]; expect 'it starts with no network' $? 1
done
settings put global adb_enabled 1; join
echo "DONE $FAILED"
