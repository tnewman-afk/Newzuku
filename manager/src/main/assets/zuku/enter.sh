#!/system/bin/sh
# enter.sh SCRIPT: runs SCRIPT with bash, as root of the small Linux that lies beside this file.
#
# There is no real root in it. proot stands between the programs and Android and answers for the
# things only root may do, so everything here has the rights of adb shell and no more.
D=${0%/*}
export LD_LIBRARY_PATH=$D/bin PROOT_LOADER=$D/bin/loader PROOT_LOADER_32=$D/bin/loader32 PROOT_TMP_DIR=$D/tmp

# Android is visible from inside at its own places, so pm, am, settings and /sdcard work there too.
B=
for p in /system /system_ext /product /vendor /odm /apex /linkerconfig/ld.config.txt /sdcard /storage /data/app /data/local/tmp; do
  [ -e "$p" ] && B="$B -b $p"
done

# proot does not listen when it is told to end. So it gets a group of its own, and this waits beside it
# to end the whole group when a command runs out of time or the person presses Stop.
setsid "$D/bin/proot" --kill-on-exit --link2symlink --sysvipc --ashmem-memfd -L -0 -r "$D/root" \
  -b /dev -b /dev/urandom:/dev/random -b /proc -b /proc/self/fd:/dev/fd -b /sys $B -w /root \
  /usr/bin/env -i HOME=/root USER=root TERM=dumb LANG=C.UTF-8 TMPDIR=/tmp DEBIAN_FRONTEND=noninteractive \
  PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin \
  ANDROID_ROOT=/system ANDROID_DATA=/data ANDROID_ART_ROOT=/apex/com.android.art \
  ANDROID_I18N_ROOT=/apex/com.android.i18n ANDROID_TZDATA_ROOT=/apex/com.android.tzdata \
  BOOTCLASSPATH="$BOOTCLASSPATH" DEX2OATBOOTCLASSPATH="$DEX2OATBOOTCLASSPATH" \
  /bin/bash -c "$1" </dev/null &
P=$!
trap 'kill -9 -$P; exit 143' TERM INT HUP
wait $P
