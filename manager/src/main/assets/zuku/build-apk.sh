#!/bin/bash
# build-apk DIR [OUT.apk]: builds the Android app in DIR and signs it.
#
# DIR holds AndroidManifest.xml (with package, uses-sdk and versionCode in it), src/ with the Java
# files, and if there are any res/, assets/ and libs/*.jar. The first run fetches the tools.
set -euo pipefail
DIR=$(realpath "${1:?build-apk DIR [OUT.apk]}")
OUT=$(realpath -m "${2:-$DIR/app.apk}")
T=/opt/android
MAVEN=https://dl.google.com/dl/android/maven2/com/android/tools/r8
REPO=https://dl.google.com/android/repository
mkdir -p $T

need=
for p in javac:openjdk-21-jdk-headless aapt2:aapt zipalign:zipalign apksigner:apksigner curl:curl unzip:unzip zip:zip; do
  command -v "${p%%:*}" >/dev/null || need="$need ${p#*:}"
done
if [ -n "$need" ]; then
  echo "Getting the tools:$need"
  apt-get update -q >/dev/null
  apt-get install -yq ca-certificates $need >/tmp/build-apk.log 2>&1 || { tail -n 20 /tmp/build-apk.log; exit 1; }
fi
# The classes are those of Android 16. This aapt2 cannot read the resources of anything after
# Android 14, so it gets those, and an app may still aim at a later Android.
for p in android.jar:platform-36_r res.jar:platform-34-ext7_r; do
  [ -s "$T/${p%%:*}" ] && continue
  P=$(curl -sfL $REPO/repository2-3.xml | grep -o "${p#*:}[0-9]*\.zip" | sort -V | tail -n1)
  echo "Getting Android's own classes ($P)"
  curl -sfL "$REPO/$P" -o /tmp/platform.zip
  unzip -qoj /tmp/platform.zip '*/android.jar' -d /tmp && mv /tmp/android.jar "$T/${p%%:*}"
  rm -f /tmp/platform.zip
done
if [ ! -s $T/r8.jar ]; then
  V=$(curl -sfL $MAVEN/maven-metadata.xml | grep -o '<version>[0-9.]*</version>' | tr -d 'a-z<>/' | sort -V | tail -n1)
  echo "Getting D8 $V"
  curl -sfL "$MAVEN/$V/r8-$V.jar" -o $T/r8.part && mv $T/r8.part $T/r8.jar
fi

# The key stays, because Android only updates an app that is signed with the one it came with.
K=/root/.android/newzuku.jks
if [ ! -f $K ]; then
  mkdir -p ${K%/*}
  keytool -genkeypair -keystore $K -storepass android -alias key -keyalg RSA -keysize 2048 -validity 20000 -dname CN=Newzuku 2>/dev/null
fi

cd "$DIR"
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT
mkdir -p "$W/gen" "$W/classes" "$W/dex"
MIN=$(grep -o 'minSdkVersion="[0-9]*"' AndroidManifest.xml | tr -dc 0-9 || true)

res=()
if [ -d res ]; then aapt2 compile --dir res -o "$W/res.zip"; res=("$W/res.zip"); fi
[ -d assets ] && res+=(-A assets)
aapt2 link -I $T/res.jar --manifest AndroidManifest.xml --java "$W/gen" --auto-add-overlay -o "$W/app.apk" "${res[@]}"

jars=$(find "$DIR/libs" -name '*.jar' 2>/dev/null | tr '\n' ':' || true)
find src "$W/gen" -name '*.java' > "$W/sources"
javac -nowarn -Xlint:none -encoding UTF-8 -source 17 -target 17 -cp "$T/android.jar:$jars" -d "$W/classes" @"$W/sources" 2>&1 \
  | grep -vE '^(warning: \[options\]|[0-9]+ warnings?$)' || true
[ -n "$(find "$W/classes" -name '*.class' -print -quit)" ] || { echo "The Java files did not compile."; exit 1; }

(cd "$W/classes" && zip -qr ../classes.jar .)
java -cp $T/r8.jar com.android.tools.r8.D8 --release --min-api "${MIN:-24}" --lib $T/android.jar --output "$W/dex" \
  "$W/classes.jar" $(echo "$jars" | tr ':' ' ')
(cd "$W/dex" && zip -q ../app.apk classes*.dex)
[ -d lib ] && zip -qr0 "$W/app.apk" lib

zipalign -f -p 4 "$W/app.apk" "$W/aligned.apk"
apksigner sign --ks $K --ks-pass pass:android --out "$OUT" "$W/aligned.apk"
rm -f "$OUT.idsig"
echo "Built $OUT ($(stat -c %s "$OUT") bytes)"
