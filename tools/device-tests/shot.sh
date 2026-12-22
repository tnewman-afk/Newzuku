#!/bin/bash
# shot.sh SERIAL OUT [displayId]: a downscaled screenshot, removed from the device
export MSYS_NO_PATHCONV=1; ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; SP=${NZ_TMP:-N:/tmp}; mkdir -p $SP
"$ADB" -s $1 shell "screencap -p ${3:+-d $3} /data/local/tmp/s.png" >/dev/null 2>&1; "$ADB" -s $1 pull /data/local/tmp/s.png $SP/$2.png >/dev/null 2>&1; "$ADB" -s $1 shell rm -f /data/local/tmp/s.png
python -c "
from PIL import Image; im=Image.open(r'$SP/$2.png').convert('RGB'); im.thumbnail((560,1200)); im.save(r'$SP/$2.png')"
